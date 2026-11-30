package com.ghostnotes.ui.feature.special

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.ghostnotes.shared.domain.special.TimeMath
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.feature.map.Chip
import com.ghostnotes.ui.feature.map.ChipRow
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlin.time.Clock
import kotlin.time.Instant

/** Ready-made choices for "when", relative to now. Pure, so the same presets are used everywhere. */
object TimePresets {
    private const val H = 3_600_000L
    private const val D = 24 * H

    fun future(nowMs: Long, tz: TimeZone): List<Pair<String, Long>> {
        val today = TimeMath.localDate(nowMs, tz)
        return listOf(
            "In 1 hour" to nowMs + H,
            "Tonight 20:00" to TimeMath.at(today, 20 * 60, tz).let { if (it > nowMs) it else TimeMath.at(today.plus(1, DateTimeUnit.DAY), 20 * 60, tz) },
            "Tomorrow 09:00" to TimeMath.at(today.plus(1, DateTimeUnit.DAY), 9 * 60, tz),
            "In a week" to nowMs + 7 * D,
            "In a month" to TimeMath.at(today.plus(1, DateTimeUnit.MONTH), TimeMath.minuteOfDay(TimeMath.localDateTime(nowMs, tz)), tz),
            "In a year" to TimeMath.at(today.plus(1, DateTimeUnit.YEAR), TimeMath.minuteOfDay(TimeMath.localDateTime(nowMs, tz)), tz),
            "In 5 years" to TimeMath.at(today.plus(5, DateTimeUnit.YEAR), TimeMath.minuteOfDay(TimeMath.localDateTime(nowMs, tz)), tz),
        )
    }

    fun durations(nowMs: Long): List<Pair<String, Long>> = listOf(
        "1 hour" to nowMs + H, "Today (6 h)" to nowMs + 6 * H, "24 hours" to nowMs + D, "3 days" to nowMs + 3 * D, "1 week" to nowMs + 7 * D, "30 days" to nowMs + 30 * D,
    )

    /** UTC midnight of [date], the value Material's date picker works in. */
    fun pickerMillis(date: LocalDate): Long = date.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
    fun fromPickerMillis(ms: Long): LocalDate = TimeMath.localDate(ms, TimeZone.UTC)
}

/**
 * Chooses an instant: quick presets, or the date and time pickers. Shows the chosen value. [label] is the
 * question ("Opens on"). The value is in the device time zone.
 */
@Composable
fun InstantChooser(
    label: String,
    valueMs: Long?,
    onChange: (Long?) -> Unit,
    presets: List<Pair<String, Long>>,
    allowClear: Boolean = false,
    clearLabel: String = "None",
) {
    val tz = remember { TimeZone.currentSystemDefault() }
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(valueMs?.let { SpecialText.at(it, tz) } ?: clearLabel, style = MaterialTheme.typography.titleMedium)
        ChipRow {
            presets.forEach { (name, at) -> Chip(name, false) { onChange(at) } }
            if (allowClear) Chip(clearLabel, valueMs == null) { onChange(null) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            GhostTextButton("Pick date", { pickDate = true })
            GhostTextButton("Pick time", { pickTime = true })
        }
    }
    val base = valueMs ?: (Clock.System.now().toEpochMilliseconds() + 3_600_000L)
    if (pickDate) {
        DatePick(TimeMath.localDate(base, tz), onDismiss = { pickDate = false }) { d ->
            pickDate = false
            onChange(TimeMath.at(d, TimeMath.minuteOfDay(TimeMath.localDateTime(base, tz)), tz))
        }
    }
    if (pickTime) {
        TimePick(TimeMath.minuteOfDay(TimeMath.localDateTime(base, tz)), onDismiss = { pickTime = false }) { m ->
            pickTime = false
            onChange(TimeMath.at(TimeMath.localDate(base, tz), m, tz))
        }
    }
}

/** Chooses a calendar date (ISO string), with "Today" and "Tomorrow" shortcuts. */
@Composable
fun DateChooser(label: String, iso: String?, onChange: (String) -> Unit) {
    val tz = remember { TimeZone.currentSystemDefault() }
    var pick by remember { mutableStateOf(false) }
    val today = TimeMath.localDate(Clock.System.now().toEpochMilliseconds(), tz)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(iso?.let { SpecialText.date(it) } ?: "Not chosen", style = MaterialTheme.typography.titleMedium)
        ChipRow {
            Chip("Today", iso == today.toString()) { onChange(today.toString()) }
            Chip("Tomorrow", iso == today.plus(1, DateTimeUnit.DAY).toString()) { onChange(today.plus(1, DateTimeUnit.DAY).toString()) }
            Chip("In a week", iso == today.plus(7, DateTimeUnit.DAY).toString()) { onChange(today.plus(7, DateTimeUnit.DAY).toString()) }
            Chip("Pick date", false) { pick = true }
        }
    }
    if (pick) DatePick(TimeMath.parseDate(iso) ?: today, onDismiss = { pick = false }) { pick = false; onChange(it.toString()) }
}

/** Chooses a minute of the day. */
@Composable
fun TimeOfDayChooser(label: String, minute: Int?, onChange: (Int?) -> Unit, presets: List<Int> = listOf(6 * 60, 9 * 60, 12 * 60, 18 * 60, 20 * 60, 22 * 60), allowClear: Boolean = false, clearLabel: String = "No time") {
    var pick by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ChipRow {
            if (allowClear) Chip(clearLabel, minute == null) { onChange(null) }
            presets.forEach { m -> Chip(SpecialText.minute(m), minute == m) { onChange(m) } }
            if (minute != null && minute !in presets) Chip(SpecialText.minute(minute), true) { pick = true }
            Chip("Pick time", false) { pick = true }
        }
    }
    if (pick) TimePick(minute ?: 9 * 60, onDismiss = { pick = false }) { pick = false; onChange(it) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DatePick(initial: LocalDate, onDismiss: () -> Unit, onPicked: (LocalDate) -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = TimePresets.pickerMillis(initial))
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = { GhostTextButton("OK", { state.selectedDateMillis?.let { onPicked(TimePresets.fromPickerMillis(it)) } ?: onDismiss() }) },
        dismissButton = { GhostTextButton("Cancel", onDismiss) },
    ) { DatePicker(state) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimePick(initialMinute: Int, onDismiss: () -> Unit, onPicked: (Int) -> Unit) {
    val state = rememberTimePickerState(initialHour = initialMinute / 60, initialMinute = initialMinute % 60, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { GhostTextButton("OK", { onPicked(state.hour * 60 + state.minute) }) },
        dismissButton = { GhostTextButton("Cancel", onDismiss) },
        text = { TimePicker(state) },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

internal fun instantOf(ms: Long): Instant = Instant.fromEpochMilliseconds(ms)
