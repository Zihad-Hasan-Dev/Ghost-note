package com.ghostnotes.ui.feature.special

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.special.CapsuleState
import com.ghostnotes.shared.domain.special.Capsules
import com.ghostnotes.shared.domain.special.GhostMoment
import com.ghostnotes.shared.domain.special.MomentKind
import com.ghostnotes.shared.domain.special.TimeCapsule
import com.ghostnotes.shared.domain.special.TimeWindow
import com.ghostnotes.shared.domain.special.VisibilityConditions
import com.ghostnotes.shared.domain.special.VisibilityEngine
import com.ghostnotes.shared.domain.special.VisibilityMode
import com.ghostnotes.shared.domain.special.VisibilityPolicy
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.EmptyState
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.InfoRow
import com.ghostnotes.ui.designsystem.LoadingState
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.StatusPill
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.designsystem.Tone
import com.ghostnotes.ui.feature.map.Chip
import com.ghostnotes.ui.feature.map.ChipRow
import kotlinx.coroutines.delay
import kotlinx.datetime.TimeZone
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.time.Clock

/** A clock for countdowns: ticks every second while shown. */
@Composable
fun rememberNowMs(periodMs: Long = 1_000): Long {
    var now by remember { mutableLongStateOf(Clock.System.now().toEpochMilliseconds()) }
    LaunchedEffect(periodMs) {
        while (true) {
            delay(periodMs)
            now = Clock.System.now().toEpochMilliseconds()
        }
    }
    return now
}

/** Time, visibility, privacy and memories of one ghost. */
@Composable
fun SpecialScreen(
    objectId: String,
    onBack: () -> Unit,
    onAddMoment: (String) -> Unit,
    onEditMoment: (String) -> Unit,
    vm: SpecialViewModel = koinViewModel(key = "special-$objectId") { parametersOf(objectId) },
) {
    val obj by vm.obj.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    DetailScreen(title = "Time & visibility", onBack = onBack) {
        val o = obj
        if (o == null) {
            LoadingState("Loading…")
            return@DetailScreen
        }
        if (o.isTrashed) {
            EmptyState(GhostIcons.Trash, "In the trash", "Restore it to change its time and visibility.")
            return@DetailScreen
        }
        Text(com.ghostnotes.shared.domain.special.Concealments.displayTitle(o), style = MaterialTheme.typography.headlineSmall)
        (busy ?: message?.first)?.let { t ->
            Text(t, style = MaterialTheme.typography.bodyMedium, color = if (message?.second == true && busy == null) GhostTheme.colors.danger else GhostTheme.colors.info)
        }
        NowCard(o)
        SectionLabel("Time capsule")
        CapsuleCard(vm, o)
        SectionLabel("Visibility")
        VisibilityCard(vm, o)
        SectionLabel("Privacy")
        PrivacyCard(vm, o)
        SectionLabel("Memories")
        MomentsCard(vm, onAddMoment, onEditMoment)
    }
}

@Composable
private fun NowCard(o: GhostObject) {
    val now = rememberNowMs(5_000)
    val tz = remember { TimeZone.currentSystemDefault() }
    val verdict = VisibilityEngine.timeBlocks(o.special, now, tz)
    val next = remember(o.special, now / 60_000) { VisibilityEngine.nextChange(o.special, now, tz) }
    GhostCard {
        CardTitle(GhostIcons.Eye, "Right now") {
            StatusPill(if (verdict.isEmpty()) "In the world" else "Not in the world", if (verdict.isEmpty()) Tone.POSITIVE else Tone.INFO)
        }
        Text(SpecialText.summary(o.special.visibility, tz), style = MaterialTheme.typography.bodyMedium)
        verdict.forEach { Text("• " + SpecialText.block(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        o.special.visibility.conditions.maxDistanceM?.let {
            Text("It also has to be within $it m of you; the Map and AR check that with your location.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        next?.let { Text((if (verdict.isEmpty()) "Disappears " else "Appears ") + SpecialText.at(it, tz), style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.info) }
        Text("Rules are checked with this device's clock while the app is open. The Library always lists it.", style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.textTertiary)
    }
}

// ───────────────────────────── Time capsule ─────────────────────────────

@Composable
private fun CapsuleCard(vm: SpecialViewModel, o: GhostObject) {
    val draft by vm.capsuleDraft.collectAsStateWithLifecycle()
    val now = rememberNowMs()
    val stored = o.special.capsule
    var confirmSeal by remember { mutableStateOf(false) }
    GhostCard(highlighted = stored != null && stored.sealedAtMs != null) {
        val state = stored?.let { Capsules.state(it, now) }
        CardTitle(GhostIcons.Hourglass, "Time capsule") { state?.let { StatusPill(SpecialText.capsuleState(it), if (it == CapsuleState.EXPIRED) Tone.WARNING else Tone.INFO) } }
        when {
            stored == null && draft == null -> {
                Text("Seal this ghost until a date you choose. Until then nobody (you included) can open, edit, duplicate or export it; you can see it waiting on the Map and in AR, with a countdown.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SecondaryButton("Make it a time capsule", vm::startCapsule, Modifier.fillMaxWidth())
            }
            stored != null && stored.sealedAtMs != null -> SealedInfo(vm, stored, state!!, now)
            else -> draft?.let { CapsuleDraftEditor(vm, it, onSeal = { confirmSeal = true }) }
        }
    }
    if (confirmSeal) {
        val d = draft
        AlertDialog(
            onDismissRequest = { confirmSeal = false },
            title = { Text("Seal the time capsule?") },
            text = {
                Text(
                    "It cannot be opened, edited, duplicated or exported until ${d?.let { SpecialText.at(it.unlockAtMs) } ?: ""}." +
                        (d?.expiresAtMs?.let { " It expires ${SpecialText.at(it)}: after that its content cannot be opened any more." } ?: "") +
                        " The date uses this device's clock.",
                )
            },
            confirmButton = { GhostTextButton("Seal it", { confirmSeal = false; vm.seal() }) },
            dismissButton = { GhostTextButton("Not yet", { confirmSeal = false }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

@Composable
private fun SealedInfo(vm: SpecialViewModel, c: TimeCapsule, state: CapsuleState, now: Long) {
    Text(SpecialText.capsuleLine(c, now), style = MaterialTheme.typography.titleMedium)
    InfoRow("Opens", SpecialText.at(c.unlockAtMs))
    c.sealedAtMs?.let { InfoRow("Sealed", SpecialText.at(it)) }
    InfoRow("Expires", c.expiresAtMs?.let { SpecialText.at(it) } ?: "Never")
    c.openedAtMs?.let { InfoRow("Opened", SpecialText.at(it)) }
    InfoRow("Notification", if (c.notify) "When it can be opened" else "None")
    if (c.message.isNotBlank()) Text("“${c.message}”", style = MaterialTheme.typography.bodyMedium)
    when (state) {
        CapsuleState.SEALED -> Text("Sealed: it cannot be opened or changed before then.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        CapsuleState.READY -> PrimaryButton("Open the capsule", vm::open, Modifier.fillMaxWidth())
        CapsuleState.OPENED -> SecondaryButton("Turn it back into a normal ghost", vm::removeCapsule, Modifier.fillMaxWidth())
        CapsuleState.EXPIRED -> Text("Its time ran out: the content stays sealed for good. You can move it to the trash.", style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.warning)
        CapsuleState.DRAFT -> Unit
    }
}

@Composable
private fun CapsuleDraftEditor(vm: SpecialViewModel, d: TimeCapsule, onSeal: () -> Unit) {
    val now = rememberNowMs(30_000)
    val tz = remember { TimeZone.currentSystemDefault() }
    Text("Draft: you can still change this ghost and these settings until you seal it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    InstantChooser("Opens on", d.unlockAtMs, { v -> v?.let { at -> vm.editCapsule { it.copy(unlockAtMs = at) } } }, TimePresets.future(now, tz))
    InstantChooser(
        "Expires (optional)", d.expiresAtMs, { v -> vm.editCapsule { it.copy(expiresAtMs = v) } },
        listOf("A day after it opens" to d.unlockAtMs + 86_400_000L, "A week after" to d.unlockAtMs + 7 * 86_400_000L, "A month after" to d.unlockAtMs + 30 * 86_400_000L),
        allowClear = true, clearLabel = "Never expires",
    )
    OutlinedTextField(d.message, { v -> vm.editCapsule { it.copy(message = v.take(TimeCapsule.MESSAGE_MAX)) } }, label = { Text("Message on the capsule (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    ToggleRow("Notify me when it opens", "A local notification (and one a day before it expires).", d.notify) { on -> vm.editCapsule { it.copy(notify = on) } }
    vm.capsuleProblem()?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.warning) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton("Save draft", vm::saveCapsuleDraft)
        PrimaryButton("Seal capsule", onSeal, enabled = vm.capsuleProblem() == null)
    }
    GhostTextButton("Cancel time capsule", vm::removeCapsule, color = GhostTheme.colors.warning)
}

// ───────────────────────────── Visibility ─────────────────────────────

@Composable
private fun VisibilityCard(vm: SpecialViewModel, o: GhostObject) {
    val p by vm.policy.collectAsStateWithLifecycle()
    val policy = p ?: return
    val now = rememberNowMs(30_000)
    val tz = remember { TimeZone.currentSystemDefault() }
    GhostCard {
        CardTitle(GhostIcons.Eye, "When it is shown") {}
        ChipRow {
            VisibilityMode.entries.forEach { m -> Chip(SpecialText.mode(m), policy.mode == m) { vm.editPolicy { it.copy(mode = m) } } }
        }
        Text(SpecialText.modeHelp(policy.mode), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        when (policy.mode) {
            VisibilityMode.TEMPORARY -> InstantChooser("Visible until", policy.untilMs, { v -> vm.editPolicy { it.copy(untilMs = v) } }, TimePresets.durations(now))
            VisibilityMode.SCHEDULED -> {
                InstantChooser("Appears", policy.fromMs, { v -> vm.editPolicy { it.copy(fromMs = v) } }, TimePresets.future(now, tz))
                InstantChooser("Disappears (optional)", policy.untilMs, { v -> vm.editPolicy { it.copy(untilMs = v) } }, policy.fromMs?.let { f -> listOf("1 hour later" to f + 3_600_000L, "A day later" to f + 86_400_000L, "A week later" to f + 7 * 86_400_000L) } ?: emptyList(), allowClear = true, clearLabel = "Stays")
            }
            VisibilityMode.MANUAL -> ToggleRow("Shown now", "Your switch. It is also on the ghost's page.", policy.manualOn) { on -> vm.editPolicy { it.copy(manualOn = on) } }
            else -> Unit
        }
        if (policy.mode != VisibilityMode.HIDDEN) ConditionsEditor(vm, policy)
        vm.policyProblem()?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.warning) }
        val changed = policy != o.special.visibility
        PrimaryButton(if (changed) "Save visibility" else "Saved", vm::saveVisibility, Modifier.fillMaxWidth(), enabled = changed && vm.policyProblem() == null)
    }
}

@Composable
private fun ConditionsEditor(vm: SpecialViewModel, policy: VisibilityPolicy) {
    val c = policy.conditions
    Text("Only when…", style = MaterialTheme.typography.titleSmall)
    Text("Every condition you set must hold. Leave them off for none.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

    // Dates
    var addingDate by remember { mutableStateOf(false) }
    var newStart by remember { mutableStateOf<String?>(null) }
    var newEnd by remember { mutableStateOf<String?>(null) }
    var yearly by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("On dates", style = MaterialTheme.typography.labelLarge)
        if (c.dates.isEmpty()) Text("Any date", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        c.dates.forEach { d ->
            Row { Text(SpecialText.dateCondition(d), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f)); GhostTextButton("Remove", { vm.removeDate(d) }) }
        }
        if (!addingDate) GhostTextButton("Add a date", { addingDate = true })
        else {
            DateChooser("From", newStart) { newStart = it }
            DateChooser("To (optional, for a range)", newEnd) { newEnd = it }
            ToggleRow("Every year", "Repeat on the same day(s) each year", yearly) { yearly = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton("Add this date", { newStart?.let { vm.addDate(it, newEnd, yearly) }; addingDate = false; newStart = null; newEnd = null; yearly = false }, enabled = newStart != null)
                GhostTextButton("Cancel", { addingDate = false })
            }
        }
    }

    // Time of day
    ToggleRow("At certain hours", c.timeWindow?.let { SpecialText.window(it) } ?: "Any time of day", c.timeWindow != null) { on ->
        vm.editConditions { it.copy(timeWindow = if (on) TimeWindow(18 * 60, 22 * 60) else null) }
    }
    c.timeWindow?.let { w ->
        ChipRow {
            listOf("Morning" to TimeWindow(6 * 60, 12 * 60), "Afternoon" to TimeWindow(12 * 60, 18 * 60), "Evening" to TimeWindow(18 * 60, 23 * 60), "Night" to TimeWindow(22 * 60, 6 * 60))
                .forEach { (n, tw) -> Chip(n, w == tw) { vm.editConditions { it.copy(timeWindow = tw) } } }
        }
        TimeOfDayChooser("From", w.startMinute, { m -> m?.let { v -> vm.editConditions { it.copy(timeWindow = w.copy(startMinute = v)) } } })
        TimeOfDayChooser("Until", w.endMinute, { m -> m?.let { v -> vm.editConditions { it.copy(timeWindow = w.copy(endMinute = v)) } } })
    }

    // Days of the week
    Text("On days", style = MaterialTheme.typography.labelLarge)
    ChipRow {
        (1..7).forEach { d ->
            Chip(SpecialText.weekday(d), d in c.daysOfWeek) { vm.editConditions { it.copy(daysOfWeek = if (d in it.daysOfWeek) it.daysOfWeek - d else it.daysOfWeek + d) } }
        }
    }
    Text(SpecialText.days(c.daysOfWeek), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

    // Distance
    Text("When I'm near", style = MaterialTheme.typography.labelLarge)
    ChipRow {
        Chip("Any distance", c.maxDistanceM == null) { vm.editConditions { it.copy(maxDistanceM = null) } }
        VisibilityConditions.DISTANCE_OPTIONS.forEach { d -> Chip("$d m", c.maxDistanceM == d) { vm.editConditions { it.copy(maxDistanceM = d) } } }
    }
}

// ───────────────────────────── Privacy ─────────────────────────────

@Composable
private fun PrivacyCard(vm: SpecialViewModel, o: GhostObject) {
    val unlockedIds by vm.unlocked.collectAsStateWithLifecycle()
    GhostCard {
        CardTitle(GhostIcons.EyeOff, "Secret") { if (o.special.secret != null) StatusPill("Secret", Tone.INFO) }
        ToggleRow("Secret ghost", "Veiled in lists, on the Map and in AR; its text is not searched. Reveal it by pressing and holding on its page.", o.special.secret != null) { on ->
            vm.setSecret(on, o.special.secret?.hideTitle ?: false)
        }
        if (o.special.secret != null) {
            ToggleRow("Hide the title too", "Show “Secret ghost” instead of its title.", o.special.secret?.hideTitle == true) { vm.setSecret(true, it) }
        }
    }
    GhostCard {
        val protected = o.content is GhostContent.Protected
        val open = o.id in unlockedIds
        CardTitle(GhostIcons.Key, "Password") { StatusPill(if (!protected) "None" else if (open) "Unlocked" else "Locked", if (protected) Tone.POSITIVE else Tone.NEUTRAL) }
        if (!protected) ProtectForm(vm) else if (!open) UnlockForm(vm, (o.content as GhostContent.Protected).hint) else ProtectedActions(vm)
    }
}

@Composable
private fun PasswordField(value: String, onChange: (String) -> Unit, label: String, tag: String) {
    OutlinedTextField(
        value, { onChange(it.take(200)) }, label = { Text(label) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth().testTag(tag),
    )
}

@Composable
private fun ProtectForm(vm: SpecialViewModel) {
    var pw by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf("") }
    Text(
        "Encrypts its description, content and files on this device (AES-256, key from your password). Without the password nobody can open it, not even with access to the files. There is no way to recover a forgotten password.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    PasswordField(pw, { pw = it }, "New password", "pw_new")
    PasswordField(again, { again = it }, "Repeat the password", "pw_repeat")
    OutlinedTextField(hint, { hint = it.take(80) }, label = { Text("Hint (optional, shown when locked)") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("pw_hint"))
    PrimaryButton("Protect with password", { vm.protect(pw, again, hint); pw = ""; again = "" }, Modifier.fillMaxWidth(), enabled = pw.isNotEmpty() && again.isNotEmpty())
}

@Composable
fun UnlockForm(vm: SpecialViewModel, hint: String) {
    var pw by remember { mutableStateOf("") }
    if (hint.isNotBlank()) Text("Hint: $hint", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    PasswordField(pw, { pw = it }, "Password", "pw_unlock")
    PrimaryButton("Unlock", { vm.unlock(pw); pw = "" }, Modifier.fillMaxWidth(), enabled = pw.isNotEmpty())
}

@Composable
private fun ProtectedActions(vm: SpecialViewModel) {
    var mode by remember { mutableStateOf(0) } // 0 none, 1 change, 2 remove
    Text("Encrypted on this device. It locks again when you leave the app (Settings → Security sets how soon), or now:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    vm.biometrics?.takeIf { it.available }?.let { b ->
        val on by vm.biometricOn.collectAsStateWithLifecycle()
        androidx.compose.runtime.LaunchedEffect(Unit) { vm.refreshBiometric() }
        com.ghostnotes.ui.designsystem.ToggleRow(
            "Also unlock with ${b.label.lowercase()}",
            "Its key is sealed by this device's biometric hardware. If your fingerprints or face change, use the password.",
            on,
        ) { vm.setBiometric(it) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton("Lock now", vm::lockNow)
        GhostTextButton("Change password", { mode = 1 })
        GhostTextButton("Remove", { mode = 2 }, color = GhostTheme.colors.warning)
    }
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf("") }
    if (mode == 1) {
        PasswordField(current, { current = it }, "Current password", "pw_current")
        PasswordField(next, { next = it }, "New password", "pw_new")
        PasswordField(again, { again = it }, "Repeat the new password", "pw_repeat")
        OutlinedTextField(hint, { hint = it.take(80) }, label = { Text("Hint (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        PrimaryButton("Change password", { vm.changePassword(current, next, again, hint); current = ""; next = ""; again = ""; mode = 0 }, Modifier.fillMaxWidth(), enabled = current.isNotEmpty() && next.isNotEmpty())
    }
    if (mode == 2) {
        Text("Removing the password stores everything unencrypted again.", style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.warning)
        PasswordField(current, { current = it }, "Password", "pw_current")
        PrimaryButton("Remove password", { vm.unprotect(current); current = ""; mode = 0 }, Modifier.fillMaxWidth(), enabled = current.isNotEmpty())
    }
}

// ───────────────────────────── Memories ─────────────────────────────

@Composable
private fun MomentsCard(vm: SpecialViewModel, onAdd: (String) -> Unit, onEdit: (String) -> Unit) {
    val list by vm.momentList.collectAsStateWithLifecycle()
    GhostCard {
        CardTitle(GhostIcons.Sparkle, "Memories") { GhostTextButton("Add memory", { onAdd(vm.id.value) }) }
        if (list.isEmpty()) {
            Text("Attach a special date, a milestone, a planned visit, a reminder or a place to this ghost. They appear in Memories, and dated ones can notify you.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        list.forEach { m -> MomentRow(m, onEdit = { onEdit(m.id) }, onDone = { vm.setDone(m, it) }, onDelete = { vm.deleteMoment(m) }) }
    }
}

@Composable
fun MomentRow(m: GhostMoment, onEdit: () -> Unit, onDone: ((Boolean) -> Unit)?, onDelete: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row {
            Text(m.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            StatusPill(SpecialText.momentKind(m.kind), if (m.doneAt != null) Tone.NEUTRAL else Tone.INFO)
        }
        val whenText = if (m.kind == MomentKind.PLACE) "When you are at the place" else
            SpecialText.date(m.date) + (m.timeMinute?.let { " · " + SpecialText.minute(it) } ?: "") + (if (m.yearly) " · every year" else "") + (if (m.notify) " · notifies" else "")
        Text(whenText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (m.note.isNotBlank()) Text(m.note, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            GhostTextButton("Edit", onEdit)
            if (onDone != null && (m.kind == MomentKind.REMINDER || m.kind == MomentKind.PLANNED_VISIT)) {
                GhostTextButton(if (m.doneAt == null) "Mark done" else "Not done", { onDone(m.doneAt == null) })
            }
            if (onDelete != null) GhostTextButton("Delete", onDelete, color = GhostTheme.colors.warning)
        }
    }
}
