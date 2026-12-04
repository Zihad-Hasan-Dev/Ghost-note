package com.ghostnotes.shared.domain.security

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppLifecycleState
import com.ghostnotes.shared.core.AppLifecycleTracker
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.appCatching
import com.ghostnotes.shared.data.GhostJson
import com.ghostnotes.shared.data.backup.Sha256
import com.ghostnotes.shared.domain.special.VaultCrypto
import com.ghostnotes.shared.domain.special.VaultSession
import com.ghostnotes.shared.platform.BiometricAuthenticator
import com.ghostnotes.shared.platform.BiometricOutcome
import com.ghostnotes.shared.platform.BiometricStatus
import com.ghostnotes.shared.platform.CryptoPrimitives
import com.ghostnotes.shared.platform.SecureStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** The app lock's PIN verifier: PBKDF2-HMAC-SHA256 of the PIN. The PIN itself is never stored. */
@Serializable
data class PinVerifier(val salt: String, val iterations: Int, val hash: String, val length: Int)

/** A biometric gate: a random token sealed by the platform's biometric key; only its hash is kept in clear. */
@Serializable
data class BiometricEnrollment(val handle: String, val tokenSha256: String)

/**
 * SECURE LOCAL PREFERENCES. Everything about security is kept in the Keystore/Keychain-backed [SecureStore], never in
 * the plain settings table, so it cannot be read or changed by editing the database and is not part of backups.
 */
@Serializable
data class SecuritySettings(
    val pin: PinVerifier? = null,
    /** Lock again after the app has been in the background this long (0 = at once). */
    val relockAfterMs: Long = 0,
    val appBiometrics: BiometricEnrollment? = null,
    /** Hide the app's content in the recent-apps switcher and block screenshots. */
    val privacyScreen: Boolean = false,
    val failedAttempts: Int = 0,
    val lockoutUntilMs: Long = 0,
    /** Protected ghosts that can also be unlocked with biometrics: id → sealed content key handle. */
    val ghostBiometrics: Map<String, String> = emptyMap(),
    /** Locked collections that can also be opened with biometrics. */
    val collectionBiometrics: Map<String, BiometricEnrollment> = emptyMap(),
    /** How long unlocked protected ghosts and collections stay open in the background (Phase 7 default: 30 s). */
    val vaultGraceMs: Long = VaultSession.BACKGROUND_GRACE_MS,
) {
    val appLockEnabled: Boolean get() = pin != null

    companion object {
        val RELOCK_OPTIONS = listOf(0L, 30_000L, 60_000L, 5 * 60_000L, 15 * 60_000L)
    }
}

class SecurePreferences(private val store: SecureStore) {
    private val log = Logger.withTag("SecurePrefs")
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<SecuritySettings> = _settings.asStateFlow()
    val backend: String get() = store.backendDescription

    private fun load(): SecuritySettings {
        val raw = (store.getString(KEY) as? AppResult.Ok)?.value ?: return SecuritySettings()
        return runCatching { GhostJson.decodeFromString(SecuritySettings.serializer(), raw) }.getOrElse {
            // Never unlock because of a damaged value: keep the PIN unknown → the lock cannot be passed, so report it.
            log.e(it) { "Security settings could not be read" }
            SecuritySettings()
        }
    }

    fun update(transform: (SecuritySettings) -> SecuritySettings): AppResult<SecuritySettings> {
        val next = transform(_settings.value)
        return when (val r = store.putString(KEY, GhostJson.encodeToString(SecuritySettings.serializer(), next))) {
            is AppResult.Ok -> { _settings.value = next; AppResult.Ok(next) }
            is AppResult.Err -> r
        }
    }

    /** Erase all: forget every security setting (used by "Delete all my data"). */
    fun clear(): AppResult<Unit> = store.remove(KEY).also { _settings.value = SecuritySettings() }

    companion object { const val KEY = "security.settings.v1" }
}

/** Pure rules for wrong PINs and relocking, unit-tested. */
object LockPolicy {
    const val FREE_ATTEMPTS = 4
    const val FIRST_LOCKOUT_MS = 30_000L
    const val MAX_LOCKOUT_MS = 15 * 60_000L
    const val MIN_PIN = 4
    const val MAX_PIN = 12

    /** After [failures] wrong PINs in a row: how long entry is blocked (0 = not blocked). */
    fun lockoutAfter(failures: Int): Long = if (failures <= FREE_ATTEMPTS) 0 else {
        val doublings = (failures - FREE_ATTEMPTS - 1).coerceAtMost(10)
        (FIRST_LOCKOUT_MS shl doublings).coerceAtMost(MAX_LOCKOUT_MS)
    }

    fun pinProblem(pin: String): String? = when {
        pin.any { !it.isDigit() } -> "Use digits only"
        pin.length < MIN_PIN -> "Use at least $MIN_PIN digits"
        pin.length > MAX_PIN -> "Use at most $MAX_PIN digits"
        pin.toSet().size == 1 -> "Avoid a PIN of one repeated digit"
        pin.length >= 4 && pin.zipWithNext().all { (a, b) -> b - a == 1 } -> "Avoid a run like 1234"
        else -> null
    }

    /** Whether returning to the foreground after [backgroundMs] in the background must ask for the PIN again. */
    fun mustRelock(backgroundMs: Long, relockAfterMs: Long): Boolean = backgroundMs >= relockAfterMs
}

sealed interface LockState {
    data object Disabled : LockState
    data object Unlocked : LockState
    data class Locked(val lockedOutUntilMs: Long = 0) : LockState
}

sealed interface UnlockResult {
    data object Ok : UnlockResult
    data class Wrong(val attemptsBeforeDelay: Int) : UnlockResult
    data class LockedOut(val untilMs: Long) : UnlockResult
    data class Error(val message: String) : UnlockResult
}

/** Proves the device owner is present with biometrics, for one named purpose ("app", "collection:<id>"). */
class BiometricGate(private val biometrics: BiometricAuthenticator) {
    val status: BiometricStatus get() = biometrics.status()
    val label: String get() = biometrics.label

    suspend fun enroll(alias: String, reason: String): BiometricOutcome<BiometricEnrollment> {
        val token = CryptoPrimitives.randomBytes(32)
        return when (val r = biometrics.seal(alias, token, reason)) {
            is BiometricOutcome.Success -> BiometricOutcome.Success(BiometricEnrollment(VaultCrypto.b64(r.value), Sha256.hex(token)))
            is BiometricOutcome.Failed -> r
            BiometricOutcome.Cancelled -> BiometricOutcome.Cancelled
            BiometricOutcome.KeyInvalidated -> BiometricOutcome.KeyInvalidated
        }
    }

    suspend fun verify(alias: String, enrollment: BiometricEnrollment, reason: String): BiometricOutcome<Unit> =
        when (val r = biometrics.open(alias, VaultCrypto.unb64(enrollment.handle), reason)) {
            is BiometricOutcome.Success ->
                if (VaultCrypto.constantTimeEquals(Sha256.hex(r.value).encodeToByteArray(), enrollment.tokenSha256.encodeToByteArray())) BiometricOutcome.Success(Unit)
                else BiometricOutcome.Failed("Biometric check did not match")
            is BiometricOutcome.Failed -> r
            BiometricOutcome.Cancelled -> BiometricOutcome.Cancelled
            BiometricOutcome.KeyInvalidated -> BiometricOutcome.KeyInvalidated
        }

    fun forget(alias: String) = biometrics.forget(alias)
}

/**
 * THE APP LOCK. Optional; off until the user sets a PIN. While locked, the UI shows only the lock screen. It locks at
 * start, on "Lock now", and after the app has been in the background for the chosen time. Wrong PINs are slowed down
 * (30 s after the fifth, doubling up to 15 min), and the count survives restarts. Locking the app also locks every
 * unlocked protected ghost and collection.
 */
class AppLockService(
    private val prefs: SecurePreferences,
    private val gate: BiometricGate,
    private val vault: VaultSession,
    lifecycle: AppLifecycleTracker?,
    scope: CoroutineScope?,
    private val clock: AppClock = AppClock.System,
    private val iterations: Int = VaultCrypto.ITERATIONS,
    private val work: CoroutineDispatcher = Dispatchers.Default,
) {
    private val log = Logger.withTag("AppLock")
    private val mutex = Mutex()
    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<LockState> = _state.asStateFlow()
    val settings: StateFlow<SecuritySettings> get() = prefs.settings
    private var backgroundSince: Long? = null

    init {
        vault.graceMs = prefs.settings.value.vaultGraceMs
        if (lifecycle != null && scope != null) scope.launch {
            lifecycle.state.collect { s ->
                when (s) {
                    AppLifecycleState.BACKGROUND -> {
                        backgroundSince = clock.now().toEpochMilliseconds()
                        if (prefs.settings.value.appLockEnabled && prefs.settings.value.relockAfterMs == 0L) lock("app in background")
                    }
                    AppLifecycleState.FOREGROUND -> {
                        val since = backgroundSince
                        backgroundSince = null
                        if (since != null && prefs.settings.value.appLockEnabled && _state.value == LockState.Unlocked &&
                            LockPolicy.mustRelock(clock.now().toEpochMilliseconds() - since, prefs.settings.value.relockAfterMs)
                        ) lock("away too long")
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun initialState(): LockState {
        val s = prefs.settings.value
        return if (s.appLockEnabled) LockState.Locked(s.lockoutUntilMs) else LockState.Disabled
    }

    val biometricStatus: BiometricStatus get() = gate.status
    val biometricLabel: String get() = gate.label

    fun lock(reason: String = "Lock now") {
        vault.lockAll(reason)
        if (prefs.settings.value.appLockEnabled) {
            _state.value = LockState.Locked(prefs.settings.value.lockoutUntilMs)
            log.i { "App locked ($reason)" }
        }
    }

    private suspend fun derive(pin: String, salt: ByteArray, iter: Int): ByteArray = withContext(work) { CryptoPrimitives.pbkdf2Sha256(pin, salt, iter, 32) }

    suspend fun enable(pin: String, relockAfterMs: Long = 0): AppResult<Unit> = mutex.withLock {
        appCatching {
            LockPolicy.pinProblem(pin)?.let { throw AppException(AppError.Validation(it)) }
            val salt = CryptoPrimitives.randomBytes(16)
            val hash = derive(pin, salt, iterations)
            prefs.update { it.copy(pin = PinVerifier(VaultCrypto.b64(salt), iterations, VaultCrypto.b64(hash), pin.length), relockAfterMs = relockAfterMs, failedAttempts = 0, lockoutUntilMs = 0) }.orThrow()
            _state.value = LockState.Unlocked
            log.i { "App lock turned on" }
        }
    }

    private suspend fun check(pin: String): Boolean {
        val v = prefs.settings.value.pin ?: return false
        return VaultCrypto.constantTimeEquals(derive(pin, VaultCrypto.unb64(v.salt), v.iterations), VaultCrypto.unb64(v.hash))
    }

    suspend fun unlock(pin: String): UnlockResult = mutex.withLock {
        val s = prefs.settings.value
        if (!s.appLockEnabled) { _state.value = LockState.Disabled; return UnlockResult.Ok }
        val now = clock.now().toEpochMilliseconds()
        if (s.lockoutUntilMs > now) return UnlockResult.LockedOut(s.lockoutUntilMs)
        if (check(pin)) {
            prefs.update { it.copy(failedAttempts = 0, lockoutUntilMs = 0) }
            _state.value = LockState.Unlocked
            log.i { "Unlocked with PIN" }
            return UnlockResult.Ok
        }
        val failures = s.failedAttempts + 1
        val delay = LockPolicy.lockoutAfter(failures)
        val until = if (delay > 0) now + delay else 0
        prefs.update { it.copy(failedAttempts = failures, lockoutUntilMs = until) }
        _state.value = LockState.Locked(until)
        log.w { "Wrong PIN ($failures in a row)" }
        if (delay > 0) UnlockResult.LockedOut(until) else UnlockResult.Wrong(LockPolicy.FREE_ATTEMPTS - failures + 1)
    }

    suspend fun unlockWithBiometrics(): UnlockResult {
        val e = prefs.settings.value.appBiometrics ?: return UnlockResult.Error("Biometric unlock is off")
        return when (val r = gate.verify(APP_ALIAS, e, "Unlock Ghost Notes")) {
            is BiometricOutcome.Success -> {
                prefs.update { it.copy(failedAttempts = 0, lockoutUntilMs = 0) }
                _state.value = LockState.Unlocked
                log.i { "Unlocked with biometrics" }
                UnlockResult.Ok
            }
            BiometricOutcome.Cancelled -> UnlockResult.Error("")
            is BiometricOutcome.Failed -> UnlockResult.Error(r.message)
            BiometricOutcome.KeyInvalidated -> {
                prefs.update { it.copy(appBiometrics = null) }
                gate.forget(APP_ALIAS)
                UnlockResult.Error("Your fingerprints or face changed, so biometric unlock was turned off. Enter your PIN, then turn it on again.")
            }
        }
    }

    suspend fun changePin(current: String, next: String): AppResult<Unit> = appCatching {
        if (!check(current)) throw AppException(AppError.Validation("The current PIN is wrong"))
        enable(next, prefs.settings.value.relockAfterMs).orThrow()
    }

    /** Turns the app lock off (needs the PIN). Biometric unlock of the app is removed with it. */
    suspend fun disable(pin: String): AppResult<Unit> = mutex.withLock {
        appCatching {
            if (!check(pin)) throw AppException(AppError.Validation("Wrong PIN"))
            gate.forget(APP_ALIAS)
            prefs.update { it.copy(pin = null, appBiometrics = null, failedAttempts = 0, lockoutUntilMs = 0) }.orThrow()
            _state.value = LockState.Disabled
            log.i { "App lock turned off" }
        }
    }

    suspend fun enableBiometrics(): AppResult<Unit> = appCatching {
        if (!prefs.settings.value.appLockEnabled) throw AppException(AppError.Validation("Set a PIN first"))
        when (val r = gate.enroll(APP_ALIAS, "Confirm to unlock Ghost Notes with ${gate.label.lowercase()}")) {
            is BiometricOutcome.Success -> prefs.update { it.copy(appBiometrics = r.value) }.orThrow()
            BiometricOutcome.Cancelled -> throw AppException(AppError.Validation("Cancelled"))
            is BiometricOutcome.Failed -> throw AppException(AppError.Unsupported(r.message))
            BiometricOutcome.KeyInvalidated -> throw AppException(AppError.Unsupported("Biometrics changed; try again"))
        }
    }

    fun disableBiometrics(): AppResult<Unit> = appCatching {
        gate.forget(APP_ALIAS)
        prefs.update { it.copy(appBiometrics = null) }.orThrow()
    }

    fun setRelockAfter(ms: Long) = prefs.update { it.copy(relockAfterMs = ms) }
    fun setPrivacyScreen(on: Boolean) = prefs.update { it.copy(privacyScreen = on) }
    fun setVaultGrace(ms: Long) = prefs.update { it.copy(vaultGraceMs = ms) }.also { vault.graceMs = ms }

    companion object { const val APP_ALIAS = "ghostnotes.applock" }
}

internal fun <T> AppResult<T>.orThrow(): T = when (this) { is AppResult.Ok -> value; is AppResult.Err -> throw AppException(error) }
