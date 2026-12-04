package com.ghostnotes.shared.platform

import co.touchlab.kermit.Logger
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.LocalAuthentication.LABiometryTypeFaceID
import platform.LocalAuthentication.LABiometryTypeTouchID
import platform.LocalAuthentication.LAContext
import platform.LocalAuthentication.LAPolicyDeviceOwnerAuthenticationWithBiometrics
import platform.Network.nw_path_get_status
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.Security.SecAccessControlCreateWithFlags
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAccessControlBiometryCurrentSet
import platform.Security.kSecAttrAccessControl
import platform.Security.kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecUseAuthenticationContext
import platform.Security.kSecValueData
import platform.darwin.dispatch_get_global_queue
import kotlin.coroutines.resume

/**
 * Phase 9: Face ID / Touch ID. A secret is a Keychain item (This Device Only) with `biometryCurrentSet` access control:
 * iOS shows the biometric check when it is read and makes it unreadable when the enrolled biometrics change.
 */
class IosBiometrics(private val service: String = "com.ghostnotes.biometric") : BiometricAuthenticator {
    private val log = Logger.withTag("Biometrics")

    override val label: String
        get() {
            val ctx = LAContext()
            ctx.canEvaluatePolicy(LAPolicyDeviceOwnerAuthenticationWithBiometrics, null)
            return when (ctx.biometryType) {
                LABiometryTypeFaceID -> "Face ID"
                LABiometryTypeTouchID -> "Touch ID"
                else -> "Biometrics"
            }
        }

    override fun status(): BiometricStatus = memScoped {
        val err = alloc<ObjCObjectVar<NSError?>>()
        if (LAContext().canEvaluatePolicy(LAPolicyDeviceOwnerAuthenticationWithBiometrics, err.ptr)) return BiometricStatus.AVAILABLE
        when (err.value?.code) {
            -7L -> BiometricStatus.NOT_ENROLLED // LAErrorBiometryNotEnrolled
            -6L -> BiometricStatus.NO_HARDWARE // LAErrorBiometryNotAvailable
            -5L -> BiometricStatus.NOT_ENROLLED // LAErrorPasscodeNotSet
            else -> BiometricStatus.UNAVAILABLE
        }
    }

    private fun query(alias: String, extra: CFMutableDictionaryRef.() -> Unit = {}): CFMutableDictionaryRef {
        val dict = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)!!
        CFDictionaryAddValue(dict, kSecClass, kSecClassGenericPassword)
        dict.bridged(kSecAttrService, service)
        dict.bridged(kSecAttrAccount, alias)
        dict.extra()
        return dict
    }

    private fun CFMutableDictionaryRef.bridged(key: CFStringRef?, value: Any) {
        val ref = CFBridgingRetain(value)
        CFDictionaryAddValue(this, key, ref)
        CFRelease(ref)
    }

    private suspend fun evaluate(reason: String): BiometricOutcome<Unit> = suspendCancellableCoroutine { cont ->
        LAContext().evaluatePolicy(LAPolicyDeviceOwnerAuthenticationWithBiometrics, reason) { ok, error ->
            if (!cont.isActive) return@evaluatePolicy
            cont.resume(
                when {
                    ok -> BiometricOutcome.Success(Unit)
                    error?.code == -2L || error?.code == -4L -> BiometricOutcome.Cancelled // user / system cancel
                    else -> BiometricOutcome.Failed(error?.localizedDescription ?: "Biometric check failed")
                },
            )
        }
    }

    override suspend fun seal(alias: String, secret: ByteArray, reason: String): BiometricOutcome<ByteArray> = withContext(Dispatchers.Default) {
        when (val r = evaluate(reason)) {
            is BiometricOutcome.Success -> Unit
            is BiometricOutcome.Failed -> return@withContext r
            BiometricOutcome.Cancelled -> return@withContext BiometricOutcome.Cancelled
            BiometricOutcome.KeyInvalidated -> return@withContext BiometricOutcome.KeyInvalidated
        }
        forget(alias)
        val access = SecAccessControlCreateWithFlags(null, kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly, kSecAccessControlBiometryCurrentSet, null)
            ?: return@withContext BiometricOutcome.Failed("Biometric protection could not be created")
        val q = query(alias) {
            bridged(kSecValueData, secret.toNSData())
            CFDictionaryAddValue(this, kSecAttrAccessControl, access)
        }
        val status = SecItemAdd(q, null)
        CFRelease(q)
        CFRelease(access)
        if (status != errSecSuccess) BiometricOutcome.Failed("Keychain error $status") else BiometricOutcome.Success("keychain".encodeToByteArray())
    }

    override suspend fun open(alias: String, handle: ByteArray, reason: String): BiometricOutcome<ByteArray> = withContext(Dispatchers.Default) {
        memScoped {
            val ctx = LAContext().apply { localizedReason = reason }
            val q = query(alias) {
                CFDictionaryAddValue(this, kSecReturnData, kCFBooleanTrue)
                CFDictionaryAddValue(this, kSecMatchLimit, kSecMatchLimitOne)
                bridged(kSecUseAuthenticationContext, ctx)
            }
            val result = alloc<CFTypeRefVar>()
            val status = SecItemCopyMatching(q, result.ptr)
            CFRelease(q)
            when (status) {
                errSecSuccess -> (CFBridgingRelease(result.value) as? NSData)?.toByteArray()?.let { BiometricOutcome.Success(it) } ?: BiometricOutcome.Failed("Empty Keychain item")
                errSecItemNotFound -> BiometricOutcome.KeyInvalidated
                -128 -> BiometricOutcome.Cancelled // errSecUserCanceled
                else -> BiometricOutcome.Failed("Biometric check failed ($status)").also { log.w { "Keychain read failed: $status" } }
            }
        }
    }

    override fun forget(alias: String) {
        val q = query(alias)
        SecItemDelete(q)
        CFRelease(q)
    }
}

/** Phase 9: online/offline from Network.framework's path monitor (no request is made to find out). */
class IosConnectivity : ConnectivityMonitor {
    private val _online = MutableStateFlow(true)
    override val online: StateFlow<Boolean> = _online
    private val monitor = nw_path_monitor_create()

    init {
        nw_path_monitor_set_update_handler(monitor) { path -> _online.value = nw_path_get_status(path) == nw_path_status_satisfied }
        nw_path_monitor_set_queue(monitor, dispatch_get_global_queue(0, 0u))
        nw_path_monitor_start(monitor)
    }
}
