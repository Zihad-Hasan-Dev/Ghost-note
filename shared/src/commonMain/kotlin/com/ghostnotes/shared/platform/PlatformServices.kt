package com.ghostnotes.shared.platform

import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.spatial.GeoFix
import kotlinx.coroutines.flow.Flow
import kotlinx.io.files.Path
import kotlin.time.Duration

/*
 * Interfaces for platform services. Shared code depends only on these. Android and iOS provide
 * native implementations (Fused Location / Core Location, Keystore / Keychain, and so on).
 */

enum class AppPermission { CAMERA, LOCATION, MICROPHONE, NOTIFICATIONS }

enum class PermissionStatus {
    GRANTED,
    /** Only approximate location was granted (Android 12+ and iOS 14+). */
    GRANTED_APPROXIMATE,
    NOT_DETERMINED,
    DENIED,
    /** Denied, and the system will not ask again. The user must change it in system Settings. */
    DENIED_PERMANENTLY,
    /** Blocked by device policy or parental controls. */
    RESTRICTED;

    val isGranted: Boolean get() = this == GRANTED || this == GRANTED_APPROXIMATE
}

interface PermissionController {
    fun status(permission: AppPermission): PermissionStatus

    /** Shows the system prompt if allowed, and suspends until the user answers. */
    suspend fun request(permission: AppPermission): PermissionStatus
    fun openAppSettings()

    /** Emits whenever permission states may have changed, for example on returning from Settings. */
    val changes: Flow<Unit>
}

enum class LocationAvailability { AVAILABLE, PERMISSION_MISSING, SERVICES_DISABLED, UNSUPPORTED }

/** Geographic location. Feeds only the discovery layer of hybrid positioning. */
interface LocationProvider {
    fun availability(): LocationAvailability
    suspend fun lastKnown(): GeoFix?
    suspend fun currentFix(timeout: Duration): AppResult<GeoFix>

    /**
     * A cold flow of location updates. Updates start when it is collected and stop when
     * collection is cancelled, so collect it lifecycle-aware to save battery in the background.
     */
    fun updates(intervalMillis: Long = 5_000): Flow<GeoFix>
}

/**
 * "Open this ghost" requests from outside the UI (a tapped notification). The app shell navigates to
 * the ghost and consumes the request.
 */
class OpenRequestBus {
    private val _pending = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val pending: kotlinx.coroutines.flow.StateFlow<String?> = _pending
    fun request(objectId: String) { _pending.value = objectId }
    fun consume() { _pending.value = null }
}

/** Stores small secrets encrypted with a hardware-backed key: Android Keystore or iOS Keychain. */
interface SecureStore {
    fun putString(key: String, value: String): AppResult<Unit>
    fun getString(key: String): AppResult<String?>
    fun remove(key: String): AppResult<Unit>
    val backendDescription: String
}

/** App-private folders. Nothing here is visible to other apps or included in cloud backups. */
interface AppDirectories {
    val root: Path
    val media: Path
    val logs: Path
    val cache: Path
    val databaseFile: Path
    fun freeSpaceBytes(): Long?
}

expect object Hashing {
    fun sha256Hex(bytes: ByteArray): String
}

/**
 * Native cryptographic primitives for password protection (Phase 7): `javax.crypto` / `SecureRandom` on
 * Android, CommonCrypto / `SecRandomCopyBytes` on iOS. Composed into encrypt-then-MAC in `VaultCrypto`.
 */
expect object CryptoPrimitives {
    fun randomBytes(count: Int): ByteArray
    fun pbkdf2Sha256(password: String, salt: ByteArray, iterations: Int, keyBytes: Int): ByteArray
    /** AES-256-CBC with PKCS#7 padding. */
    fun aesCbcEncrypt(key: ByteArray, iv: ByteArray, plain: ByteArray): ByteArray
    fun aesCbcDecrypt(key: ByteArray, iv: ByteArray, cipher: ByteArray): ByteArray
    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray
}
