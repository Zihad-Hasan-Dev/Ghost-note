package com.ghostnotes.shared.data.drafts

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.appCatching
import com.ghostnotes.shared.data.GhostJson
import com.ghostnotes.shared.data.backup.BackupService
import com.ghostnotes.shared.data.decodeContent
import com.ghostnotes.shared.data.decodeStyle
import com.ghostnotes.shared.data.encodeContent
import com.ghostnotes.shared.data.encodeStyle
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.special.VaultCrypto
import com.ghostnotes.shared.domain.special.VaultKeys
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import kotlinx.serialization.Serializable

@Serializable
private data class DraftMediaFile(val key: String, val kind: String, val mimeType: String, val extension: String, val file: String)

@Serializable
private data class DraftBody(val description: String, val content: String, val style: String, val media: List<DraftMediaFile>)

@Serializable
private data class DraftEnvelope(
    val sessionId: String,
    val type: String,
    /** The ghost being edited; null for a new ghost. */
    val objectId: String? = null,
    val title: String,
    val savedAt: Long,
    /** Set when the draft belongs to a password-protected ghost: [body] and the media are sealed with its content key. */
    val sealedFor: String? = null,
    val body: String,
)

/** What the recovery screen lists. */
data class RecoveredDraft(
    val sessionId: String,
    val type: GhostObjectType,
    val objectId: GhostId?,
    val title: String,
    val savedAtMs: Long,
    val sizeBytes: Long,
    val needsUnlock: Boolean,
    /** Changes to a password-protected ghost (stored encrypted; saved encrypted again). */
    val sealed: Boolean = false,
)

/**
 * AUTOMATIC SAVING. While a studio has unsaved changes it writes its draft here every few seconds and when the app
 * goes to the background: `drafts/<session>/draft.json` plus one file per new media item, each written atomically,
 * the JSON last. A save or an explicit discard removes the draft. Drafts of sessions that are not open any more (the
 * app was closed or crashed) are offered in "Unsaved work", where they are saved as ghosts with the normal composer.
 * Drafts of password-protected ghosts are encrypted with the ghost's content key, so plain content never reaches
 * the disk; recovering them needs the ghost unlocked.
 */
class DraftRecoveryStore(
    private val root: Path,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
    private val vault: VaultKeys? = null,
) {
    private val log = Logger.withTag("Drafts")
    private val live = MutableStateFlow<Set<String>>(emptySet())
    private val _recoverable = MutableStateFlow<List<RecoveredDraft>>(emptyList())
    /** Drafts left by studios that are not open now. */
    val recoverable: StateFlow<List<RecoveredDraft>> = _recoverable.asStateFlow()

    fun open(sessionId: String) = live.update { it + sessionId }
    fun close(sessionId: String) = live.update { it - sessionId }

    private fun dir(sessionId: String): Path {
        require(sessionId.isNotBlank() && sessionId.all { it.isLetterOrDigit() || it == '-' }) { "bad session id" }
        return Path(root, sessionId)
    }

    suspend fun save(sessionId: String, objectId: GhostId?, draft: GhostDraft, sealFor: GhostId? = null): AppResult<Unit> = withContext(dispatchers.io) {
        appCatching(mapError = { AppError.Storage("Could not keep the unsaved work", it) }) {
            val key = sealFor?.let { vault?.keyFor(it) ?: throw AppException(AppError.Validation("locked")) }
            fun protect(b: ByteArray) = key?.let { VaultCrypto.seal(it, b) } ?: b
            val d = dir(sessionId)
            SystemFileSystem.createDirectories(d)
            val media = draft.media.mapIndexed { i, m ->
                val name = "m$i.bin"
                writeAtomically(Path(d, name), protect(m.bytes))
                DraftMediaFile(m.key, m.kind.storageKey, m.mimeType, m.extension, name)
            }
            // Media files of an earlier save that this draft no longer has.
            val keep = media.map { it.file }.toSet() + "draft.json"
            SystemFileSystem.list(d).filter { it.name !in keep && !it.name.endsWith(".tmp") }.forEach { runCatching { SystemFileSystem.delete(it) } }
            val body = GhostJson.encodeToString(DraftBody.serializer(), DraftBody(draft.description, encodeContent(draft.content), encodeStyle(draft.style), media))
            val envelope = DraftEnvelope(
                sessionId, draft.type.storageKey, objectId?.value, draft.title, clock.now().toEpochMilliseconds(), sealFor?.value,
                if (key != null) VaultCrypto.b64(VaultCrypto.seal(key, body.encodeToByteArray())) else body,
            )
            writeAtomically(Path(d, "draft.json"), GhostJson.encodeToString(DraftEnvelope.serializer(), envelope).encodeToByteArray())
        }
    }

    fun discard(sessionId: String) {
        BackupService.deleteTree(dir(sessionId))
        _recoverable.update { list -> list.filterNot { it.sessionId == sessionId } }
    }

    /** Reads drafts left by sessions that are not open. Unreadable leftovers are removed. */
    suspend fun refresh(): List<RecoveredDraft> = withContext(dispatchers.io) {
        if (!SystemFileSystem.exists(root)) return@withContext emptyList<RecoveredDraft>().also { _recoverable.value = it }
        val open = live.value
        val found = SystemFileSystem.list(root).mapNotNull { d ->
            if (d.name in open) return@mapNotNull null
            val env = readEnvelope(d)
            if (env == null) { BackupService.deleteTree(d); return@mapNotNull null }
            // The folder is the key (a draft folder copied or restored elsewhere still opens).
            RecoveredDraft(
                d.name, GhostObjectType.fromStorageKey(env.type), env.objectId?.let(::GhostId), env.title, env.savedAt,
                com.ghostnotes.shared.data.media.directorySize(d), env.sealedFor != null && vault?.keyFor(GhostId(env.sealedFor)) == null, env.sealedFor != null,
            )
        }.sortedByDescending { it.savedAtMs }
        _recoverable.value = found
        found
    }

    private fun readEnvelope(d: Path): DraftEnvelope? = runCatching {
        GhostJson.decodeFromString(DraftEnvelope.serializer(), SystemFileSystem.source(Path(d, "draft.json")).buffered().use { it.readByteArray() }.decodeToString())
    }.getOrNull()

    /** The draft as the composer takes it (new media under their placeholder keys). */
    suspend fun load(sessionId: String): AppResult<Pair<GhostId?, GhostDraft>> = withContext(dispatchers.io) {
        appCatching(mapError = { AppError.Storage("The unsaved work could not be read", it) }) {
            val d = dir(sessionId)
            val env = readEnvelope(d) ?: throw AppException(AppError.NotFound("Unsaved work"))
            val key = env.sealedFor?.let { vault?.keyFor(GhostId(it)) ?: throw AppException(AppError.Validation("Unlock the ghost with its password first")) }
            fun unprotect(b: ByteArray) = key?.let { VaultCrypto.open(it, b) ?: throw AppException(AppError.Storage("The unsaved work is damaged")) } ?: b
            val bodyJson = if (key != null) unprotect(VaultCrypto.unb64(env.body)).decodeToString() else env.body
            val body = GhostJson.decodeFromString(DraftBody.serializer(), bodyJson)
            val media = body.media.map { m ->
                val bytes = unprotect(SystemFileSystem.source(Path(d, m.file)).buffered().use { it.readByteArray() })
                DraftMedia(m.key, MediaKind.fromStorageKey(m.kind), bytes, m.mimeType, m.extension)
            }
            env.objectId?.let(::GhostId) to GhostDraft(GhostObjectType.fromStorageKey(env.type), env.title, body.description, decodeContent(body.content), decodeStyle(body.style), media)
        }
    }

    private fun writeAtomically(target: Path, bytes: ByteArray) {
        val temp = Path(target.parent!!, target.name + ".tmp")
        SystemFileSystem.sink(temp).buffered().use { it.write(bytes) }
        SystemFileSystem.atomicMove(temp, target)
    }

    fun diskUsage(): Long = com.ghostnotes.shared.data.media.directorySize(root)

    fun clearAll() { BackupService.deleteTree(root); _recoverable.value = emptyList() }
}
