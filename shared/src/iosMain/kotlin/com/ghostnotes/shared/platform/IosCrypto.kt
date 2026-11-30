package com.ghostnotes.shared.platform

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreCrypto.CCCrypt
import platform.CoreCrypto.CCHmac
import platform.CoreCrypto.CCKeyDerivationPBKDF
import platform.CoreCrypto.kCCAlgorithmAES
import platform.CoreCrypto.kCCBlockSizeAES128
import platform.CoreCrypto.kCCDecrypt
import platform.CoreCrypto.kCCEncrypt
import platform.CoreCrypto.kCCHmacAlgSHA256
import platform.CoreCrypto.kCCOptionPKCS7Padding
import platform.CoreCrypto.kCCPBKDF2
import platform.CoreCrypto.kCCPRFHmacAlgSHA256
import platform.CoreCrypto.kCCSuccess
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecSuccess
import platform.Security.kSecRandomDefault
import platform.posix.size_tVar

/** CommonCrypto (AES, HMAC, PBKDF2) and the system random generator. */
actual object CryptoPrimitives {
    actual fun randomBytes(count: Int): ByteArray {
        val out = ByteArray(count)
        if (count == 0) return out
        val status = out.usePinned { SecRandomCopyBytes(kSecRandomDefault, count.convert(), it.addressOf(0)) }
        check(status == errSecSuccess) { "SecRandomCopyBytes failed: $status" }
        return out
    }

    actual fun pbkdf2Sha256(password: String, salt: ByteArray, iterations: Int, keyBytes: Int): ByteArray {
        val pw = password.encodeToByteArray()
        val out = UByteArray(keyBytes)
        val status = out.usePinned { o ->
            salt.asUByteArray().usePinned { s ->
                CCKeyDerivationPBKDF(
                    kCCPBKDF2, password, pw.size.convert(),
                    if (salt.isEmpty()) null else s.addressOf(0), salt.size.convert(),
                    kCCPRFHmacAlgSHA256, iterations.convert(),
                    o.addressOf(0), keyBytes.convert(),
                )
            }
        }
        check(status == kCCSuccess) { "PBKDF2 failed: $status" }
        return out.asByteArray()
    }

    actual fun aesCbcEncrypt(key: ByteArray, iv: ByteArray, plain: ByteArray): ByteArray = crypt(kCCEncrypt, key, iv, plain)

    actual fun aesCbcDecrypt(key: ByteArray, iv: ByteArray, cipher: ByteArray): ByteArray = crypt(kCCDecrypt, key, iv, cipher)

    private fun crypt(op: UInt, key: ByteArray, iv: ByteArray, input: ByteArray): ByteArray {
        val out = ByteArray(input.size + kCCBlockSizeAES128.toInt())
        val written = memScoped {
            val moved = alloc<size_tVar>()
            val status = key.usePinned { k ->
                iv.usePinned { v ->
                    out.usePinned { o ->
                        if (input.isEmpty()) {
                            CCCrypt(op, kCCAlgorithmAES, kCCOptionPKCS7Padding, k.addressOf(0), key.size.convert(), v.addressOf(0), null, 0u.convert(), o.addressOf(0), out.size.convert(), moved.ptr)
                        } else input.usePinned { i ->
                            CCCrypt(op, kCCAlgorithmAES, kCCOptionPKCS7Padding, k.addressOf(0), key.size.convert(), v.addressOf(0), i.addressOf(0), input.size.convert(), o.addressOf(0), out.size.convert(), moved.ptr)
                        }
                    }
                }
            }
            check(status == kCCSuccess) { "AES failed: $status" }
            moved.value.toInt()
        }
        return out.copyOf(written)
    }

    actual fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(32)
        key.usePinned { k ->
            out.usePinned { o ->
                if (data.isEmpty()) CCHmac(kCCHmacAlgSHA256, k.addressOf(0), key.size.convert(), null, 0u.convert(), o.addressOf(0))
                else data.usePinned { d -> CCHmac(kCCHmacAlgSHA256, k.addressOf(0), key.size.convert(), d.addressOf(0), data.size.convert(), o.addressOf(0)) }
            }
        }
        return out
    }
}
