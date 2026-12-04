package com.ghostnotes.shared.domain.special

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppLifecycleState
import com.ghostnotes.shared.core.AppLifecycleTracker
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.appCatching
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.GhostJson
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.places.CollectionRepository
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.repository.GhostComposer
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.repository.MediaRepository
import com.ghostnotes.shared.platform.AppDirectories
import com.ghostnotes.shared.platform.CryptoPrimitives
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.serialization.Serializable
import kotlin.io.encoding.Base64

/*
 * PASSWORD PROTECTION. A protected ghost's description, content and media files are encrypted at rest:
 *
 *   content key (CK, 64 random bytes: 32 for AES-256, 32 for HMAC-SHA256)
 *     ├─ encrypts: description + content JSON (one blob) and every media file of the ghost
 *     └─ wrapped by a key derived from the password: PBKDF2-HMAC-SHA256, 210 000 iterations, 16-byte salt
 *
 * Blobs are encrypt-then-MAC: "GNV1" | IV (16) | AES-256-CBC/PKCS#7 ciphertext | HMAC-SHA256 over all before it.
 * A wrong password fails the MAC of the wrapped key, so it is detected without decrypting anything.
 * The password is never stored. Unlocked keys are kept in memory only (VaultSession).
 */

object VaultCrypto {
    const val ITERATIONS = 210_000
    private val MAGIC = byteArrayOf('G'.code.toByte(), 'N'.code.toByte(), 'V'.code.toByte(), '1'.code.toByte())
    private const val IV = 16
    private const val MAC = 32
    const val KEY_BYTES = 64
    const val MIN_PASSWORD = 4

    fun isSealed(bytes: ByteArray): Boolean = bytes.size >= MAGIC.size + IV + MAC && (0 until MAGIC.size).all { bytes[it] == MAGIC[it] }

    fun newKey(): ByteArray = CryptoPrimitives.randomBytes(KEY_BYTES)

    fun seal(key: ByteArray, plain: ByteArray): ByteArray {
        require(key.size == KEY_BYTES)
        val iv = CryptoPrimitives.randomBytes(IV)
        val ct = CryptoPrimitives.aesCbcEncrypt(key.copyOfRange(0, 32), iv, plain)
        val head = MAGIC + iv + ct
        return head + CryptoPrimitives.hmacSha256(key.copyOfRange(32, 64), head)
    }

    /** The plaintext, or null if the blob was not made with [key] or was changed. */
    fun open(key: ByteArray, blob: ByteArray): ByteArray? {
        if (!isSealed(blob) || key.size != KEY_BYTES) return null
        val head = blob.copyOfRange(0, blob.size - MAC)
        val mac = blob.copyOfRange(blob.size - MAC, blob.size)
        if (!constantTimeEquals(mac, CryptoPrimitives.hmacSha256(key.copyOfRange(32, 64), head))) return null
        val iv = head.copyOfRange(MAGIC.size, MAGIC.size + IV)
        return runCatching { CryptoPrimitives.aesCbcDecrypt(key.copyOfRange(0, 32), iv, head.copyOfRange(MAGIC.size + IV, head.size)) }.getOrNull()
    }

    fun deriveKey(password: String, salt: ByteArray, iterations: Int): ByteArray =
        CryptoPrimitives.pbkdf2Sha256(password, salt, iterations, KEY_BYTES)

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var r = 0
        for (i in a.indices) r = r or (a[i].toInt() xor b[i].toInt())
        return r == 0
    }

    fun b64(bytes: ByteArray): String = Base64.encode(bytes)
    fun unb64(s: String): ByteArray = Base64.decode(s)

    /** Null if [password] is acceptable. */
    fun passwordProblem(password: String): String? = when {
        password.length < MIN_PASSWORD -> "Use at least $MIN_PASSWORD characters"
        password.length > 200 -> "That password is too long"
        password.isBlank() -> "The password cannot be only spaces"
        else -> null
    }
}

/** What is inside a protected ghost's encrypted payload. Media references are "slot:i" (index into assetIds). */
@Serializable
data class ProtectedPayload(val description: String, val content: GhostContent)

/** Unlocked keys, kept in memory only. */
interface VaultKeys {
    fun keyFor(objectId: GhostId): ByteArray?
    /** Folder for decrypted copies that a platform API needs as a file (audio playback). Emptied on lock. */
    val plainCache: Path
}

/**
 * The in-memory state of unlocked protected ghosts and locked collections. Everything is dropped when
 * the app has been in the background for [BACKGROUND_GRACE_MS] (so handing a photo to the camera app
 * does not lock the ghost being edited), and on "Lock now".
 */
class VaultSession(directories: AppDirectories, lifecycle: AppLifecycleTracker?, scope: CoroutineScope?) : VaultKeys {
    private val log = Logger.withTag("Vault")
    private class Unlocked(val key: ByteArray, val payload: ProtectedPayload)
    // Read from the main thread and IO workers; a state flow gives atomic, lock-free updates.
    private val unlocked = MutableStateFlow<Map<GhostId, Unlocked>>(emptyMap())
    private val _unlockedIds = MutableStateFlow<Set<GhostId>>(emptySet())
    val unlockedIds: StateFlow<Set<GhostId>> = _unlockedIds.asStateFlow()
    private val _openCollections = MutableStateFlow<Set<String>>(emptySet())
    /** Locked collections the user unlocked in this session. */
    val openCollections: StateFlow<Set<String>> = _openCollections.asStateFlow()
    override val plainCache: Path = Path(directories.cache, "vault")
    private var pendingLock: Job? = null
    /** Phase 9: how long unlocked content stays open in the background (Settings → Security). */
    var graceMs: Long = BACKGROUND_GRACE_MS

    init {
        // Decrypted copies left by a crash are removed at once.
        clearPlainCache()
        if (lifecycle != null && scope != null) {
            scope.launch {
                lifecycle.state.collect { s ->
                    pendingLock?.cancel()
                    if (s == AppLifecycleState.BACKGROUND) pendingLock = scope.launch { delay(graceMs); lockAll("app in background") }
                }
            }
        }
    }

    override fun keyFor(objectId: GhostId): ByteArray? = unlocked.value[objectId]?.key
    fun payloadFor(objectId: GhostId): ProtectedPayload? = unlocked.value[objectId]?.payload

    internal fun put(objectId: GhostId, key: ByteArray, payload: ProtectedPayload) {
        unlocked.update { it + (objectId to Unlocked(key, payload)) }
        _unlockedIds.update { it + objectId }
    }

    fun lock(objectId: GhostId) {
        unlocked.update { it - objectId }
        _unlockedIds.update { it - objectId }
        clearPlainCache()
    }

    fun openCollection(id: String) = _openCollections.update { it + id }
    fun closeCollection(id: String) = _openCollections.update { it - id }

    fun lockAll(reason: String = "Lock now") {
        val had = _unlockedIds.value.size + _openCollections.value.size
        unlocked.value = emptyMap()
        _unlockedIds.value = emptySet()
        _openCollections.value = emptySet()
        clearPlainCache()
        if (had > 0) log.i { "Locked everything ($reason)" }
    }

    private fun clearPlainCache() {
        runCatching {
            if (SystemFileSystem.exists(plainCache)) {
                SystemFileSystem.list(plainCache).forEach { runCatching { SystemFileSystem.delete(it) } }
            }
        }
    }

    companion object {
        const val BACKGROUND_GRACE_MS = 30_000L
    }
}

/**
 * Password protection of single ghosts. All changes go through the [GhostComposer], so swapping plain
 * files for encrypted ones (or back) is as atomic as any save: new files first, one transaction, then
 * the old files are deleted.
 */
class ProtectionService(
    private val objects: GhostObjectRepository,
    private val composer: GhostComposer,
    private val media: MediaRepository,
    val session: VaultSession,
    private val dispatchers: DispatcherProvider,
    private val iterations: Int = VaultCrypto.ITERATIONS,
) {
    private val log = Logger.withTag("Vault")

    private fun slot(i: Int) = "slot:$i"

    /** The ghost as the user may see it now: decrypted if it is protected and unlocked, otherwise as stored. */
    fun reveal(obj: GhostObject): GhostObject {
        val p = obj.content as? GhostContent.Protected ?: return obj
        val payload = session.payloadFor(obj.id) ?: return obj
        return obj.copy(description = payload.description, content = payload.content.remapMedia(p.assetIds.withIndex().associate { slot(it.index) to it.value }))
    }

    fun isUnlocked(id: GhostId): Boolean = session.keyFor(id) != null

    suspend fun protect(id: GhostId, password: String, hint: String = ""): AppResult<Unit> = work("Could not protect this ghost") {
        VaultCrypto.passwordProblem(password)?.let { throw AppException(AppError.Validation(it)) }
        if (hint.length > 80) throw AppException(AppError.Validation("The hint is longer than 80 characters"))
        if (hint.isNotBlank() && hint.trim().equals(password.trim(), ignoreCase = true)) throw AppException(AppError.Validation("The hint must not be the password"))
        val obj = objects.get(id).getOrThrow()
        if (obj.content is GhostContent.Protected) throw AppException(AppError.Validation("It is already protected"))
        if (obj.content is GhostContent.Unsupported) throw AppException(AppError.Validation("This content cannot be protected by this version"))
        val key = VaultCrypto.newKey()
        val refs = obj.content.mediaIds.toList().sorted()
        val drafts = refs.mapIndexed { i, assetId ->
            val asset = media.get(assetId).getOrThrow()
            val plain = media.read(asset).getOrThrow()
            DraftMedia("${DraftMedia.NEW_PREFIX}p$i", asset.kind, VaultCrypto.seal(key, plain), asset.mimeType, asset.relativePath.substringAfterLast('.', "bin"))
        }
        val payload = ProtectedPayload(obj.description, obj.content.remapMedia(refs.withIndex().associate { it.value to slot(it.index) }))
        val content = envelope(password, key, hint, obj.type.storageKey, refs.indices.map { "${DraftMedia.NEW_PREFIX}p$it" }, payload)
        composer.update(id, GhostDraft(obj.type, obj.title, "", content, obj.style, drafts), touch = false).getOrThrow()
        session.put(id, key, payload)
        log.i { "Protected $id (${drafts.size} file(s) encrypted)" }
    }

    /** Checks the password and keeps the ghost unlocked until the app locks. */
    suspend fun unlock(id: GhostId, password: String): AppResult<Unit> = work("Could not unlock") {
        val p = protectedContent(id)
        val key = unwrap(p, password) ?: throw AppException(AppError.Validation("Wrong password"))
        session.put(id, key, decryptPayload(p, key))
        log.i { "Unlocked $id" }
    }

    fun lock(id: GhostId) = session.lock(id)

    /**
     * Phase 9: unlocks with a content key released by biometrics. The key is checked against the payload's MAC, so a
     * wrong or stale key never shows anything.
     */
    suspend fun unlockWithKey(id: GhostId, key: ByteArray): AppResult<Unit> = work("Could not unlock") {
        val p = protectedContent(id)
        if (key.size != VaultCrypto.KEY_BYTES) throw AppException(AppError.Validation("The stored key does not fit this ghost"))
        val plain = VaultCrypto.open(key, VaultCrypto.unb64(p.payload)) ?: throw AppException(AppError.Validation("The stored key does not fit this ghost any more"))
        session.put(id, key, GhostJson.decodeFromString(ProtectedPayload.serializer(), plain.decodeToString()))
        log.i { "Unlocked $id with biometrics" }
    }

    suspend fun changePassword(id: GhostId, current: String, newPassword: String, hint: String = ""): AppResult<Unit> = work("Could not change the password") {
        VaultCrypto.passwordProblem(newPassword)?.let { throw AppException(AppError.Validation(it)) }
        val obj = objects.get(id).getOrThrow()
        val p = obj.content as? GhostContent.Protected ?: throw AppException(AppError.Validation("It is not protected"))
        val key = unwrap(p, current) ?: throw AppException(AppError.Validation("Wrong password"))
        val salt = CryptoPrimitives.randomBytes(16)
        val wrapped = VaultCrypto.seal(VaultCrypto.deriveKey(newPassword, salt, iterations), key)
        val next = p.copy(salt = VaultCrypto.b64(salt), iterations = iterations, wrappedKey = VaultCrypto.b64(wrapped), hint = hint.trim())
        composer.update(id, GhostDraft(obj.type, obj.title, "", next, obj.style), touch = false).getOrThrow()
        session.put(id, key, decryptPayload(p, key))
    }

    /** Removes the password: everything is stored unencrypted again. Needs the password. */
    suspend fun unprotect(id: GhostId, password: String): AppResult<Unit> = work("Could not remove the password") {
        val obj = objects.get(id).getOrThrow()
        val p = obj.content as? GhostContent.Protected ?: throw AppException(AppError.Validation("It is not protected"))
        val key = unwrap(p, password) ?: throw AppException(AppError.Validation("Wrong password"))
        val payload = decryptPayload(p, key)
        val drafts = p.assetIds.mapIndexed { i, assetId ->
            val asset = media.get(assetId).getOrThrow()
            val raw = rawBytes(asset)
            val plain = if (VaultCrypto.isSealed(raw)) VaultCrypto.open(key, raw) ?: throw AppException(AppError.Storage("A file of this ghost is damaged")) else raw
            DraftMedia("${DraftMedia.NEW_PREFIX}u$i", asset.kind, plain, asset.mimeType, asset.relativePath.substringAfterLast('.', "bin"))
        }
        val content = payload.content.remapMedia(p.assetIds.indices.associate { slot(it) to "${DraftMedia.NEW_PREFIX}u$it" })
        composer.update(id, GhostDraft(obj.type, obj.title, payload.description, content, obj.style, drafts), touch = false).getOrThrow()
        session.lock(id)
        log.i { "Removed protection from $id" }
    }

    /**
     * Saves an edit of an unlocked protected ghost (from a studio). New files are encrypted before they are
     * written, so the plain content never reaches the disk.
     */
    suspend fun saveEdited(id: GhostId, draft: GhostDraft): AppResult<GhostObject> = work("Could not save changes") {
        val key = session.keyFor(id) ?: throw AppException(AppError.Validation("Unlock it again to save (it locked while you were away)"))
        val current = protectedContent(id)
        val refs = draft.content.mediaIds.toList().sorted()
        val inner = draft.content.remapMedia(refs.withIndex().associate { it.value to slot(it.index) })
        val payload = ProtectedPayload(draft.description, inner)
        val content = current.copy(assetIds = refs, payload = VaultCrypto.b64(VaultCrypto.seal(key, GhostJson.encodeToString(ProtectedPayload.serializer(), payload).encodeToByteArray())))
        val encrypted = draft.media.map { DraftMedia(it.key, it.kind, VaultCrypto.seal(key, it.bytes), it.mimeType, it.extension) }
        val saved = composer.update(id, GhostDraft(draft.type, draft.title, "", content, draft.style, encrypted)).getOrThrow()
        session.put(id, key, payload)
        saved
    }

    private suspend fun protectedContent(id: GhostId): GhostContent.Protected =
        objects.get(id).getOrThrow().content as? GhostContent.Protected ?: throw AppException(AppError.Validation("It is not protected"))

    private fun envelope(password: String, key: ByteArray, hint: String, kind: String, assetIds: List<String>, payload: ProtectedPayload): GhostContent.Protected {
        val salt = CryptoPrimitives.randomBytes(16)
        val wrapped = VaultCrypto.seal(VaultCrypto.deriveKey(password, salt, iterations), key)
        val body = VaultCrypto.seal(key, GhostJson.encodeToString(ProtectedPayload.serializer(), payload).encodeToByteArray())
        return GhostContent.Protected(kind, assetIds, VaultCrypto.b64(salt), iterations, VaultCrypto.b64(wrapped), VaultCrypto.b64(body), hint.trim())
    }

    private fun unwrap(p: GhostContent.Protected, password: String): ByteArray? =
        VaultCrypto.open(VaultCrypto.deriveKey(password, VaultCrypto.unb64(p.salt), p.iterations), VaultCrypto.unb64(p.wrappedKey))?.takeIf { it.size == VaultCrypto.KEY_BYTES }

    private fun decryptPayload(p: GhostContent.Protected, key: ByteArray): ProtectedPayload {
        val plain = VaultCrypto.open(key, VaultCrypto.unb64(p.payload)) ?: throw AppException(AppError.Storage("The protected content is damaged"))
        return GhostJson.decodeFromString(ProtectedPayload.serializer(), plain.decodeToString())
    }

    /** The bytes on disk, without decryption (the session may not hold the key yet). */
    private suspend fun rawBytes(asset: com.ghostnotes.shared.domain.model.MediaAsset): ByteArray = media.readRaw(asset).getOrThrow()

    private suspend fun <T> work(message: String, block: suspend () -> T): AppResult<T> = withContext(dispatchers.default) {
        appCatching(mapError = { AppError.Unexpected(message, it) }) { block() }
    }
}

/** Password locks on collections. While locked, the members are left out of every list, the Map and AR. */
class CollectionLockService(
    private val collections: CollectionRepository,
    val session: VaultSession,
    private val dispatchers: DispatcherProvider,
    private val iterations: Int = VaultCrypto.ITERATIONS,
) {
    /** Ghosts in at least one locked collection that is not unlocked in this session. */
    val hiddenMembers: Flow<Set<GhostId>> = combine(collections.observeAll(), collections.observeMemberships(), session.openCollections) { all, member, open ->
        val locked = all.filter { it.lock != null && it.id !in open }.mapTo(HashSet()) { it.id }
        if (locked.isEmpty()) emptySet() else member.filterValues { cs -> cs.any { it in locked } }.keys
    }

    /** Ghosts in any locked collection, open or not: they never put their title in a notification. */
    val lockedMembers: Flow<Set<GhostId>> = combine(collections.observeAll(), collections.observeMemberships()) { all, member ->
        val locked = all.filter { it.lock != null }.mapTo(HashSet()) { it.id }
        if (locked.isEmpty()) emptySet() else member.filterValues { cs -> cs.any { it in locked } }.keys
    }

    /** Ids of locked collections that are closed right now. */
    val closedCollections: Flow<Set<String>> = combine(collections.observeAll(), session.openCollections) { all, open ->
        all.filter { it.lock != null && it.id !in open }.mapTo(HashSet()) { it.id }
    }

    suspend fun lock(id: String, password: String, hint: String = ""): AppResult<Unit> = withContext(dispatchers.default) {
        appCatching(mapError = { AppError.Unexpected("Could not lock the collection", it) }) {
            VaultCrypto.passwordProblem(password)?.let { throw AppException(AppError.Validation(it)) }
            if (hint.isNotBlank() && hint.trim().equals(password.trim(), ignoreCase = true)) throw AppException(AppError.Validation("The hint must not be the password"))
            val salt = CryptoPrimitives.randomBytes(16)
            val verifier = CryptoPrimitives.pbkdf2Sha256(password, salt, iterations, 32)
            collections.setLock(id, CollectionLock(VaultCrypto.b64(salt), iterations, VaultCrypto.b64(verifier), hint.trim().take(80))).getOrThrow()
            session.closeCollection(id)
        }
    }

    suspend fun unlock(id: String, password: String): AppResult<Unit> = withContext(dispatchers.default) {
        appCatching(mapError = { AppError.Unexpected("Could not unlock the collection", it) }) {
            if (!check(id, password)) throw AppException(AppError.Validation("Wrong password"))
            session.openCollection(id)
        }
    }

    suspend fun removeLock(id: String, password: String): AppResult<Unit> = withContext(dispatchers.default) {
        appCatching(mapError = { AppError.Unexpected("Could not remove the lock", it) }) {
            if (!check(id, password)) throw AppException(AppError.Validation("Wrong password"))
            collections.setLock(id, null).getOrThrow()
            session.closeCollection(id)
        }
    }

    fun close(id: String) = session.closeCollection(id)

    private suspend fun check(id: String, password: String): Boolean {
        val lock = collections.get(id)?.lock ?: throw AppException(AppError.Validation("This collection is not locked"))
        val v = CryptoPrimitives.pbkdf2Sha256(password, VaultCrypto.unb64(lock.salt), lock.iterations, 32)
        return VaultCrypto.constantTimeEquals(v, VaultCrypto.unb64(lock.verifier))
    }
}
