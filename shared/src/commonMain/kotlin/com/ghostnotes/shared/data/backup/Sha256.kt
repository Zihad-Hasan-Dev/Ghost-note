package com.ghostnotes.shared.data.backup

import kotlinx.io.Source
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/**
 * Incremental SHA-256 (FIPS 180-4) in plain Kotlin, so large files and archive entries are hashed while they are
 * streamed instead of being loaded whole. Gives the same lowercase hex as [com.ghostnotes.shared.platform.Hashing].
 */
class Sha256 {
    private val h = intArrayOf(
        0x6a09e667u.toInt(), 0xbb67ae85u.toInt(), 0x3c6ef372u.toInt(), 0xa54ff53au.toInt(), 0x510e527fu.toInt(), 0x9b05688cu.toInt(),
        0x1f83d9abu.toInt(), 0x5be0cd19u.toInt(),
    )
    private val block = ByteArray(64)
    private var blockLen = 0
    private var total = 0L
    private val w = IntArray(64)
    private var finished = false

    fun update(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        check(!finished) { "digest already finished" }
        var i = offset
        val end = offset + length
        total += length
        if (blockLen > 0) {
            while (i < end && blockLen < 64) block[blockLen++] = bytes[i++]
            if (blockLen == 64) { compress(block, 0); blockLen = 0 }
        }
        while (end - i >= 64) { compress(bytes, i); i += 64 }
        while (i < end) block[blockLen++] = bytes[i++]
    }

    fun digest(): ByteArray {
        check(!finished) { "digest already finished" }
        finished = true
        val bits = total * 8
        block[blockLen++] = 0x80.toByte()
        if (blockLen > 56) {
            while (blockLen < 64) block[blockLen++] = 0
            compress(block, 0)
            blockLen = 0
        }
        while (blockLen < 56) block[blockLen++] = 0
        for (k in 0 until 8) block[56 + k] = (bits ushr (56 - 8 * k)).toByte()
        compress(block, 0)
        val out = ByteArray(32)
        for (k in 0 until 8) {
            out[4 * k] = (h[k] ushr 24).toByte(); out[4 * k + 1] = (h[k] ushr 16).toByte()
            out[4 * k + 2] = (h[k] ushr 8).toByte(); out[4 * k + 3] = h[k].toByte()
        }
        return out
    }

    fun hex(): String = digest().toHex()

    private fun compress(b: ByteArray, off: Int) {
        for (t in 0 until 16) {
            val p = off + 4 * t
            w[t] = ((b[p].toInt() and 0xff) shl 24) or ((b[p + 1].toInt() and 0xff) shl 16) or ((b[p + 2].toInt() and 0xff) shl 8) or (b[p + 3].toInt() and 0xff)
        }
        for (t in 16 until 64) {
            val s0 = w[t - 15].rotateRight(7) xor w[t - 15].rotateRight(18) xor (w[t - 15] ushr 3)
            val s1 = w[t - 2].rotateRight(17) xor w[t - 2].rotateRight(19) xor (w[t - 2] ushr 10)
            w[t] = w[t - 16] + s0 + w[t - 7] + s1
        }
        var a = h[0]; var bb = h[1]; var c = h[2]; var d = h[3]; var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
        for (t in 0 until 64) {
            val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
            val ch = (e and f) xor (e.inv() and g)
            val t1 = hh + s1 + ch + K[t] + w[t]
            val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
            val maj = (a and bb) xor (a and c) xor (bb and c)
            val t2 = s0 + maj
            hh = g; g = f; f = e; e = d + t1; d = c; c = bb; bb = a; a = t1 + t2
        }
        h[0] += a; h[1] += bb; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh
    }

    companion object {
        private val K = intArrayOf(
            0x428a2f98u.toInt(), 0x71374491u.toInt(), 0xb5c0fbcfu.toInt(), 0xe9b5dba5u.toInt(), 0x3956c25bu.toInt(), 0x59f111f1u.toInt(),
            0x923f82a4u.toInt(), 0xab1c5ed5u.toInt(), 0xd807aa98u.toInt(), 0x12835b01u.toInt(), 0x243185beu.toInt(), 0x550c7dc3u.toInt(),
            0x72be5d74u.toInt(), 0x80deb1feu.toInt(), 0x9bdc06a7u.toInt(), 0xc19bf174u.toInt(), 0xe49b69c1u.toInt(), 0xefbe4786u.toInt(),
            0x0fc19dc6u.toInt(), 0x240ca1ccu.toInt(), 0x2de92c6fu.toInt(), 0x4a7484aau.toInt(), 0x5cb0a9dcu.toInt(), 0x76f988dau.toInt(),
            0x983e5152u.toInt(), 0xa831c66du.toInt(), 0xb00327c8u.toInt(), 0xbf597fc7u.toInt(), 0xc6e00bf3u.toInt(), 0xd5a79147u.toInt(),
            0x06ca6351u.toInt(), 0x14292967u.toInt(), 0x27b70a85u.toInt(), 0x2e1b2138u.toInt(), 0x4d2c6dfcu.toInt(), 0x53380d13u.toInt(),
            0x650a7354u.toInt(), 0x766a0abbu.toInt(), 0x81c2c92eu.toInt(), 0x92722c85u.toInt(), 0xa2bfe8a1u.toInt(), 0xa81a664bu.toInt(),
            0xc24b8b70u.toInt(), 0xc76c51a3u.toInt(), 0xd192e819u.toInt(), 0xd6990624u.toInt(), 0xf40e3585u.toInt(), 0x106aa070u.toInt(),
            0x19a4c116u.toInt(), 0x1e376c08u.toInt(), 0x2748774cu.toInt(), 0x34b0bcb5u.toInt(), 0x391c0cb3u.toInt(), 0x4ed8aa4au.toInt(),
            0x5b9cca4fu.toInt(), 0x682e6ff3u.toInt(), 0x748f82eeu.toInt(), 0x78a5636fu.toInt(), 0x84c87814u.toInt(), 0x8cc70208u.toInt(),
            0x90befffau.toInt(), 0xa4506cebu.toInt(), 0xbef9a3f7u.toInt(), 0xc67178f2u.toInt(),
        )

        fun hex(bytes: ByteArray): String = Sha256().apply { update(bytes) }.hex()

        /** Hashes a file in 64 KiB pieces. Returns null if it cannot be read. */
        fun ofFile(path: Path): String? = runCatching {
            SystemFileSystem.source(path).buffered().use { ofSource(it) }
        }.getOrNull()

        fun ofSource(source: Source): String {
            val d = Sha256()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = source.readAtMostTo(buf, 0, buf.size)
                if (n <= 0) break
                d.update(buf, 0, n)
            }
            return d.hex()
        }
    }
}

fun ByteArray.toHex(): String {
    val digits = "0123456789abcdef"
    val sb = StringBuilder(size * 2)
    for (b in this) { sb.append(digits[(b.toInt() ushr 4) and 0xf]); sb.append(digits[b.toInt() and 0xf]) }
    return sb.toString()
}
