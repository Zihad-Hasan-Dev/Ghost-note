package com.ghostnotes.shared.platform

import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray

/** Small helpers for temporary files produced by native services (e.g. a finished recording). */
object LocalFiles {
    fun readBytes(path: String): ByteArray = SystemFileSystem.source(Path(path)).buffered().use { it.readByteArray() }
    fun writeBytes(path: String, bytes: ByteArray) {
        Path(path).parent?.let { SystemFileSystem.createDirectories(it) }
        SystemFileSystem.sink(Path(path)).buffered().use { it.write(bytes) }
    }
    fun exists(path: String): Boolean = SystemFileSystem.exists(Path(path))
    fun delete(path: String): Boolean = runCatching { if (SystemFileSystem.exists(Path(path))) SystemFileSystem.delete(Path(path)); true }.getOrDefault(false)
}
