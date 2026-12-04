package com.ghostnotes.ui.feature.special

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.special.CapsuleState
import com.ghostnotes.shared.domain.special.Capsules
import com.ghostnotes.shared.domain.special.DateCondition
import com.ghostnotes.shared.domain.special.GhostMoment
import com.ghostnotes.shared.domain.special.MomentRepository
import com.ghostnotes.shared.domain.special.ProtectionService
import com.ghostnotes.shared.domain.special.SecretSettings
import com.ghostnotes.shared.domain.special.SpecialRepository
import com.ghostnotes.shared.domain.special.TimeCapsule
import com.ghostnotes.shared.domain.special.VisibilityConditions
import com.ghostnotes.shared.domain.special.VisibilityEngine
import com.ghostnotes.shared.domain.special.VisibilityPolicy
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.PermissionController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Clock

/** Time, visibility, privacy and memories of one ghost. */
class SpecialViewModel(
    private val objectIdArg: String,
    private val objects: GhostObjectRepository,
    private val special: SpecialRepository,
    val protection: ProtectionService,
    private val momentRepo: MomentRepository,
    private val permissions: PermissionController,
    /** Phase 9: biometric unlock of this ghost (optional). */
    val biometrics: com.ghostnotes.shared.domain.security.ProtectedBiometrics? = null,
) : ViewModel() {
    private val _bioOn = MutableStateFlow(false)
    val biometricOn: StateFlow<Boolean> = _bioOn.asStateFlow()
    fun refreshBiometric() { _bioOn.value = biometrics?.ghostEnabled(GhostId(objectIdArg)) == true }

    fun setBiometric(on: Boolean) = viewModelScope.launch {
        val b = biometrics ?: return@launch
        val r = if (on) b.enableForGhost(GhostId(objectIdArg)) else b.disableForGhost(GhostId(objectIdArg))
        refreshBiometric()
        if (!(r is AppResult.Err && r.error.message == "Cancelled")) report(r, if (on) "${b.label} can now unlock it too. The password still works." else "${b.label} unlock turned off")
    }

    val id = GhostId(objectIdArg)
    private val sharing = SharingStarted.WhileSubscribed(5_000)

    val obj: StateFlow<GhostObject?> = objects.observe(id).stateIn(viewModelScope, sharing, null)
    val momentList: StateFlow<List<GhostMoment>> = momentRepo.observeForObject(id).stateIn(viewModelScope, sharing, emptyList())
    val unlocked: StateFlow<Set<GhostId>> = protection.session.unlockedIds

    private val _policy = MutableStateFlow<VisibilityPolicy?>(null)
    /** The visibility being edited (saved with [saveVisibility]). */
    val policy: StateFlow<VisibilityPolicy?> = _policy.asStateFlow()
    private val _capsule = MutableStateFlow<TimeCapsule?>(null)
    /** The capsule draft being edited, before it is saved. */
    val capsuleDraft: StateFlow<TimeCapsule?> = _capsule.asStateFlow()
    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)
    val message: StateFlow<Pair<String, Boolean>?> = _message.asStateFlow()
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()

    init {
        viewModelScope.launch {
            val o = objects.observe(id).filterNotNull().first()
            _policy.value = o.special.visibility
            _capsule.value = o.special.capsule?.takeIf { it.sealedAtMs == null }
        }
    }

    private fun now() = Clock.System.now().toEpochMilliseconds()

    private fun report(r: AppResult<*>, ok: String) {
        _message.value = when (r) {
            is AppResult.Ok -> ok to false
            is AppResult.Err -> r.error.message to true
        }
    }

    // Visibility ---------------------------------------------------------------------------------------

    fun editPolicy(transform: (VisibilityPolicy) -> VisibilityPolicy) { _policy.update { transform(it ?: VisibilityPolicy()) }; _message.value = null }
    fun editConditions(transform: (VisibilityConditions) -> VisibilityConditions) = editPolicy { it.copy(conditions = transform(it.conditions)) }

    fun addDate(start: String, end: String?, yearly: Boolean) = editConditions { c ->
        if (c.dates.size >= VisibilityConditions.MAX_DATES) c else c.copy(dates = (c.dates + DateCondition(start, end?.takeIf { it != start }, yearly)).distinct())
    }

    fun removeDate(d: DateCondition) = editConditions { it.copy(dates = it.dates - d) }

    /** Null if the edited policy can be saved now. */
    fun policyProblem(): String? = _policy.value?.let { VisibilityEngine.validate(it, now()) }

    fun saveVisibility() = viewModelScope.launch {
        val p = _policy.value ?: return@launch
        report(special.setVisibility(id, p), "Visibility saved")
    }

    fun setManual(on: Boolean) = viewModelScope.launch {
        val current = obj.value?.special?.visibility ?: return@launch
        val next = current.copy(manualOn = on)
        _policy.update { it?.copy(manualOn = on) }
        report(special.setVisibility(id, next), if (on) "Switched on: shown in the world" else "Switched off: hidden from the Map and AR")
    }

    // Time capsule -------------------------------------------------------------------------------------

    fun startCapsule() { _capsule.value = TimeCapsule(unlockAtMs = now() + 7L * 86_400_000L); _message.value = null }
    fun editCapsule(transform: (TimeCapsule) -> TimeCapsule) { _capsule.update { it?.let(transform) }; _message.value = null }
    fun capsuleProblem(): String? = _capsule.value?.let { Capsules.validate(it, now()) }

    fun saveCapsuleDraft() = viewModelScope.launch {
        val c = _capsule.value ?: return@launch
        report(special.setCapsuleDraft(id, c), "Capsule draft saved. You can still edit the ghost until you seal it.")
    }

    fun seal() = viewModelScope.launch {
        val c = _capsule.value ?: return@launch
        val saved = special.setCapsuleDraft(id, c)
        if (saved is AppResult.Err) { report(saved, ""); return@launch }
        when (val r = special.sealCapsule(id)) {
            is AppResult.Ok -> {
                _capsule.value = null
                _message.value = "Sealed. It opens ${SpecialText.at(r.value.unlockAtMs)}." to false
                // The opening is announced by a notification, if the user allows them.
                if (r.value.notify && !permissions.status(AppPermission.NOTIFICATIONS).isGranted) permissions.request(AppPermission.NOTIFICATIONS)
            }
            is AppResult.Err -> report(r, "")
        }
    }

    fun removeCapsule() = viewModelScope.launch {
        val r = special.removeCapsule(id)
        if (r is AppResult.Ok) _capsule.value = null
        report(r, "It is no longer a time capsule")
    }

    fun discardDraftEdits() { _capsule.value = obj.value?.special?.capsule?.takeIf { it.sealedAtMs == null } }

    fun open() = viewModelScope.launch { report(special.openCapsule(id), "The capsule is open") }

    fun capsuleState(): CapsuleState? = obj.value?.special?.capsule?.let { Capsules.state(it, now()) }

    // Privacy ------------------------------------------------------------------------------------------

    fun setSecret(on: Boolean, hideTitle: Boolean) = viewModelScope.launch {
        report(special.setSecret(id, if (on) SecretSettings(hideTitle) else null), if (on) "Secret: veiled until you reveal it on its page" else "No longer secret")
    }

    private fun guarded(label: String, block: suspend () -> AppResult<Unit>, ok: String) = viewModelScope.launch {
        _busy.value = label
        val r = block()
        _busy.value = null
        report(r, ok)
    }

    fun protect(password: String, confirm: String, hint: String) {
        if (password != confirm) { _message.value = "The two passwords are not the same" to true; return }
        guarded("Encrypting…", { protection.protect(id, password, hint) }, "Protected. Its content and files are now encrypted on this device.")
    }

    fun unlock(password: String) = guarded("Unlocking…", { protection.unlock(id, password) }, "Unlocked until the app locks again")
    fun lockNow() { protection.lock(id); _message.value = "Locked" to false }
    fun changePassword(current: String, next: String, confirm: String, hint: String) {
        if (next != confirm) { _message.value = "The two new passwords are not the same" to true; return }
        guarded("Changing the password…", { protection.changePassword(id, current, next, hint) }, "Password changed")
    }
    fun unprotect(password: String) = guarded("Decrypting…", { protection.unprotect(id, password) }, "Password removed. It is stored unencrypted again.")

    val isProtected: Boolean get() = obj.value?.content is GhostContent.Protected

    // Memories -----------------------------------------------------------------------------------------

    fun setDone(m: GhostMoment, done: Boolean) = viewModelScope.launch { report(momentRepo.setDone(m.id, done), if (done) "Marked as done" else "Marked as not done") }
    fun deleteMoment(m: GhostMoment) = viewModelScope.launch { report(momentRepo.delete(m.id), "Memory deleted") }

    fun clearMessage() { _message.value = null }
}
