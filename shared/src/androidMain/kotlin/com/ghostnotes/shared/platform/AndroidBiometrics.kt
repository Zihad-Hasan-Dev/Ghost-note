package com.ghostnotes.shared.platform

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import co.touchlab.kermit.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume

/**
 * Phase 9: biometrics through the platform BiometricPrompt (Android 9+, no support library) with a CryptoObject.
 * Each alias has its own AES-256-GCM Keystore key that needs a strong biometric for every use and is invalidated by
 * the system when biometrics are enrolled or removed. `MainActivity` binds itself so the prompt has a window.
 */
class AndroidBiometrics(private val context: Context) : BiometricAuthenticator {
    private val log = Logger.withTag("Biometrics")
    private var activity: WeakReference<Activity>? = null

    fun bind(activity: Activity) { this.activity = WeakReference(activity) }

    override val label: String = "Fingerprint or face"

    override fun status(): BiometricStatus {
        if (Build.VERSION.SDK_INT < 28) return BiometricStatus.UNAVAILABLE
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        if (keyguard?.isDeviceSecure != true) return BiometricStatus.NOT_ENROLLED
        if (Build.VERSION.SDK_INT >= 30) {
            val bm = context.getSystemService(BiometricManager::class.java) ?: return BiometricStatus.NO_HARDWARE
            return when (bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
                BiometricManager.BIOMETRIC_SUCCESS -> BiometricStatus.AVAILABLE
                BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricStatus.NOT_ENROLLED
                BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> BiometricStatus.NO_HARDWARE
                else -> BiometricStatus.UNAVAILABLE
            }
        }
        if (Build.VERSION.SDK_INT == 29) {
            val bm = context.getSystemService(BiometricManager::class.java) ?: return BiometricStatus.NO_HARDWARE
            @Suppress("DEPRECATION")
            return when (bm.canAuthenticate()) {
                BiometricManager.BIOMETRIC_SUCCESS -> BiometricStatus.AVAILABLE
                BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricStatus.NOT_ENROLLED
                BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> BiometricStatus.NO_HARDWARE
                else -> BiometricStatus.UNAVAILABLE
            }
        }
        return if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)) BiometricStatus.AVAILABLE else BiometricStatus.NO_HARDWARE
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun key(alias: String, create: Boolean): SecretKey? {
        (keyStore().getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        if (!create) return null
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= 30) spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec.build()) }.generateKey()
    }

    override suspend fun seal(alias: String, secret: ByteArray, reason: String): BiometricOutcome<ByteArray> {
        if (status() != BiometricStatus.AVAILABLE) return BiometricOutcome.Failed("Biometrics are not set up on this device")
        val cipher = try {
            forget(alias) // a fresh key for every enrolment
            Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key(alias, create = true)) }
        } catch (e: KeyPermanentlyInvalidatedException) {
            return BiometricOutcome.KeyInvalidated
        } catch (e: Exception) {
            log.w(e) { "Could not prepare the biometric key" }
            return BiometricOutcome.Failed("Biometric key could not be created")
        }
        return when (val r = prompt(cipher, reason)) {
            is BiometricOutcome.Success -> runCatching { BiometricOutcome.Success(cipher.iv + r.value.doFinal(secret)) }
                .getOrElse { BiometricOutcome.Failed("Biometric encryption failed") }
            is BiometricOutcome.Failed -> r
            BiometricOutcome.Cancelled -> BiometricOutcome.Cancelled
            BiometricOutcome.KeyInvalidated -> BiometricOutcome.KeyInvalidated
        }
    }

    override suspend fun open(alias: String, handle: ByteArray, reason: String): BiometricOutcome<ByteArray> {
        if (handle.size <= IV) return BiometricOutcome.Failed("The stored biometric data is damaged")
        val k = runCatching { key(alias, create = false) }.getOrNull() ?: return BiometricOutcome.KeyInvalidated
        val cipher = try {
            Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, handle.copyOfRange(0, IV))) }
        } catch (e: KeyPermanentlyInvalidatedException) {
            forget(alias)
            return BiometricOutcome.KeyInvalidated
        } catch (e: Exception) {
            log.w(e) { "Could not prepare the biometric key" }
            return BiometricOutcome.Failed("Biometric key could not be used")
        }
        return when (val r = prompt(cipher, reason)) {
            is BiometricOutcome.Success -> runCatching { BiometricOutcome.Success(r.value.doFinal(handle.copyOfRange(IV, handle.size))) }
                .getOrElse { BiometricOutcome.Failed("The stored biometric data is damaged") }
            is BiometricOutcome.Failed -> r
            BiometricOutcome.Cancelled -> BiometricOutcome.Cancelled
            BiometricOutcome.KeyInvalidated -> BiometricOutcome.KeyInvalidated
        }
    }

    override fun forget(alias: String) {
        runCatching { keyStore().deleteEntry(alias) }
    }

    private suspend fun prompt(cipher: Cipher, reason: String): BiometricOutcome<Cipher> = withContext(Dispatchers.Main) {
        if (Build.VERSION.SDK_INT < 28) return@withContext BiometricOutcome.Failed("Needs Android 9 or later")
        val host = activity?.get() ?: return@withContext BiometricOutcome.Failed("Biometrics are not available right now")
        suspendCancellableCoroutine<BiometricOutcome<Cipher>> { cont ->
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            val executor = host.mainExecutor
            val builder = BiometricPrompt.Builder(host)
                .setTitle("Ghost Notes")
                .setSubtitle(reason)
                .setNegativeButton("Cancel", executor) { _, _ -> if (cont.isActive) cont.resume(BiometricOutcome.Cancelled) }
            if (Build.VERSION.SDK_INT >= 30) builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            builder.build().authenticate(BiometricPrompt.CryptoObject(cipher), signal, executor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val c = result.cryptoObject?.cipher
                    if (cont.isActive) cont.resume(if (c != null) BiometricOutcome.Success(c) as BiometricOutcome<Cipher> else BiometricOutcome.Failed("No key was released"))
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (!cont.isActive) return
                    cont.resume(
                        when (errorCode) {
                            BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, BiometricPrompt.BIOMETRIC_ERROR_CANCELED -> BiometricOutcome.Cancelled as BiometricOutcome<Cipher>
                            else -> BiometricOutcome.Failed(errString.toString())
                        },
                    )
                }
                // onAuthenticationFailed (a finger that does not match) keeps the prompt open; the system counts tries.
            })
        }
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV = 12
    }
}

/** Phase 9: online/offline from the system's default network (no network access is made to find out). */
class AndroidConnectivity(context: Context) : ConnectivityMonitor {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val _online = MutableStateFlow(current())
    override val online: StateFlow<Boolean> = _online

    init {
        runCatching {
            cm?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { _online.value = current() }
                override fun onLost(network: Network) { _online.value = current() }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { _online.value = current() }
            })
        }
    }

    private fun current(): Boolean = runCatching {
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)
}
