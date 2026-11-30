package com.ghostnotes.shared.platform

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionRecordPermissionDenied
import platform.AVFAudio.AVAudioSessionRecordPermissionGranted
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVAuthorizationStatusDenied
import platform.AVFoundation.AVAuthorizationStatusRestricted
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.requestAccessForMediaType
import platform.CoreLocation.CLAccuracyAuthorization
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLAuthorizationStatusDenied
import platform.CoreLocation.kCLAuthorizationStatusNotDetermined
import platform.CoreLocation.kCLAuthorizationStatusRestricted
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.darwin.NSObject

/**
 * iOS permissions. iOS shows each system prompt only once. After that the status is DENIED and
 * the user has to change it in the Settings app, so it maps to DENIED_PERMANENTLY.
 */
class IosPermissionController : PermissionController {
    private val log = Logger.withTag("Permissions")
    private val locationManager = CLLocationManager()
    private var authDelegate: AuthorizationDelegate? = null

    private val _changes = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val changes: Flow<Unit> = _changes

    /** Called by the app when it becomes active, because the user may have changed Settings. */
    fun notifyPossibleChange() {
        refreshNotificationStatus()
        _changes.tryEmit(Unit)
    }

    // UNUserNotificationCenter answers asynchronously; the last answer is cached for status().
    private var notificationStatus = PermissionStatus.NOT_DETERMINED

    init { refreshNotificationStatus() }

    private fun refreshNotificationStatus(after: (() -> Unit)? = null) {
        platform.UserNotifications.UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { settings ->
            notificationStatus = when (settings?.authorizationStatus) {
                platform.UserNotifications.UNAuthorizationStatusAuthorized,
                platform.UserNotifications.UNAuthorizationStatusProvisional,
                platform.UserNotifications.UNAuthorizationStatusEphemeral -> PermissionStatus.GRANTED
                platform.UserNotifications.UNAuthorizationStatusDenied -> PermissionStatus.DENIED_PERMANENTLY
                else -> PermissionStatus.NOT_DETERMINED
            }
            after?.invoke()
        }
    }

    override fun status(permission: AppPermission): PermissionStatus = when (permission) {
        AppPermission.CAMERA -> when (AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)) {
            AVAuthorizationStatusAuthorized -> PermissionStatus.GRANTED
            AVAuthorizationStatusDenied -> PermissionStatus.DENIED_PERMANENTLY
            AVAuthorizationStatusRestricted -> PermissionStatus.RESTRICTED
            else -> PermissionStatus.NOT_DETERMINED
        }
        AppPermission.MICROPHONE -> when (AVAudioSession.sharedInstance().recordPermission) {
            AVAudioSessionRecordPermissionGranted -> PermissionStatus.GRANTED
            AVAudioSessionRecordPermissionDenied -> PermissionStatus.DENIED_PERMANENTLY
            else -> PermissionStatus.NOT_DETERMINED
        }
        AppPermission.LOCATION -> when (locationManager.authorizationStatus) {
            kCLAuthorizationStatusAuthorizedWhenInUse, kCLAuthorizationStatusAuthorizedAlways ->
                if (locationManager.accuracyAuthorization == CLAccuracyAuthorization.CLAccuracyAuthorizationReducedAccuracy) {
                    PermissionStatus.GRANTED_APPROXIMATE
                } else {
                    PermissionStatus.GRANTED
                }
            kCLAuthorizationStatusDenied -> PermissionStatus.DENIED_PERMANENTLY
            kCLAuthorizationStatusRestricted -> PermissionStatus.RESTRICTED
            kCLAuthorizationStatusNotDetermined -> PermissionStatus.NOT_DETERMINED
            else -> PermissionStatus.NOT_DETERMINED
        }
        AppPermission.NOTIFICATIONS -> notificationStatus
    }

    override suspend fun request(permission: AppPermission): PermissionStatus = withContext(Dispatchers.Main) {
        if (status(permission) != PermissionStatus.NOT_DETERMINED) return@withContext status(permission)
        val done = CompletableDeferred<Unit>()
        when (permission) {
            AppPermission.CAMERA -> AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { _ -> done.complete(Unit) }
            AppPermission.MICROPHONE -> AVAudioSession.sharedInstance().requestRecordPermission { _ -> done.complete(Unit) }
            AppPermission.LOCATION -> {
                val delegate = AuthorizationDelegate { done.complete(Unit) }
                authDelegate = delegate
                locationManager.delegate = delegate
                locationManager.requestWhenInUseAuthorization()
            }
            AppPermission.NOTIFICATIONS -> platform.UserNotifications.UNUserNotificationCenter.currentNotificationCenter().requestAuthorizationWithOptions(
                platform.UserNotifications.UNAuthorizationOptionAlert or platform.UserNotifications.UNAuthorizationOptionSound or platform.UserNotifications.UNAuthorizationOptionBadge,
            ) { _, _ -> refreshNotificationStatus { done.complete(Unit) } }
        }
        done.await()
        if (permission == AppPermission.LOCATION) {
            locationManager.delegate = null
            authDelegate = null
        }
        _changes.tryEmit(Unit)
        status(permission).also { log.i { "$permission → $it" } }
    }

    override fun openAppSettings() {
        val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return
        UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any>(), null)
    }
}

private class AuthorizationDelegate(private val onDecided: () -> Unit) : NSObject(), CLLocationManagerDelegateProtocol {
    override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) {
        // iOS calls this once when the delegate is set. Wait for an actual decision.
        if (manager.authorizationStatus != kCLAuthorizationStatusNotDetermined) onDecided()
    }
}
