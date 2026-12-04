package com.ghostnotes.shared.app

import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppInfo
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.CrashRecorder
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.appCatching
import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.data.media.MediaMaintenance
import com.ghostnotes.shared.data.repository.SqlSettingsRepository
import com.ghostnotes.shared.domain.spatial.SpatialCapabilityChecker
import com.ghostnotes.shared.platform.AppDirectories
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.files.SystemFileSystem

sealed interface StartupState {
    data object Starting : StartupState
    /** [damagedDatabase]: Android found the database damaged and Ghost Notes kept it aside (Phase 9 recovery). */
    data class Ready(val previousCrash: String?, val damagedDatabase: String? = null) : StartupState
    /** [databaseProblem]: the database could not be opened, so the recovery choices are offered (Phase 9). */
    data class Failed(val error: AppError, val databaseProblem: Boolean = false) : StartupState
}

/**
 * Runs once per process before the UI is shown, and again when the user taps Retry after a failure.
 * Order: folders → database → settings → maintenance → capability checks.
 */
class AppInitializer(
    private val directories: AppDirectories,
    private val databaseProvider: DatabaseProvider,
    private val settings: SqlSettingsRepository,
    private val mediaFiles: MediaFileStore,
    private val crashRecorder: CrashRecorder,
    private val capabilityChecker: SpatialCapabilityChecker,
    private val appInfo: AppInfo,
    private val dispatchers: DispatcherProvider,
    private val appScope: CoroutineScope,
    /**
     * Created only after the database opened (it needs the open database). Passing the instance would open the
     * database while the app's objects are being created, outside the error handling below (fixed in Phase 9).
     */
    private val mediaMaintenance: (() -> MediaMaintenance)? = null,
    /** Map housekeeping (interrupted downloads, cache size). Runs in the background, never blocks startup. */
    private val mapMaintenance: (suspend () -> Unit)? = null,
    /** Services that need the open database (Phase 7 reminders). Started once, after the first successful start. */
    private val onReady: (() -> Unit)? = null,
    /** Phase 9: the name of a damaged database Android set aside at open, if any. */
    private val damagedNotice: (() -> String?)? = null,
) {
    private val log = Logger.withTag("Startup")
    private var followingLogLevel = false

    suspend fun initialize(): StartupState = withContext(dispatchers.io) {
        log.i { "Starting ${appInfo.appName} ${appInfo.versionName} on ${appInfo.platform.displayName} ${appInfo.osVersion} (${appInfo.deviceModel})" }

        val dirs = appCatching(mapError = { AppError.Storage("Could not create app folders", it) }) {
            listOf(directories.root, directories.media, directories.logs, directories.cache).forEach {
                if (!SystemFileSystem.exists(it)) SystemFileSystem.createDirectories(it)
            }
        }
        if (dirs is AppResult.Err) return@withContext fail(dirs.error)

        val db = appCatching(mapError = { AppError.Database("The local database could not be opened", it) }) {
            // Touching the database opens it, creates it, or migrates it.
            databaseProvider.database.appSettingQueries.countAll().executeAsOne()
        }
        if (db is AppResult.Err) return@withContext fail(db.error).copy(databaseProblem = true)

        when (val s = settings.load()) {
            is AppResult.Err -> return@withContext fail(s.error)
            is AppResult.Ok -> applyLogLevel(s.value.verboseLogging)
        }

        // Follow the verbose-logging setting from now on. Only once: Retry calls initialize() again.
        if (!followingLogLevel) {
            followingLogLevel = true
            appScope.launch {
                settings.settings.distinctUntilChangedBy { it.verboseLogging }.collect { applyLogLevel(it.verboseLogging) }
            }
        }

        runCatching { mediaFiles.cleanTemp() }
        // Leftovers of saves that were interrupted. Failure here never blocks startup.
        mediaMaintenance?.let { m -> runCatching { m().sweep() }.onFailure { log.w(it) { "Media cleanup failed" } } }
        appScope.launch { capabilityChecker.refresh() }
        mapMaintenance?.let { task -> appScope.launch { runCatching { task() }.onFailure { log.w(it) { "Map maintenance failed" } } } }

        onReady?.let { runCatching { it() }.onFailure { e -> log.w(e) { "A background service did not start" } } }

        val crash = crashRecorder.readLastCrash()
        if (crash != null) log.w { "Previous session ended in a crash (details in Diagnostics)" }
        log.i { "Startup complete" }
        StartupState.Ready(crash, damagedNotice?.invoke())
    }

    private fun applyLogLevel(verbose: Boolean) {
        Logger.setMinSeverity(if (verbose) Severity.Debug else Severity.Info)
    }

    private fun fail(error: AppError): StartupState.Failed {
        log.e(error.cause) { "Startup failed: ${error.message}" }
        return StartupState.Failed(error)
    }
}
