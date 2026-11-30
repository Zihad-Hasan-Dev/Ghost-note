package com.ghostnotes.shared.data.repository

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.settings.AppSettingsCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Takes the [DatabaseProvider], not an opened database. [AppInitializer][com.ghostnotes.shared.app.AppInitializer]
 * depends on this class, and the database must only be opened inside the initializer's error handling.
 * Opening it at injection time would turn a database failure into a crash instead of the Retry screen.
 */
class SqlSettingsRepository(
    private val provider: DatabaseProvider,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
) : SettingsRepository {
    private val database: GhostDatabase get() = provider.database
    private val log = Logger.withTag("Settings")
    private val mutex = Mutex()
    private val _settings = MutableStateFlow(AppSettings())
    override val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    /** Loads stored settings. Called by the app initializer before any screen is shown. */
    suspend fun load(): AppResult<AppSettings> = dispatchers.db("load settings") {
        val values = database.appSettingQueries.selectAll().executeAsList().associate { it.setting_key to it.setting_value }
        AppSettingsCodec.decode(values).also { _settings.value = it }
    }

    override suspend fun update(transform: (AppSettings) -> AppSettings): AppResult<AppSettings> = mutex.withLock {
        val next = transform(_settings.value)
        val result = dispatchers.db("save settings") {
            val now = clock.now().toEpochMilliseconds()
            database.transaction {
                AppSettingsCodec.encode(next).forEach { (k, v) -> database.appSettingQueries.upsert(k, v, now) }
            }
            next
        }
        if (result is AppResult.Ok) {
            _settings.value = next
            log.d { "Settings saved" }
        }
        result
    }

    override suspend fun resetToDefaults(): AppResult<AppSettings> = mutex.withLock {
        val defaults = AppSettings(onboardingCompleted = _settings.value.onboardingCompleted)
        dispatchers.db("reset settings") {
            val now = clock.now().toEpochMilliseconds()
            database.transaction {
                database.appSettingQueries.deleteAll()
                AppSettingsCodec.encode(defaults).forEach { (k, v) -> database.appSettingQueries.upsert(k, v, now) }
            }
            defaults
        }.also { if (it is AppResult.Ok) _settings.value = defaults }
    }
}
