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
import com.ghostnotes.shared.data.decodeSpecial
import com.ghostnotes.shared.data.encodeSpecial
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.db.Ghost_moment
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.special.CapsuleState
import com.ghostnotes.shared.domain.special.Capsules
import com.ghostnotes.shared.domain.special.GhostMoment
import com.ghostnotes.shared.domain.special.GhostSpecial
import com.ghostnotes.shared.domain.special.MomentInput
import com.ghostnotes.shared.domain.special.MomentKind
import com.ghostnotes.shared.domain.special.MomentRepository
import com.ghostnotes.shared.domain.special.MomentTime
import com.ghostnotes.shared.domain.special.SecretSettings
import com.ghostnotes.shared.domain.special.SpecialRepository
import com.ghostnotes.shared.domain.special.TimeCapsule
import com.ghostnotes.shared.domain.special.VisibilityEngine
import com.ghostnotes.shared.domain.special.VisibilityPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.time.Instant

/**
 * Visibility, time capsules and secrecy. Every change is a read-check-write in one transaction, so two
 * quick taps can never, for example, change a capsule after it was sealed. None of it changes "modified".
 */
class SqlSpecialRepository(
    private val database: GhostDatabase,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
) : SpecialRepository {
    private val log = Logger.withTag("Special")
    private val q get() = database.ghostObjectQueries

    private fun change(id: GhostId, transform: (GhostSpecial, nowMs: Long) -> GhostSpecial): GhostSpecial = database.transactionWithResult {
        val row = q.selectById(id.value).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Ghost ${id.value}"))
        if (row.trashed_at != null) throw AppException(AppError.Validation("Restore it from the trash first"))
        val now = clock.now().toEpochMilliseconds()
        val next = transform(decodeSpecial(row.special_json), now)
        q.setSpecial(encodeSpecial(next), id.value)
        next
    }

    override suspend fun setVisibility(id: GhostId, policy: VisibilityPolicy): AppResult<Unit> = dispatchers.db("save visibility") {
        change(id) { s, now ->
            if (s.capsule?.let { Capsules.state(it, now) } == CapsuleState.EXPIRED) throw AppException(AppError.Validation("This time capsule has expired"))
            VisibilityEngine.validate(policy, now)?.let { throw AppException(AppError.Validation(it)) }
            s.copy(visibility = policy.copy(conditions = policy.conditions.copy(dates = policy.conditions.dates.distinct())))
        }
        log.i { "Visibility of $id: ${policy.mode}${if (policy.conditions.isEmpty) "" else " with conditions"}" }
    }

    override suspend fun setCapsuleDraft(id: GhostId, capsule: TimeCapsule): AppResult<Unit> = dispatchers.db("save time capsule") {
        change(id) { s, now ->
            if (s.capsule?.sealedAtMs != null) throw AppException(AppError.Validation("A sealed time capsule cannot be changed"))
            val draft = capsule.copy(sealedAtMs = null, openedAtMs = null, message = capsule.message.trim())
            Capsules.validate(draft, now)?.let { throw AppException(AppError.Validation(it)) }
            s.copy(capsule = draft)
        }
    }

    override suspend fun removeCapsule(id: GhostId): AppResult<Unit> = dispatchers.db("remove time capsule") {
        change(id) { s, now ->
            val c = s.capsule ?: return@change s
            when (Capsules.state(c, now)) {
                CapsuleState.SEALED, CapsuleState.READY -> throw AppException(AppError.Validation("A sealed time capsule cannot be undone before it is opened"))
                CapsuleState.EXPIRED -> throw AppException(AppError.Validation("An expired time capsule stays sealed; move it to the trash instead"))
                else -> s.copy(capsule = null)
            }
        }
    }

    override suspend fun sealCapsule(id: GhostId): AppResult<TimeCapsule> = dispatchers.db("seal time capsule") {
        val sealed = change(id) { s, now ->
            val c = s.capsule ?: throw AppException(AppError.Validation("Set an opening date first"))
            if (c.sealedAtMs != null) throw AppException(AppError.Validation("It is already sealed"))
            Capsules.validate(c, now)?.let { throw AppException(AppError.Validation(it)) }
            s.copy(capsule = c.copy(sealedAtMs = now))
        }.capsule!!
        log.i { "Sealed time capsule $id until ${Instant.fromEpochMilliseconds(sealed.unlockAtMs)}" }
        sealed
    }

    override suspend fun openCapsule(id: GhostId): AppResult<TimeCapsule> = dispatchers.db("open time capsule") {
        change(id) { s, now ->
            val c = s.capsule ?: throw AppException(AppError.Validation("It is not a time capsule"))
            when (Capsules.state(c, now)) {
                CapsuleState.READY -> s.copy(capsule = c.copy(openedAtMs = now))
                CapsuleState.OPENED -> s
                CapsuleState.SEALED -> throw AppException(AppError.Validation("It cannot be opened before ${Instant.fromEpochMilliseconds(c.unlockAtMs)}"))
                CapsuleState.EXPIRED -> throw AppException(AppError.Validation("This time capsule has expired"))
                CapsuleState.DRAFT -> throw AppException(AppError.Validation("Seal it first"))
            }
        }.capsule!!.also { log.i { "Opened time capsule $id" } }
    }

    override suspend fun setSecret(id: GhostId, secret: SecretSettings?): AppResult<Unit> = dispatchers.db("save secrecy") {
        change(id) { s, _ -> s.copy(secret = secret) }
    }
}

class SqlMomentRepository(
    private val database: GhostDatabase,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
    private val ids: IdGenerator = IdGenerator.Uuid,
) : MomentRepository {
    private val q get() = database.momentsQueries

    override fun observeAll(): Flow<List<GhostMoment>> = q.selectAllMoments().asFlow().mapToList(dispatchers.io).map { r -> r.map { it.toDomain() } }

    override fun observeForObject(id: GhostId): Flow<List<GhostMoment>> =
        q.selectMomentsFor(id.value).asFlow().mapToList(dispatchers.io).map { r -> r.map { it.toDomain() } }

    override suspend fun get(id: String): GhostMoment? = dispatchers.db("read memory") { q.selectMoment(id).executeAsOneOrNull()?.toDomain() }.getOrNull()

    private fun check(i: MomentInput) {
        MomentTime.validate(i)?.let { throw AppException(AppError.Validation(it)) }
        val row = database.ghostObjectQueries.selectById(i.objectId.value).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Ghost ${i.objectId.value}"))
        if (row.trashed_at != null) throw AppException(AppError.Validation("Restore the ghost from the trash first"))
        if (i.placeId != null && database.placesQueries.selectLocationById(i.placeId).executeAsOneOrNull() == null) {
            throw AppException(AppError.Validation("That saved place no longer exists"))
        }
    }

    override suspend fun create(input: MomentInput): AppResult<GhostMoment> = dispatchers.db("save memory") {
        database.transactionWithResult {
            check(input)
            val now = clock.now()
            val m = GhostMoment(
                ids.newId(), input.objectId, input.kind, input.title.trim(), input.note.trim(), input.date, input.timeMinute,
                input.yearly, input.notify, input.placeId, null, now, now,
            )
            q.insertMoment(
                m.id, m.objectId.value, m.kind.storageKey, m.title, m.note, m.date, m.timeMinute?.toLong(), if (m.yearly) 1 else 0,
                if (m.notify) 1 else 0, m.placeId, null, now.toEpochMilliseconds(), now.toEpochMilliseconds(),
            )
            m
        }
    }

    override suspend fun update(id: String, input: MomentInput): AppResult<GhostMoment> = dispatchers.db("save memory") {
        database.transactionWithResult {
            val old = q.selectMoment(id).executeAsOneOrNull()?.toDomain() ?: throw AppException(AppError.NotFound("Memory $id"))
            if (old.objectId != input.objectId) throw AppException(AppError.Validation("A memory cannot move to another ghost"))
            check(input)
            val now = clock.now()
            q.updateMoment(
                input.kind.storageKey, input.title.trim(), input.note.trim(), input.date, input.timeMinute?.toLong(), if (input.yearly) 1 else 0,
                if (input.notify) 1 else 0, input.placeId, now.toEpochMilliseconds(), id,
            )
            q.selectMoment(id).executeAsOne().toDomain()
        }
    }

    override suspend fun setDone(id: String, done: Boolean): AppResult<Unit> = dispatchers.db("save memory") {
        val now = clock.now().toEpochMilliseconds()
        q.setMomentDone(if (done) now else null, now, id)
    }

    override suspend fun delete(id: String): AppResult<Unit> = dispatchers.db("delete memory") { q.deleteMoment(id) }
}

internal fun Ghost_moment.toDomain(): GhostMoment = GhostMoment(
    id = id,
    objectId = GhostId(object_id),
    kind = MomentKind.fromStorageKey(kind),
    title = title,
    note = note,
    date = moment_date,
    timeMinute = time_minute?.toInt(),
    yearly = yearly != 0L,
    notify = notify != 0L,
    placeId = place_id,
    doneAt = done_at?.let(Instant::fromEpochMilliseconds),
    createdAt = Instant.fromEpochMilliseconds(created_at),
    updatedAt = Instant.fromEpochMilliseconds(updated_at),
)
