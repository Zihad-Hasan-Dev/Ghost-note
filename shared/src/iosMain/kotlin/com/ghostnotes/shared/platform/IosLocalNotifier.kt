package com.ghostnotes.shared.platform

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.domain.special.LocalAlert
import kotlinx.coroutines.CompletableDeferred
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSCalendarUnitMinute
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitSecond
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.UserNotifications.UNCalendarNotificationTrigger
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationPresentationOptionBanner
import platform.UserNotifications.UNNotificationPresentationOptionList
import platform.UserNotifications.UNNotificationPresentationOptionSound
import platform.UserNotifications.UNNotificationPresentationOptions
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationResponse
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNUserNotificationCenter
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject

/**
 * Local notifications on iOS. The system shows them with the app closed; iOS keeps at most 64 pending
 * requests per app, so the planner hands over at most 60 (the nearest ones) and refreshes the list each
 * time the app opens. Tapping one opens the ghost through [OpenRequestBus].
 */
class IosLocalNotifier(private val permissions: PermissionController, opens: OpenRequestBus) : LocalNotifier {
    private val log = Logger.withTag("Notifier")
    private val center = UNUserNotificationCenter.currentNotificationCenter()
    private var count = 0
    private val delegate = Delegate(opens)

    init { center.delegate = delegate }

    override suspend fun replaceAll(alerts: List<LocalAlert>) {
        val pending = CompletableDeferred<List<String>>()
        center.getPendingNotificationRequestsWithCompletionHandler { list ->
            pending.complete(list.orEmpty().mapNotNull { (it as? UNNotificationRequest)?.identifier?.takeIf { id -> id.startsWith(PREFIX) } })
        }
        val old = pending.await()
        if (old.isNotEmpty()) center.removePendingNotificationRequestsWithIdentifiers(old)
        val calendar = NSCalendar.currentCalendar
        alerts.forEach { a ->
            val content = UNMutableNotificationContent().apply {
                setTitle(a.title)
                setBody(a.body)
                setSound(UNNotificationSound.defaultSound)
                a.objectId?.let { setUserInfo(mapOf<Any?, Any?>(KEY_OBJECT to it)) }
            }
            val date = NSDate.dateWithTimeIntervalSince1970(a.fireAtMs / 1000.0)
            val parts = calendar.components(
                NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay or NSCalendarUnitHour or NSCalendarUnitMinute or NSCalendarUnitSecond, date,
            )
            val trigger = UNCalendarNotificationTrigger.triggerWithDateMatchingComponents(parts, repeats = false)
            center.addNotificationRequest(UNNotificationRequest.requestWithIdentifier(PREFIX + a.id, content, trigger)) { error ->
                if (error != null) log.w { "Could not schedule ${a.id}: ${error.localizedDescription}" }
            }
        }
        count = alerts.size
    }

    override fun status(): NotifierStatus = NotifierStatus(permissions.status(AppPermission.NOTIFICATIONS), exactTiming = null, scheduled = count)

    override fun openExactTimingSettings() = Unit

    private class Delegate(private val opens: OpenRequestBus) : NSObject(), UNUserNotificationCenterDelegateProtocol {
        override fun userNotificationCenter(center: UNUserNotificationCenter, didReceiveNotificationResponse: UNNotificationResponse, withCompletionHandler: () -> Unit) {
            (didReceiveNotificationResponse.notification.request.content.userInfo[KEY_OBJECT] as? String)?.let(opens::request)
            withCompletionHandler()
        }

        override fun userNotificationCenter(center: UNUserNotificationCenter, willPresentNotification: UNNotification, withCompletionHandler: (UNNotificationPresentationOptions) -> Unit) {
            withCompletionHandler(UNNotificationPresentationOptionBanner or UNNotificationPresentationOptionList or UNNotificationPresentationOptionSound)
        }
    }

    private companion object {
        const val PREFIX = "ghostnotes."
        const val KEY_OBJECT = "objectId"
    }
}
