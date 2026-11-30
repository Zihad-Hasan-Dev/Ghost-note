package com.ghostnotes.shared.platform

import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.appCatching
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

/**
 * Generic-password items in the iOS Keychain. They are marked ThisDeviceOnly, so they are never
 * synced to iCloud Keychain or copied into device backups.
 */
class IosSecureStore(private val service: String = "com.ghostnotes.securestore") : SecureStore {
    override val backendDescription: String = "iOS Keychain (this device only)"

    private fun baseQuery(key: String, extra: CFMutableDictionaryRef.() -> Unit = {}): CFMutableDictionaryRef {
        val dict = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)!!
        CFDictionaryAddValue(dict, kSecClass, kSecClassGenericPassword)
        dict.addBridged(kSecAttrService, service)
        dict.addBridged(kSecAttrAccount, key)
        dict.extra()
        return dict
    }

    /** Adds a Kotlin/ObjC object. The dictionary keeps its own reference, so ours is released. */
    private fun CFMutableDictionaryRef.addBridged(key: platform.CoreFoundation.CFStringRef?, value: Any) {
        val ref = CFBridgingRetain(value)
        CFDictionaryAddValue(this, key, ref)
        CFRelease(ref)
    }

    override fun putString(key: String, value: String): AppResult<Unit> = appCatching(
        mapError = { AppError.Storage("Keychain write failed", it) },
    ) {
        remove(key)
        @Suppress("CAST_NEVER_SUCCEEDS")
        val data = (value as NSString).dataUsingEncoding(NSUTF8StringEncoding)
            ?: throw AppException(AppError.Storage("Could not encode value"))
        val query = baseQuery(key) {
            addBridged(kSecValueData, data)
            CFDictionaryAddValue(this, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
        }
        val status = SecItemAdd(query, null)
        CFRelease(query)
        if (status != errSecSuccess) throw AppException(AppError.Storage("Keychain write failed (OSStatus $status)"))
    }

    override fun getString(key: String): AppResult<String?> = appCatching(
        mapError = { AppError.Storage("Keychain read failed", it) },
    ) {
        memScoped {
            val query = baseQuery(key) {
                CFDictionaryAddValue(this, kSecReturnData, kCFBooleanTrue)
                CFDictionaryAddValue(this, kSecMatchLimit, kSecMatchLimitOne)
            }
            val result = alloc<CFTypeRefVar>()
            val status = SecItemCopyMatching(query, result.ptr)
            CFRelease(query)
            when (status) {
                errSecSuccess -> {
                    val data = CFBridgingRelease(result.value) as? NSData ?: return@memScoped null
                    NSString.create(data = data, encoding = NSUTF8StringEncoding)?.toString()
                }
                errSecItemNotFound -> null
                else -> throw AppException(AppError.Storage("Keychain read failed (OSStatus $status)"))
            }
        }
    }

    override fun remove(key: String): AppResult<Unit> = appCatching {
        val query = baseQuery(key)
        SecItemDelete(query)
        CFRelease(query)
    }
}
