package com.ghostnotes.shared.data.media

import co.touchlab.kermit.Logger
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray

/**
 * Low-level file access under the private media root. Paths given to and returned by this class
 * are relative to [root], and attempts to escape the root are rejected.
 */
class MediaFileStore(val root: Path) {
    private val log = Logger.withTag("MediaFiles")
    private val tempDir = Path(root, ".tmp")

    fun resolve(relativePath: String): Path {
        require(relativePath.isNotBlank()) { "empty media path" }
        require(!relativePath.startsWith("/") && !relativePath.startsWith("\\")) { "media path must be relative" }
        require(relativePath.split('/', '\\').none { it == ".." }) { "media path must not contain '..'" }
        return Path(root, *relativePath.split('/').toTypedArray())
    }

    /** Writes to a temp file, then moves it into place atomically. A reader never sees a half-written file. */
    fun writeAtomically(relativePath: String, bytes: ByteArray) {
        val target = resolve(relativePath)
        SystemFileSystem.createDirectories(tempDir)
        target.parent?.let { SystemFileSystem.createDirectories(it) }
        // Unique per write: concurrent writers (map tiles share file names across zoom levels) never share a temp file.
        val temp = Path(tempDir, target.name + "." + kotlin.random.Random.nextLong().toULong().toString(16) + ".part")
        try {
            SystemFileSystem.sink(temp).buffered().use { it.write(bytes) }
            SystemFileSystem.atomicMove(temp, target)
        } catch (t: Throwable) {
            runCatching { if (SystemFileSystem.exists(temp)) SystemFileSystem.delete(temp) }
            throw t
        }
    }

    /** Phase 9: writes a file from a stream (restores, repairs), via a temp file and an atomic move. */
    fun writeAtomically(relativePath: String, writer: (kotlinx.io.Sink) -> Unit) {
        val target = resolve(relativePath)
        SystemFileSystem.createDirectories(tempDir)
        target.parent?.let { SystemFileSystem.createDirectories(it) }
        val temp = Path(tempDir, target.name + "." + kotlin.random.Random.nextLong().toULong().toString(16) + ".part")
        try {
            SystemFileSystem.sink(temp).buffered().use(writer)
            SystemFileSystem.atomicMove(temp, target)
        } catch (t: Throwable) {
            runCatching { if (SystemFileSystem.exists(temp)) SystemFileSystem.delete(temp) }
            throw t
        }
    }

    fun read(relativePath: String): ByteArray = SystemFileSystem.source(resolve(relativePath)).buffered().use { it.readByteArray() }

    fun exists(relativePath: String): Boolean = SystemFileSystem.exists(resolve(relativePath))

    fun size(relativePath: String): Long? = SystemFileSystem.metadataOrNull(resolve(relativePath))?.size

    private data class Holds(val count: Int = 0, val pending: Set<String> = emptySet())
    private val holds = kotlinx.coroutines.flow.MutableStateFlow(Holds())

    /**
     * Phase 9: while [block] runs, deletions are queued instead of carried out, and run when the last hold ends. A
     * backup snapshot takes a hold first, so every file its database copy names still exists when it is copied,
     * even if the user saves or deletes a ghost meanwhile. (Paths are unique ids that are never reused.)
     */
    inline fun <T> holdDeletions(block: () -> T): T {
        acquireHold()
        try { return block() } finally { releaseHold() }
    }

    fun acquireHold() { holds.update { it.copy(count = it.count + 1) } }

    fun releaseHold() {
        var run: Set<String> = emptySet()
        holds.update { h ->
            if (h.count <= 1) { run = h.pending; Holds() } else { run = emptySet(); h.copy(count = h.count - 1) }
        }
        run.forEach { delete(it) }
        if (run.isNotEmpty()) log.i { "Removed ${run.size} file(s) deleted while a backup ran" }
    }

    val deletionsHeld: Boolean get() = holds.value.count > 0

    private inline fun kotlinx.coroutines.flow.MutableStateFlow<Holds>.update(f: (Holds) -> Holds) {
        while (true) { val cur = value; if (compareAndSet(cur, f(cur))) return }
    }

    /** Returns true if the file is gone afterwards, including when it never existed (or once a backup's hold ends). */
    fun delete(relativePath: String): Boolean = runCatching {
        while (true) {
            val h = holds.value
            if (h.count == 0) break
            if (holds.compareAndSet(h, h.copy(pending = h.pending + relativePath))) return true
        }
        val p = resolve(relativePath)
        if (SystemFileSystem.exists(p)) SystemFileSystem.delete(p)
        true
    }.getOrElse { log.w(it) { "delete failed for $relativePath" }; false }

    /** Removes leftover `.part` files from writes that were interrupted, for example by a crash. */
    fun cleanTemp(): Int {
        if (!SystemFileSystem.exists(tempDir)) return 0
        var removed = 0
        SystemFileSystem.list(tempDir).forEach { p ->
            if (runCatching { SystemFileSystem.delete(p) }.isSuccess) removed++
        }
        if (removed > 0) log.i { "Removed $removed interrupted media write(s)" }
        return removed
    }
}

/** Total bytes of the regular files under [dir], recursively. Returns 0 if [dir] does not exist. */
fun directorySize(dir: Path): Long {
    if (!SystemFileSystem.exists(dir)) return 0
    var total = 0L
    val stack = ArrayDeque<Path>().apply { add(dir) }
    while (stack.isNotEmpty()) {
        val current = stack.removeLast()
        val meta = SystemFileSystem.metadataOrNull(current) ?: continue
        if (meta.isDirectory) SystemFileSystem.list(current).forEach(stack::addLast) else total += meta.size
    }
    return total
}
