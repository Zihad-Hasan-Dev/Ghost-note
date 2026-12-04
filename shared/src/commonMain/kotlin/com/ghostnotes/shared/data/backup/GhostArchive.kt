package com.ghostnotes.shared.data.backup

import com.ghostnotes.shared.domain.special.VaultCrypto
import com.ghostnotes.shared.platform.CryptoPrimitives
import kotlinx.io.Buffer
import kotlinx.io.EOFException
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray

/*
 * THE GHOST NOTES ARCHIVE (".ghostnotes", format GNARC1). Used for exported backups.
 *
 *   magic "GNARC1\n\0" | flags u8 (bit 0 = encrypted)
 *   [encrypted] salt u8 len + bytes | iterations u32 | key check: u32 len + seal(key, "GNARC1-KEY")
 *   entries: 0x01 | header (u32 len + bytes, sealed when encrypted) | chunks (u32 len + bytes, sealed when encrypted) | u32 0
 *   end: 0x00
 *   header = u16 name length | UTF-8 name | u64 plain size
 *
 * Chunks hold at most 1 MiB of plain data, so nothing is ever loaded whole. Encryption: a 64-byte key from
 * PBKDF2-HMAC-SHA256(password, salt, 210 000) used with VaultCrypto's encrypt-then-MAC (AES-256-CBC + HMAC-SHA256)
 * for every header and chunk, so entry names are hidden too. The last entry is a manifest with the size and SHA-256
 * of every entry; readers check each entry against it, which also detects reordered, dropped or truncated chunks.
 */

class ArchiveException(val kind: Kind, message: String) : Exception(message) {
    enum class Kind { NOT_AN_ARCHIVE, PASSWORD_REQUIRED, WRONG_PASSWORD, DAMAGED, UNSAFE_NAME }
}

data class ArchiveEntryInfo(val name: String, val size: Long, val sha256: String)

object GhostArchive {
    val MAGIC = "GNARC1\n".encodeToByteArray() + byteArrayOf(0)
    const val CHUNK = 1 shl 20
    const val MANIFEST = "manifest.json"
    private const val MAX_HEADER = 64 * 1024
    private val KEY_CHECK = "GNARC1-KEY".encodeToByteArray()

    fun isArchive(path: Path): Boolean = runCatching {
        SystemFileSystem.source(path).buffered().use { s -> s.request(MAGIC.size.toLong()) && s.readByteArray(MAGIC.size).contentEquals(MAGIC) }
    }.getOrDefault(false)

    /** Entry names are relative paths with no "..", no leading slash, no backslash and no empty parts. */
    fun safeName(name: String): Boolean =
        name.isNotEmpty() && name.length <= 512 && !name.startsWith("/") && '\\' !in name && ':' !in name &&
            name.split('/').all { it.isNotEmpty() && it != "." && it != ".." }

    internal fun deriveKey(password: String, salt: ByteArray, iterations: Int): ByteArray = VaultCrypto.deriveKey(password, salt, iterations)
}

/**
 * Writes an archive to [sink]. Call [addFile]/[addBytes] for each entry, then [finish] with the manifest body
 * (the writer adds the entry list). The sink is not closed.
 */
class ArchiveWriter(private val sink: Sink, password: String?, iterations: Int = VaultCrypto.ITERATIONS) {
    private val key: ByteArray?
    private val entries = mutableListOf<ArchiveEntryInfo>()
    val writtenEntries: List<ArchiveEntryInfo> get() = entries

    init {
        sink.write(GhostArchive.MAGIC)
        if (password == null) {
            key = null
            sink.writeByte(0)
        } else {
            val salt = CryptoPrimitives.randomBytes(16)
            key = GhostArchive.deriveKey(password, salt, iterations)
            sink.writeByte(1)
            sink.writeByte(salt.size.toByte())
            sink.write(salt)
            sink.writeInt(iterations)
            block(VaultCrypto.seal(key, "GNARC1-KEY".encodeToByteArray()))
        }
    }

    private fun block(bytes: ByteArray) { sink.writeInt(bytes.size); sink.write(bytes) }
    private fun protect(bytes: ByteArray): ByteArray = key?.let { VaultCrypto.seal(it, bytes) } ?: bytes

    private fun header(name: String, size: Long) {
        require(GhostArchive.safeName(name)) { "unsafe entry name $name" }
        require(entries.none { it.name == name }) { "duplicate entry $name" }
        val n = name.encodeToByteArray()
        val h = Buffer().apply { writeShort(n.size.toShort()); write(n); writeLong(size) }.readByteArray()
        sink.writeByte(1)
        block(protect(h))
    }

    fun addBytes(name: String, bytes: ByteArray) {
        header(name, bytes.size.toLong())
        var i = 0
        while (i < bytes.size) {
            val n = minOf(GhostArchive.CHUNK, bytes.size - i)
            block(protect(bytes.copyOfRange(i, i + n)))
            i += n
        }
        sink.writeInt(0)
        entries += ArchiveEntryInfo(name, bytes.size.toLong(), Sha256.hex(bytes))
    }

    /** Streams a file into the archive. Returns its SHA-256. The file must not change while it is read. */
    fun addFile(name: String, path: Path): String {
        val size = SystemFileSystem.metadataOrNull(path)?.size ?: throw IllegalStateException("missing file $path")
        header(name, size)
        val digest = Sha256()
        val buf = ByteArray(GhostArchive.CHUNK)
        var total = 0L
        SystemFileSystem.source(path).buffered().use { src ->
            while (true) {
                var filled = 0
                while (filled < buf.size) {
                    val n = src.readAtMostTo(buf, filled, buf.size)
                    if (n <= 0) break
                    filled += n
                }
                if (filled == 0) break
                digest.update(buf, 0, filled)
                total += filled
                block(protect(buf.copyOf(filled)))
                if (filled < buf.size) break
            }
        }
        check(total == size) { "file $path changed while it was archived" }
        sink.writeInt(0)
        return digest.hex().also { entries += ArchiveEntryInfo(name, size, it) }
    }

    /** Writes the manifest ([manifestJson] is built by the caller from [writtenEntries]) and the end marker. */
    fun finish(manifestJson: String) {
        addBytes(GhostArchive.MANIFEST, manifestJson.encodeToByteArray())
        sink.writeByte(0)
        sink.flush()
    }
}

/** Reads an archive entry by entry. [password] is needed only for encrypted archives. */
class ArchiveReader(private val source: Source, password: String?) {
    val encrypted: Boolean
    private val key: ByteArray?
    private var inEntry = false
    private var ended = false

    init {
        val magic = try { source.readByteArray(GhostArchive.MAGIC.size) } catch (e: EOFException) { ByteArray(0) }
        if (!magic.contentEquals(GhostArchive.MAGIC)) throw ArchiveException(ArchiveException.Kind.NOT_AN_ARCHIVE, "This is not a Ghost Notes backup file")
        val flags = readOr { source.readByte().toInt() }
        encrypted = flags and 1 == 1
        key = if (!encrypted) null else {
            val saltLen = readOr { source.readByte().toInt() and 0xff }
            val salt = readOr { source.readByteArray(saltLen) }
            val iterations = readOr { source.readInt() }
            if (iterations !in 1_000..10_000_000) throw damaged()
            val check = readBlock()
            if (password == null) throw ArchiveException(ArchiveException.Kind.PASSWORD_REQUIRED, "This backup is protected with a password")
            val k = GhostArchive.deriveKey(password, salt, iterations)
            val opened = VaultCrypto.open(k, check)
            if (opened == null || !opened.contentEquals("GNARC1-KEY".encodeToByteArray())) throw ArchiveException(ArchiveException.Kind.WRONG_PASSWORD, "Wrong backup password")
            k
        }
    }

    private fun damaged() = ArchiveException(ArchiveException.Kind.DAMAGED, "The backup file is damaged or incomplete")
    private inline fun <T> readOr(block: () -> T): T = try { block() } catch (e: EOFException) { throw damaged() } catch (e: IllegalArgumentException) { throw damaged() }

    private fun readBlock(max: Int = GhostArchive.CHUNK + 1024): ByteArray {
        val len = readOr { source.readInt() }
        if (len < 0 || len > max) throw damaged()
        return readOr { source.readByteArray(len) }
    }

    private fun unprotect(bytes: ByteArray): ByteArray = key?.let { VaultCrypto.open(it, bytes) ?: throw damaged() } ?: bytes

    /** The next entry's name and declared size, or null at the end of the archive. Skips the rest of an unread entry. */
    fun nextEntry(): Pair<String, Long>? {
        if (ended) return null
        while (inEntry) readChunk()
        val marker = readOr { source.readByte().toInt() }
        if (marker == 0) { ended = true; return null }
        if (marker != 1) throw damaged()
        val h = Buffer().apply { write(unprotect(readBlock(64 * 1024))) }
        val name = readOr { h.readByteArray(h.readShort().toInt() and 0xffff).decodeToString() }
        val size = readOr { h.readLong() }
        if (!GhostArchive.safeName(name)) throw ArchiveException(ArchiveException.Kind.UNSAFE_NAME, "The backup contains an unsafe file name")
        if (size < 0) throw damaged()
        inEntry = true
        return name to size
    }

    /** The next chunk of the current entry, or null at its end. */
    fun readChunk(): ByteArray? {
        if (!inEntry) return null
        val len = readOr { source.readInt() }
        if (len == 0) { inEntry = false; return null }
        if (len < 0 || len > GhostArchive.CHUNK + 1024) throw damaged()
        return unprotect(readOr { source.readByteArray(len) })
    }
}
