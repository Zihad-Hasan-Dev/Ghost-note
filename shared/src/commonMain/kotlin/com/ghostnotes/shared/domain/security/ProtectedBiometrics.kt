package com.ghostnotes.shared.domain.security

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.appCatching
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.special.CollectionLockService
import com.ghostnotes.shared.domain.special.ProtectionService
import com.ghostnotes.shared.domain.special.VaultCrypto
import com.ghostnotes.shared.platform.BiometricAuthenticator
import com.ghostnotes.shared.platform.BiometricOutcome

/**
 * Phase 9: biometric unlock for password-protected ghosts and locked collections (optional, per item).
 *
 * A ghost: its 64-byte content key is sealed by the platform biometric key (alias `ghostnotes.vault.<id>`), so a
 * successful fingerprint/face check releases the real key and the ghost is decrypted exactly as with its password.
 * The password still works and is still needed after biometrics change (the sealed key is then unusable and removed).
 * A collection: a biometric gate (alias `ghostnotes.collection.<id>`) opens it, like its password does.
 */
class ProtectedBiometrics(
    private val biometrics: BiometricAuthenticator,
    private val prefs: SecurePreferences,
    private val protection: ProtectionService,
    private val collections: CollectionLockService,
) {
    private val log = Logger.withTag("Vault")
    private val gate = BiometricGate(biometrics)
    val label: String get() = biometrics.label
    val available: Boolean get() = biometrics.status() == com.ghostnotes.shared.platform.BiometricStatus.AVAILABLE

    private fun ghostAlias(id: GhostId) = "ghostnotes.vault.${id.value}"
    private fun collectionAlias(id: String) = "ghostnotes.collection.$id"

    fun ghostEnabled(id: GhostId): Boolean = id.value in prefs.settings.value.ghostBiometrics
    fun collectionEnabled(id: String): Boolean = id in prefs.settings.value.collectionBiometrics

    /** The ghost must be unlocked (its key is in memory). */
    suspend fun enableForGhost(id: GhostId): AppResult<Unit> = appCatching {
        val key = protection.session.keyFor(id) ?: throw AppException(AppError.Validation("Unlock it with its password first"))
        when (val r = biometrics.seal(ghostAlias(id), key, "Confirm to unlock this ghost with ${label.lowercase()}")) {
            is BiometricOutcome.Success -> prefs.update { it.copy(ghostBiometrics = it.ghostBiometrics + (id.value to VaultCrypto.b64(r.value))) }.orThrow()
            else -> throw AppException(outcomeError(r))
        }
        log.i { "Biometric unlock on for $id" }
    }

    fun disableForGhost(id: GhostId): AppResult<Unit> = appCatching {
        biometrics.forget(ghostAlias(id))
        prefs.update { it.copy(ghostBiometrics = it.ghostBiometrics - id.value) }.orThrow()
    }

    suspend fun unlockGhost(id: GhostId): AppResult<Unit> = appCatching {
        val handle = prefs.settings.value.ghostBiometrics[id.value] ?: throw AppException(AppError.Validation("Biometric unlock is off for this ghost"))
        when (val r = biometrics.open(ghostAlias(id), VaultCrypto.unb64(handle), "Unlock this ghost")) {
            is BiometricOutcome.Success -> protection.unlockWithKey(id, r.value).orThrow()
            BiometricOutcome.KeyInvalidated -> { disableForGhost(id); throw AppException(outcomeError(r)) }
            else -> throw AppException(outcomeError(r))
        }
    }

    suspend fun enableForCollection(id: String): AppResult<Unit> = appCatching {
        when (val r = gate.enroll(collectionAlias(id), "Confirm to open this collection with ${label.lowercase()}")) {
            is BiometricOutcome.Success -> prefs.update { it.copy(collectionBiometrics = it.collectionBiometrics + (id to r.value)) }.orThrow()
            else -> throw AppException(outcomeError(r))
        }
    }

    fun disableForCollection(id: String): AppResult<Unit> = appCatching {
        gate.forget(collectionAlias(id))
        prefs.update { it.copy(collectionBiometrics = it.collectionBiometrics - id) }.orThrow()
    }

    suspend fun openCollection(id: String): AppResult<Unit> = appCatching {
        val e = prefs.settings.value.collectionBiometrics[id] ?: throw AppException(AppError.Validation("Biometric opening is off for this collection"))
        when (val r = gate.verify(collectionAlias(id), e, "Open this collection")) {
            is BiometricOutcome.Success -> collections.session.openCollection(id)
            BiometricOutcome.KeyInvalidated -> { disableForCollection(id); throw AppException(outcomeError(r)) }
            else -> throw AppException(outcomeError(r))
        }
    }

    /** Removes biometric keys of ghosts that are no longer protected and collections that are no longer locked. */
    fun prune(protectedGhosts: Set<String>, lockedCollections: Set<String>) {
        val s = prefs.settings.value
        val staleGhosts = s.ghostBiometrics.keys - protectedGhosts
        val staleCollections = s.collectionBiometrics.keys - lockedCollections
        if (staleGhosts.isEmpty() && staleCollections.isEmpty()) return
        staleGhosts.forEach { biometrics.forget(ghostAlias(GhostId(it))) }
        staleCollections.forEach { gate.forget(collectionAlias(it)) }
        prefs.update { it.copy(ghostBiometrics = it.ghostBiometrics - staleGhosts, collectionBiometrics = it.collectionBiometrics - staleCollections) }
        log.i { "Removed ${staleGhosts.size + staleCollections.size} biometric key(s) no longer needed" }
    }

    private fun outcomeError(r: BiometricOutcome<*>): AppError = when (r) {
        BiometricOutcome.Cancelled -> AppError.Validation("Cancelled")
        is BiometricOutcome.Failed -> AppError.Validation(r.message)
        BiometricOutcome.KeyInvalidated -> AppError.Validation("Your fingerprints or face changed, so biometric unlock was turned off here. Use the password.")
        is BiometricOutcome.Success -> AppError.Unexpected("unexpected")
    }
}
