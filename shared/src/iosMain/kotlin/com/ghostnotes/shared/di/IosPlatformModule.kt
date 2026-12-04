package com.ghostnotes.shared.di

import com.ghostnotes.shared.core.AppLifecycleTracker
import com.ghostnotes.shared.core.CrashRecorder
import com.ghostnotes.shared.data.db.SqlDriverFactory
import com.ghostnotes.shared.domain.spatial.SpatialCapabilityChecker
import com.ghostnotes.shared.platform.AppDirectories
import com.ghostnotes.shared.platform.ArKitCapabilityChecker
import com.ghostnotes.shared.platform.IosAppDirectories
import com.ghostnotes.shared.platform.IosLocationProvider
import com.ghostnotes.shared.platform.IosPermissionController
import com.ghostnotes.shared.platform.IosSecureStore
import com.ghostnotes.shared.platform.IosSqlDriverFactory
import com.ghostnotes.shared.platform.LocationProvider
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.shared.platform.SecureStore
import com.ghostnotes.shared.platform.iosAppInfo
import org.koin.core.Koin
import org.koin.dsl.bind
import org.koin.dsl.binds
import com.ghostnotes.shared.platform.AudioPlayerFactory
import com.ghostnotes.shared.platform.AudioRecorder
import com.ghostnotes.shared.platform.FileExporter
import com.ghostnotes.shared.platform.IosAudioPlayer
import com.ghostnotes.shared.platform.IosAudioRecorder
import com.ghostnotes.shared.platform.IosMediaServices
import com.ghostnotes.shared.platform.MediaPicker
import org.koin.dsl.module
import com.ghostnotes.shared.domain.spatial.ar.ArEngine
import com.ghostnotes.shared.platform.ar.ArKitEngine
import com.ghostnotes.shared.platform.HeadingProvider
import com.ghostnotes.shared.platform.IosHeadingProvider
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification

val iosPlatformModule = module {
    single { IosAppDirectories() } bind AppDirectories::class
    single<SqlDriverFactory> { IosSqlDriverFactory(get()) }
    single<com.ghostnotes.shared.data.backup.DatabaseFileOpener> { com.ghostnotes.shared.platform.IosDatabaseFileOpener() }
    single { iosAppInfo() }
    single<LocationProvider> { IosLocationProvider() }
    single { IosPermissionController() } bind PermissionController::class
    single<SecureStore> { IosSecureStore() }
    single<SpatialCapabilityChecker> { ArKitCapabilityChecker() }
    single { IosMediaServices() } binds arrayOf(MediaPicker::class, FileExporter::class, com.ghostnotes.shared.platform.FilePicker::class)
    single<AudioRecorder> { IosAudioRecorder() }
    single { AudioPlayerFactory { IosAudioPlayer() } }
    single { ArKitEngine(get()) } bind ArEngine::class
    single<HeadingProvider> { IosHeadingProvider() }
    // Phase 9: Face ID / Touch ID with Keychain access control, and online/offline state.
    single<com.ghostnotes.shared.platform.BiometricAuthenticator> { com.ghostnotes.shared.platform.IosBiometrics() }
    single<com.ghostnotes.shared.platform.ConnectivityMonitor> { com.ghostnotes.shared.platform.IosConnectivity() }
    single<com.ghostnotes.shared.platform.LocalNotifier> { com.ghostnotes.shared.platform.IosLocalNotifier(get(), get()) }
    single<com.ghostnotes.shared.platform.HttpClient> { com.ghostnotes.shared.platform.IosHttpClient() }
    single<com.ghostnotes.shared.platform.ExternalNavigator> { com.ghostnotes.shared.platform.IosExternalNavigator() }
    // Phase 10: device tier and Low Power Mode.
    single<com.ghostnotes.shared.core.DeviceProfile> { com.ghostnotes.shared.platform.IosDeviceProfile() }
    single<com.ghostnotes.shared.core.PowerMonitor> { com.ghostnotes.shared.platform.IosPowerMonitor() }
}

/** Connects UIApplication lifecycle notifications and the crash hook to shared services. */
@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
fun installIosLifecycleAndCrashHandling(koin: Koin) {
    val tracker = koin.get<AppLifecycleTracker>()
    val permissions = koin.get<IosPermissionController>()
    val center = NSNotificationCenter.defaultCenter
    center.addObserverForName(UIApplicationDidBecomeActiveNotification, null, NSOperationQueue.mainQueue) { _ ->
        tracker.onForeground()
        permissions.notifyPossibleChange()
    }
    center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { _ ->
        tracker.onBackground()
    }
    com.ghostnotes.shared.platform.installIosMemoryWarnings(koin.get())
    val recorder = koin.get<CrashRecorder>()
    // The runtime terminates the process after the hook returns. Chain any hook installed earlier.
    var previous: ReportUnhandledExceptionHook? = null
    previous = setUnhandledExceptionHook { throwable ->
        recorder.record("main", throwable)
        previous?.invoke(throwable)
    }
}
