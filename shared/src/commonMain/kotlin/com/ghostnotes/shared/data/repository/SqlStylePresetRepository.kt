package com.ghostnotes.shared.data.repository

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.IdGenerator
import com.ghostnotes.shared.data.decodeStyle
import com.ghostnotes.shared.data.encodeStyle
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.StylePreset
import com.ghostnotes.shared.domain.repository.StylePresetRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class SqlStylePresetRepository(
    private val database: GhostDatabase,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
    private val ids: IdGenerator = IdGenerator.Uuid,
) : StylePresetRepository {
    private val log = Logger.withTag("StylePresets")
    private val q get() = database.stylePresetQueries

    override fun observeAll(): Flow<List<StylePreset>> = q.selectAll().asFlow().mapToList(dispatchers.io).map { rows ->
        rows.map { StylePreset(it.id, it.name, decodeStyle(it.style_json), it.created_at) }
    }

    override suspend fun save(name: String, style: ObjectStyle): AppResult<StylePreset> = dispatchers.db("save style") {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) throw AppException(AppError.Validation("Give the style a name"))
        if (trimmed.length > NAME_MAX) throw AppException(AppError.Validation("Style names are at most $NAME_MAX characters"))
        if (q.countAll().executeAsOne() >= MAX_PRESETS) throw AppException(AppError.Validation("You can keep up to $MAX_PRESETS saved styles"))
        val preset = StylePreset(ids.newId(), trimmed, style.sanitized(), clock.now().toEpochMilliseconds())
        q.insert(preset.id, preset.name, encodeStyle(preset.style), preset.createdAtMillis)
        log.i { "Saved style preset '${preset.name}'" }
        preset
    }

    override suspend fun delete(id: String): AppResult<Unit> = dispatchers.db("delete style") { q.deleteById(id) }

    companion object {
        const val NAME_MAX = 40
        const val MAX_PRESETS = 50
    }
}
