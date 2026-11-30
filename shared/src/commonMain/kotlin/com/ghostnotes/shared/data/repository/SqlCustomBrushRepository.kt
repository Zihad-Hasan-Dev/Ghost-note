package com.ghostnotes.shared.data.repository

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.IdGenerator
import com.ghostnotes.shared.data.GhostJson
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.model.CustomBrush
import com.ghostnotes.shared.domain.model.SavedBrush
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** The user's own drawing brushes (Phase 8). */
interface CustomBrushRepository {
    fun observeAll(): Flow<List<SavedBrush>>
    suspend fun save(name: String, brush: CustomBrush): AppResult<SavedBrush>
    suspend fun update(id: String, name: String, brush: CustomBrush): AppResult<Unit>
    suspend fun delete(id: String): AppResult<Unit>

    companion object {
        const val NAME_MAX = 40
        const val MAX_BRUSHES = 100
    }
}

class SqlCustomBrushRepository(
    private val database: GhostDatabase,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
    private val ids: IdGenerator = IdGenerator.Uuid,
) : CustomBrushRepository {
    private val q get() = database.customBrushQueries

    private fun decode(json: String) = runCatching { GhostJson.decodeFromString(CustomBrush.serializer(), json) }.getOrDefault(CustomBrush()).sanitized()
    private fun encode(b: CustomBrush) = GhostJson.encodeToString(CustomBrush.serializer(), b.sanitized())

    private fun cleanName(name: String): String {
        val n = name.trim()
        if (n.isEmpty()) throw AppException(AppError.Validation("Give the brush a name"))
        if (n.length > CustomBrushRepository.NAME_MAX) throw AppException(AppError.Validation("The name is longer than ${CustomBrushRepository.NAME_MAX} characters"))
        return n
    }

    override fun observeAll(): Flow<List<SavedBrush>> = q.selectBrushes().asFlow().mapToList(dispatchers.io).map { rows ->
        rows.map { SavedBrush(it.id, it.name, decode(it.brush_json), it.created_at) }
    }

    override suspend fun save(name: String, brush: CustomBrush): AppResult<SavedBrush> = dispatchers.db("save brush") {
        val n = cleanName(name)
        if (q.countBrushes().executeAsOne() >= CustomBrushRepository.MAX_BRUSHES) throw AppException(AppError.Validation("You can keep up to ${CustomBrushRepository.MAX_BRUSHES} brushes"))
        val id = ids.newId()
        val now = clock.now().toEpochMilliseconds()
        q.insertBrush(id, n, encode(brush), now, now)
        SavedBrush(id, n, brush.sanitized(), now)
    }

    override suspend fun update(id: String, name: String, brush: CustomBrush): AppResult<Unit> = dispatchers.db("save brush") {
        q.updateBrush(cleanName(name), encode(brush), clock.now().toEpochMilliseconds(), id)
    }

    override suspend fun delete(id: String): AppResult<Unit> = dispatchers.db("delete brush") { q.deleteBrush(id) }
}
