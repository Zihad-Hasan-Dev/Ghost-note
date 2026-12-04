package com.ghostnotes.ui.feature.security

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.security.AppLockService
import com.ghostnotes.shared.domain.security.LockPolicy
import com.ghostnotes.shared.domain.security.LockState
import com.ghostnotes.shared.domain.security.SecuritySettings
import com.ghostnotes.shared.domain.security.UnlockResult
import com.ghostnotes.shared.domain.special.ProtectionService
import com.ghostnotes.shared.platform.BiometricStatus
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostDivider
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.InfoRow
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.StatusPill
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.designsystem.Tone
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import kotlin.time.Clock

/* ------------------------------------------------------------------------------------------------
 * The lock screen (covers the whole app while it is locked)
 * --------------------------------------------------------------------------------------------- */

class LockViewModel(private val lock: AppLockService) : ViewModel() {
    val state: StateFlow<LockState> = lock.state
    val settings: StateFlow<SecuritySettings> = lock.settings
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()
    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()
    val biometricsReady: Boolean get() = settings.value.appBiometrics != null && lock.biometricStatus == BiometricStatus.AVAILABLE
    val biometricLabel: String get() = lock.biometricLabel

    fun submit(pin: String) = viewModelScope.launch {
        _checking.value = true
        val r = lock.unlock(pin)
        _checking.value = false
        _message.value = when (r) {
            UnlockResult.Ok -> null
            is UnlockResult.Wrong -> if (r.attemptsBeforeDelay > 1) "Wrong PIN. ${r.attemptsBeforeDelay} tries before a pause." else "Wrong PIN. One more try before a pause."
            is UnlockResult.LockedOut -> "Too many wrong PINs."
            is UnlockResult.Error -> r.message
        }
    }

    fun biometrics() = viewModelScope.launch {
        when (val r = lock.unlockWithBiometrics()) {
            UnlockResult.Ok -> _message.value = null
            is UnlockResult.Error -> if (r.message.isNotBlank()) _message.value = r.message
            else -> Unit
        }
    }
}

/**
 * While the app is locked an opaque lock screen covers everything. The app underneath stays where it was (an open
 * studio keeps its work), but it is hidden from accessibility services, receives no touches and Back does nothing.
 */
@Composable
fun AppLockGate(content: @Composable () -> Unit) {
    val vm: LockViewModel = koinViewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val locked = state is LockState.Locked
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().then(if (locked) Modifier.clearAndSetSemantics { } else Modifier)) { content() }
        if (locked) {
            androidx.compose.ui.backhandler.BackHandler(enabled = true) { }
            Surface(
                Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
                color = MaterialTheme.colorScheme.background,
            ) {
                com.ghostnotes.ui.designsystem.GhostBackground { LockScreen(vm, state as LockState.Locked) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LockScreen(vm: LockViewModel, state: LockState.Locked) {
    val message by vm.message.collectAsStateWithLifecycle()
    val haptics = com.ghostnotes.ui.designsystem.rememberGhostHaptics()
    LaunchedEffect(message) { if (message != null) haptics.reject() }
    val checking by vm.checking.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var pin by remember { mutableStateOf("") }
    var now by remember { mutableStateOf(Clock.System.now().toEpochMilliseconds()) }
    LaunchedEffect(state.lockedOutUntilMs) {
        while (state.lockedOutUntilMs > now) { delay(1_000); now = Clock.System.now().toEpochMilliseconds() }
        now = Clock.System.now().toEpochMilliseconds()
    }
    val waitS = ((state.lockedOutUntilMs - now) / 1000).coerceAtLeast(0)
    LaunchedEffect(Unit) { if (vm.biometricsReady) vm.biometrics() }
    val length = settings.pin?.length ?: LockPolicy.MIN_PIN
    LaunchedEffect(pin) { if (pin.length == length) { vm.submit(pin); pin = "" } }

    Box(Modifier.fillMaxSize().semantics { contentDescription = "Ghost Notes is locked" }, contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 360.dp).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(GhostIcons.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
            Text("Ghost Notes is locked", style = MaterialTheme.typography.headlineSmall)
            Text(if (waitS > 0) "Try again in ${waitS} s" else "Enter your PIN", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                repeat(length) { i ->
                    Box(Modifier.size(14.dp).background(if (i < pin.length) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape))
                }
            }
            message?.let { Text(it, color = GhostTheme.colors.danger, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center) }
            val enabled = waitS == 0L && !checking
            val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "bio", "0", "del")
            FlowRow(maxItemsInEachRow = 3, horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                keys.forEach { k ->
                    when (k) {
                        "bio" -> if (vm.biometricsReady) PadKey(vm.biometricLabel.split(' ').first(), "Unlock with ${vm.biometricLabel}", enabled) { vm.biometrics() } else Spacer(Modifier.size(72.dp))
                        "del" -> PadKey("⌫", "Delete digit", enabled && pin.isNotEmpty()) { pin = pin.dropLast(1) }
                        else -> PadKey(k, k, enabled && pin.length < length) { pin += k }
                    }
                }
            }
            if (checking) Text("Checking…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PadKey(label: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick, enabled = enabled, shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.size(72.dp).semantics { contentDescription = description }.testTag("pin_$label"),
    ) {
        Box(contentAlignment = Alignment.Center) { Text(label, style = if (label.length == 1) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.labelMedium) }
    }
}

/* ------------------------------------------------------------------------------------------------
 * Settings → Security
 * --------------------------------------------------------------------------------------------- */

class SecurityViewModel(
    private val lock: AppLockService,
    private val protection: ProtectionService,
    private val objects: com.ghostnotes.shared.domain.library.LibraryRepository,
    private val collections: com.ghostnotes.shared.domain.places.CollectionRepository,
    private val biometricsVault: com.ghostnotes.shared.domain.security.ProtectedBiometrics,
    private val prefs: com.ghostnotes.shared.domain.security.SecurePreferences,
) : ViewModel() {
    val settings: StateFlow<SecuritySettings> = lock.settings
    val biometricStatus: BiometricStatus get() = lock.biometricStatus
    val biometricLabel: String get() = lock.biometricLabel
    val keyBackend: String get() = prefs.backend
    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)
    val message: StateFlow<Pair<String, Boolean>?> = _message.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    data class Protected(val ghosts: Int, val collections: Int)
    private val _protected = MutableStateFlow(Protected(0, 0))
    val protectedCounts: StateFlow<Protected> = _protected.asStateFlow()

    init {
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(objects.observeAllObjects(), collections.observeAll()) { objs, cols ->
                val ghostIds = objs.filter { it.content is com.ghostnotes.shared.domain.model.GhostContent.Protected }.mapTo(HashSet()) { it.id.value }
                val colIds = cols.filter { it.lock != null }.mapTo(HashSet()) { it.id }
                biometricsVault.prune(ghostIds, colIds)
                Protected(ghostIds.size, colIds.size)
            }.collect { _protected.value = it }
        }
    }

    private fun run(ok: String, block: suspend () -> AppResult<*>) = viewModelScope.launch {
        _busy.value = true
        val r = block()
        _busy.value = false
        _message.value = when (r) {
            is AppResult.Ok -> ok to false
            is AppResult.Err -> if (r.error.message == "Cancelled") null else r.error.message to true
        }
    }

    fun enable(pin: String, again: String) {
        if (pin != again) { _message.value = "The two PINs are not the same" to true; return }
        run("App lock is on. Ghost Notes asks for the PIN when it starts and when you come back.") { lock.enable(pin, settings.value.relockAfterMs) }
    }
    fun change(current: String, next: String, again: String) {
        if (next != again) { _message.value = "The two new PINs are not the same" to true; return }
        run("PIN changed") { lock.changePin(current, next) }
    }
    fun disable(pin: String) = run("App lock is off") { lock.disable(pin) }
    fun setBiometrics(on: Boolean) = run(if (on) "$biometricLabel can unlock the app" else "$biometricLabel unlock is off") { if (on) lock.enableBiometrics() else lock.disableBiometrics() }
    fun setRelock(ms: Long) = run("Saved") { lock.setRelockAfter(ms) }
    fun setPrivacyScreen(on: Boolean) = run(if (on) "The app's content is hidden in recent apps and screenshots are blocked" else "Privacy screen off") { lock.setPrivacyScreen(on) }
    fun setVaultGrace(ms: Long) = run("Saved") { lock.setVaultGrace(ms) }
    fun lockNow() { _message.value = null; lock.lock("Lock now") }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SecurityScreen(onBack: () -> Unit, vm: SecurityViewModel = koinViewModel()) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val counts by vm.protectedCounts.collectAsStateWithLifecycle()
    var mode by remember { mutableStateOf(0) } // 1 set, 2 change, 3 turn off
    var a by remember { mutableStateOf("") }
    var b by remember { mutableStateOf("") }
    var c by remember { mutableStateOf("") }
    fun reset() { mode = 0; a = ""; b = ""; c = "" }

    DetailScreen(title = "Security", onBack = onBack) {
        message?.let { (text, error) -> Text(text, color = if (error) GhostTheme.colors.danger else GhostTheme.colors.info, style = MaterialTheme.typography.bodyMedium) }

        SectionLabel("App lock")
        GhostCard {
            CardTitle(GhostIcons.Lock, "App lock") { StatusPill(if (s.appLockEnabled) "On" else "Off", if (s.appLockEnabled) Tone.POSITIVE else Tone.NEUTRAL) }
            Text(
                "Optional. With a PIN, Ghost Notes shows only a lock screen until it is entered. The PIN is never stored: only a slow, salted fingerprint of it (PBKDF2, 210 000 rounds) in the ${vm.keyBackend}. After five wrong PINs the app waits 30 seconds, then longer each time.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!s.appLockEnabled) {
                if (mode != 1) PrimaryButton("Set a PIN", { mode = 1 }, Modifier.fillMaxWidth())
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton("Lock now", vm::lockNow)
                    GhostTextButton("Change PIN", { reset(); mode = 2 })
                    GhostTextButton("Turn off", { reset(); mode = 3 }, color = GhostTheme.colors.warning)
                }
            }
            when (mode) {
                1 -> {
                    PinField(a, { a = it }, "New PIN (4–12 digits)", "pin_new")
                    PinField(b, { b = it }, "Repeat the PIN", "pin_repeat")
                    PrimaryButton("Turn on app lock", { vm.enable(a, b); reset() }, Modifier.fillMaxWidth(), enabled = a.isNotEmpty() && b.isNotEmpty(), loading = busy)
                }
                2 -> {
                    PinField(c, { c = it }, "Current PIN", "pin_current")
                    PinField(a, { a = it }, "New PIN", "pin_new")
                    PinField(b, { b = it }, "Repeat the new PIN", "pin_repeat")
                    PrimaryButton("Change PIN", { vm.change(c, a, b); reset() }, Modifier.fillMaxWidth(), enabled = c.isNotEmpty() && a.isNotEmpty(), loading = busy)
                }
                3 -> {
                    PinField(c, { c = it }, "PIN", "pin_current")
                    PrimaryButton("Turn off app lock", { vm.disable(c); reset() }, Modifier.fillMaxWidth(), enabled = c.isNotEmpty(), loading = busy)
                }
            }
            if (s.appLockEnabled) {
                GhostDivider()
                Text("Lock again after leaving the app", style = MaterialTheme.typography.bodyLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecuritySettings.RELOCK_OPTIONS.forEach { ms ->
                        FilterChip(selected = s.relockAfterMs == ms, onClick = { vm.setRelock(ms) }, label = { Text(durationLabel(ms, "At once")) })
                    }
                }
                GhostDivider()
                when (vm.biometricStatus) {
                    BiometricStatus.AVAILABLE -> ToggleRow(
                        "Unlock with ${vm.biometricLabel.lowercase()}",
                        "Uses a key held by this device's secure hardware that only your enrolled biometrics release. If they change, the PIN is needed again.",
                        s.appBiometrics != null,
                    ) { vm.setBiometrics(it) }
                    BiometricStatus.NOT_ENROLLED -> Text("Biometric unlock: set up a screen lock and a fingerprint or face in the system settings first.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> Text("Biometric unlock is not available on this device.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        SectionLabel("Privacy screen")
        GhostCard {
            ToggleRow(
                "Hide content in recent apps",
                "Shows a blank screen in the app switcher and blocks screenshots and screen recording of Ghost Notes",
                s.privacyScreen,
            ) { vm.setPrivacyScreen(it) }
        }

        SectionLabel("Protected content")
        GhostCard {
            CardTitle(GhostIcons.Key, "Passwords and keys") {}
            InfoRow("Password-protected ghosts", counts.ghosts.toString())
            InfoRow("Locked collections", counts.collections.toString())
            InfoRow("Biometric keys in use", (s.ghostBiometrics.size + s.collectionBiometrics.size + if (s.appBiometrics != null) 1 else 0).toString())
            InfoRow("Key storage", vm.keyBackend)
            Text(
                "Protect a ghost with its own password (encrypted with AES-256) from its page → Time & visibility, and lock a collection from Collections. They lock again when you leave the app for:",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0L, 30_000L, 120_000L, 600_000L).forEach { ms ->
                    FilterChip(selected = s.vaultGraceMs == ms, onClick = { vm.setVaultGrace(ms) }, label = { Text(durationLabel(ms, "At once")) })
                }
            }
            Text(
                "Keys: each protected ghost has a random 512-bit content key, wrapped by its password; unlocked keys live only in memory. Biometric unlock seals that key with a hardware key that the system destroys when biometrics change. Security settings live in the Keystore/Keychain, never in the database or in backups.",
                style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.textTertiary,
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
fun PinField(value: String, onChange: (String) -> Unit, label: String, tag: String) {
    OutlinedTextField(
        value, { v -> onChange(v.filter { it.isDigit() }.take(LockPolicy.MAX_PIN)) }, label = { Text(label) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = Modifier.fillMaxWidth().testTag(tag),
    )
}

fun durationLabel(ms: Long, zero: String): String = when {
    ms == 0L -> zero
    ms < 60_000 -> "${ms / 1000} s"
    else -> "${ms / 60_000} min"
}
