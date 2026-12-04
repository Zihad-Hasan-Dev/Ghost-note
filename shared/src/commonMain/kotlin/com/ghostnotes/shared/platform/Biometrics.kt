package com.ghostnotes.shared.platform

/*
 * Phase 9: biometric authentication bound to hardware-held keys.
 *
 * Android: the platform BiometricPrompt (Android 9+) with a CryptoObject. The secret is encrypted with an AES-256-GCM
 *   key in the Android Keystore that can only be used right after a strong biometric check and is destroyed by the
 *   system when fingerprints or faces are added or removed.
 * iOS: the secret is a Keychain item with `biometryCurrentSet` access control (This Device Only); reading it shows Face ID
 *   or Touch ID, and the item becomes unreadable when the enrolled biometrics change.
 */

enum class BiometricStatus { AVAILABLE, NOT_ENROLLED, NO_HARDWARE, UNAVAILABLE }

sealed interface BiometricOutcome<out T> {
    data class Success<T>(val value: T) : BiometricOutcome<T>
    data object Cancelled : BiometricOutcome<Nothing>
    data class Failed(val message: String) : BiometricOutcome<Nothing>
    /** Biometrics changed since the secret was stored: it can never be opened again. Use the PIN or password. */
    data object KeyInvalidated : BiometricOutcome<Nothing>
}

interface BiometricAuthenticator {
    fun status(): BiometricStatus

    /** "Fingerprint or face", "Face ID", "Touch ID". */
    val label: String

    /** Shows the biometric prompt and stores [secret] under [alias]. Returns an opaque handle to keep. */
    suspend fun seal(alias: String, secret: ByteArray, reason: String): BiometricOutcome<ByteArray>

    /** Shows the biometric prompt and returns the secret stored by [seal]. */
    suspend fun open(alias: String, handle: ByteArray, reason: String): BiometricOutcome<ByteArray>

    /** Removes the key (Android) or the item (iOS) for [alias]. */
    fun forget(alias: String)
}

/** Used where no biometric hardware or prompt exists (and as a safe default). */
object NoBiometrics : BiometricAuthenticator {
    override fun status() = BiometricStatus.NO_HARDWARE
    override val label = "Biometrics"
    override suspend fun seal(alias: String, secret: ByteArray, reason: String) = BiometricOutcome.Failed("Biometrics are not available on this device")
    override suspend fun open(alias: String, handle: ByteArray, reason: String) = BiometricOutcome.Failed("Biometrics are not available on this device")
    override fun forget(alias: String) = Unit
}

/** Phase 9: whether the device is online. Only map tiles use the network; this lets the Map say why tiles are missing. */
interface ConnectivityMonitor {
    val online: kotlinx.coroutines.flow.StateFlow<Boolean>
}

class StaticConnectivity(online: Boolean = true) : ConnectivityMonitor {
    override val online = kotlinx.coroutines.flow.MutableStateFlow(online)
}
