package com.ghostnotes.shared.platform

import com.ghostnotes.shared.domain.special.LocalAlert

/** How reliably scheduled notifications can be shown on this device. */
data class NotifierStatus(
    /** Whether the system lets the app show notifications at all. */
    val permission: PermissionStatus,
    /** Android 12+: whether alarms may fire at the exact minute. Null where the platform has no such switch (iOS). */
    val exactTiming: Boolean?,
    /** How many notifications are scheduled with the system right now. */
    val scheduled: Int,
)

/**
 * Local notifications scheduled with the operating system (Android AlarmManager, iOS UNUserNotificationCenter).
 * Nothing leaves the device. The app does not run in the background to show them: the system does.
 */
interface LocalNotifier {
    /** Replaces every notification this app scheduled with [alerts]. */
    suspend fun replaceAll(alerts: List<LocalAlert>)
    fun status(): NotifierStatus
    /** Opens the system screen where exact timing can be allowed (Android 12+). No-op elsewhere. */
    fun openExactTimingSettings()
}
