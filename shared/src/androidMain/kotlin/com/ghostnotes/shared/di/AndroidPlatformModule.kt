package com.ghostnotes.shared.di

import com.ghostnotes.shared.core.CrashRecorder
import com.ghostnotes.shared.data.db.SqlDriverFactory
import com.ghostnotes.shared.domain.spatial.SpatialCapabilityChecker
import com.ghostnotes.shared.platform.AndroidAppDirectories
import com.ghostnotes.shared.platform.AndroidLocationProvider
import com.ghostnotes.shared.platform.AndroidPermissionController
import com.ghostnotes.shared.platform.AndroidSecureStore
import com.ghostnotes.shared.platform.AndroidSqlDriverFactory
import com.ghostnotes.shared.platform.AppDirectories
import com.ghostnotes.shared.platform.ArCoreCapabilityChecker
import com.ghostnotes.shared.platform.LocationProvider
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.shared.platform.SecureStore
import com.ghostnotes.shared.platform.androidAppInfo
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.bind
import org.koin.dsl.binds
import com.ghostnotes.shared.platform.AndroidAudioPlayer
import com.ghostnotes.shared.platform.AndroidAudioRecorder
import com.ghostnotes.shared.platform.AndroidMediaServices
import com.ghostnotes.shared.platform.AudioPlayerFactory
import com.ghostnotes.shared.platform.AudioRecorder
import com.ghostnotes.shared.platform.FileExporter
import com.ghostnotes.shared.platform.MediaPicker
import org.koin.dsl.module
import com.ghostnotes.shared.domain.spatial.ar.ArEngine
import com.ghostnotes.shared.platform.ar.ArCoreEngine
import com.ghostnotes.shared.platform.AndroidHeadingProvider
import com.ghostnotes.shared.platform.HeadingProvider

val androidPlatformModule = module {
    single<AppDirectories> { AndroidAppDirectories(androidContext()) }
    single<SqlDriverFactory> { AndroidSqlDriverFactory(androidContext(), java.io.File(get<AppDirectories>().root.toString(), "backups")) }
    single<com.ghostnotes.shared.data.backup.DatabaseFileOpener> { com.ghostnotes.shared.platform.AndroidDatabaseFileOpener(androidContext()) }
    single { androidAppInfo(androidContext()) }
    single<LocationProvider> { AndroidLocationProvider(androidContext(), getOrNull()) }
    single { AndroidPermissionController(androidContext()) } bind PermissionController::class
    single<SecureStore> { AndroidSecureStore(androidContext()) }
    single<SpatialCapabilityChecker> { ArCoreCapabilityChecker(androidContext()) }
    single { AndroidMediaServices(androidContext()) } binds arrayOf(MediaPicker::class, FileExporter::class, com.ghostnotes.shared.platform.FilePicker::class)
    single<AudioRecorder> { AndroidAudioRecorder(androidContext()) }
    single { AudioPlayerFactory { AndroidAudioPlayer() } }
    single { ArCoreEngine(androidContext(), get(), get<com.ghostnotes.shared.core.DeviceProfile>().budget) } bind ArEngine::class
    single<HeadingProvider> { AndroidHeadingProvider(androidContext()) }
    // Phase 9: biometrics bound to Keystore keys, and online/offline state.
    single { com.ghostnotes.shared.platform.AndroidBiometrics(androidContext()) } bind com.ghostnotes.shared.platform.BiometricAuthenticator::class
    single<com.ghostnotes.shared.platform.ConnectivityMonitor> { com.ghostnotes.shared.platform.AndroidConnectivity(androidContext()) }
    single<com.ghostnotes.shared.platform.LocalNotifier> { com.ghostnotes.shared.platform.AndroidLocalNotifier(androidContext()) }
    single<com.ghostnotes.shared.platform.HttpClient> { com.ghostnotes.shared.platform.AndroidHttpClient() }
    single<com.ghostnotes.shared.platform.ExternalNavigator> { com.ghostnotes.shared.platform.AndroidExternalNavigator(androidContext()) }
    // Phase 10: device tier (cache sizes, 3D detail, AR camera) and battery saver.
    single<com.ghostnotes.shared.core.DeviceProfile> { com.ghostnotes.shared.platform.AndroidDeviceProfile(androidContext()) }
    single<com.ghostnotes.shared.core.PowerMonitor> { com.ghostnotes.shared.platform.AndroidPowerMonitor(androidContext()) }
}

/** Saves uncaught exceptions to disk, then hands them to the default handler (which ends the process). */
fun installAndroidCrashHandler(recorder: CrashRecorder) {
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
        recorder.record(thread.name, throwable)
        previous?.uncaughtException(thread, throwable)
    }
}
