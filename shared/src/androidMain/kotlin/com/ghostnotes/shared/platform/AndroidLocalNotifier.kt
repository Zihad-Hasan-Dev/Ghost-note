package com.ghostnotes.shared.platform

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.data.GhostJson
import com.ghostnotes.shared.domain.special.LocalAlert
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/**
 * Local notifications through AlarmManager. Android's limits, which the Reminders screen explains:
 *  - Android 13+ needs the notification permission.
 *  - Android 12+ fires at the exact minute only if the user allows "Alarms & reminders"; otherwise the
 *    alarm is inexact and Doze may delay it (usually minutes, at most until the next maintenance window).
 *  - Alarms are cleared by a reboot and by "Force stop". [GhostBootReceiver] schedules them again after a
 *    reboot or an app update from the list kept here; after a force stop they return when the app is opened.
 */
class AndroidLocalNotifier(private val context: Context) : LocalNotifier {
    private val log = Logger.withTag("Notifier")
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val alarms get() = context.getSystemService(AlarmManager::class.java)

    @Serializable
    private data class Stored(val id: String, val at: Long, val title: String, val body: String, val objectId: String? = null)

    override suspend fun replaceAll(alerts: List<LocalAlert>) {
        stored().forEach { cancel(it.id) }
        val list = alerts.map { Stored(it.id, it.fireAtMs, it.title, it.body, it.objectId) }
        list.forEach(::schedule)
        save(list)
    }

    /** After a reboot or an update: the system forgot the alarms, the list here did not. */
    fun rescheduleFromStore() {
        val now = System.currentTimeMillis()
        val keep = stored().filter { it.at > now }
        keep.forEach(::schedule)
        save(keep)
        log.i { "Rescheduled ${keep.size} notification(s)" }
    }

    internal fun forget(id: String) = save(stored().filterNot { it.id == id })

    override fun status(): NotifierStatus {
        val enabled = NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
        return NotifierStatus(
            permission = if (enabled) PermissionStatus.GRANTED else PermissionStatus.DENIED,
            exactTiming = canExact(),
            scheduled = stored().count { it.at > System.currentTimeMillis() },
        )
    }

    override fun openExactTimingSettings() {
        val intent = if (Build.VERSION.SDK_INT >= 31) Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
        else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { log.w(it) { "No settings screen for exact alarms" } }
    }

    private fun canExact(): Boolean = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()

    private fun intent(id: String) = Intent(context, GhostAlarmReceiver::class.java)
        .setAction(ACTION_FIRE)
        // The data URI makes each alert's PendingIntent distinct, so it can be replaced and cancelled on its own.
        .setData(Uri.parse("ghostnotes://alert/${Uri.encode(id)}"))

    private fun schedule(s: Stored) {
        val i = intent(s.id).putExtra(EXTRA_ID, s.id).putExtra(EXTRA_TITLE, s.title).putExtra(EXTRA_BODY, s.body).putExtra(EXTRA_OBJECT, s.objectId)
        val pi = PendingIntent.getBroadcast(context, 0, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (canExact()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, s.at, pi)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, s.at, pi)
    }

    private fun cancel(id: String) {
        PendingIntent.getBroadcast(context, 0, intent(id), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let {
            alarms.cancel(it)
            it.cancel()
        }
    }

    private fun stored(): List<Stored> = prefs.getString(KEY, null)?.let {
        runCatching { GhostJson.decodeFromString(ListSerializer(Stored.serializer()), it) }.getOrNull()
    } ?: emptyList()

    private fun save(list: List<Stored>) {
        prefs.edit().putString(KEY, GhostJson.encodeToString(ListSerializer(Stored.serializer()), list)).apply()
    }

    companion object {
        const val ACTION_FIRE = "com.ghostnotes.action.ALERT"
        const val EXTRA_ID = "ghostnotes.alert.id"
        const val EXTRA_TITLE = "ghostnotes.alert.title"
        const val EXTRA_BODY = "ghostnotes.alert.body"
        const val EXTRA_OBJECT = "ghostnotes.alert.object"
        /** Put on the launch intent when a notification is tapped: the ghost to open. */
        const val EXTRA_OPEN_OBJECT = "ghostnotes.open_object"
        const val CHANNEL_ID = "ghostnotes_memories"
        private const val PREFS = "ghostnotes_alarms"
        private const val KEY = "scheduled"

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Time capsules and memories", NotificationManager.IMPORTANCE_DEFAULT).apply {
                        description = "Time capsules that can be opened, special dates, planned visits and reminders you set."
                    },
                )
            }
        }
    }
}

/** Shows one scheduled notification. Runs without the UI; it needs only the text stored in the alarm. */
class GhostAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AndroidLocalNotifier.ACTION_FIRE) return
        val id = intent.getStringExtra(AndroidLocalNotifier.EXTRA_ID) ?: return
        val notifier = AndroidLocalNotifier(context)
        notifier.forget(id)
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        AndroidLocalNotifier.ensureChannel(context)
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            intent.getStringExtra(AndroidLocalNotifier.EXTRA_OBJECT)?.let { putExtra(AndroidLocalNotifier.EXTRA_OPEN_OBJECT, it) }
        }
        val content = open?.let { PendingIntent.getActivity(context, id.hashCode(), it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE) }
        val n = NotificationCompat.Builder(context, AndroidLocalNotifier.CHANNEL_ID)
            .setSmallIcon(context.applicationInfo.icon)
            .setContentTitle(intent.getStringExtra(AndroidLocalNotifier.EXTRA_TITLE) ?: "Ghost Notes")
            .setContentText(intent.getStringExtra(AndroidLocalNotifier.EXTRA_BODY) ?: "")
            .setStyle(NotificationCompat.BigTextStyle().bigText(intent.getStringExtra(AndroidLocalNotifier.EXTRA_BODY) ?: ""))
            .setAutoCancel(true)
            .setContentIntent(content)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try {
            manager.notify(id.hashCode(), n)
        } catch (e: SecurityException) {
            Logger.withTag("Notifier").w(e) { "Notification permission was withdrawn" }
        }
    }
}

/** Reschedules after a reboot or an app update, which clear every alarm. */
class GhostBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED ->
                AndroidLocalNotifier(context).rescheduleFromStore()
        }
    }
}
