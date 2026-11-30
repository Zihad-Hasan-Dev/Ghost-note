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

    fun read(relativePath: String): ByteArray = SystemFileSystem.source(resolve(relativePath)).buffered().use { it.readByteArray() }

    fun exists(relativePath: String): Boolean = SystemFileSystem.exists(resolve(relativePath))

    fun size(relativePath: String): Long? = SystemFileSystem.metadataOrNull(resolve(relativePath))?.size

    /** Returns true if the file is gone afterwards, including when it never existed. */
    fun delete(relativePath: String): Boolean = runCatching {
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
