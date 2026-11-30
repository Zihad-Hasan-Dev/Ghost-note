package com.ghostnotes.shared.domain.repository

import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaAsset
import com.ghostnotes.shared.domain.model.MediaIntegrity
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.NewGhostObject
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.StylePreset
import com.ghostnotes.shared.domain.model.StorageUsage
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.Placement
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface GhostObjectRepository {
    /** Objects that are not trashed, newest first. */
    fun observeActive(): Flow<List<GhostObject>>
    fun observeTrashed(): Flow<List<GhostObject>>
    fun observe(id: GhostId): Flow<GhostObject?>
    fun observeCountsByType(): Flow<Map<GhostObjectType, Long>>

    suspend fun get(id: GhostId): AppResult<GhostObject>
    suspend fun create(input: NewGhostObject): AppResult<GhostObject>

    /**
     * Creates the object and its geographic placement in one transaction, so there is never an
     * object row without its placement, or a placement without its object.
     */
    suspend fun createWithGeoPlacement(input: NewGhostObject, fix: GeoFix): AppResult<Pair<GhostObject, Placement>>
    suspend fun update(obj: GhostObject): AppResult<GhostObject>
    suspend fun setFavorite(id: GhostId, favorite: Boolean): AppResult<Unit>
    suspend fun moveToTrash(id: GhostId): AppResult<Unit>
    suspend fun restoreFromTrash(id: GhostId): AppResult<Unit>

    /** Deletes the object, its placements and its media rows and files. This cannot be undone. */
    suspend fun deletePermanently(id: GhostId): AppResult<Unit>
}

interface PlacementRepository {
    fun observeAll(): Flow<List<Placement>>
    fun observeForObject(objectId: GhostId): Flow<List<Placement>>
    suspend fun upsert(placement: Placement): AppResult<Unit>
    suspend fun delete(id: String): AppResult<Unit>
    suspend fun get(id: String): Placement?

    /** Placements whose stored geohash starts with any of [cellPrefixes]. */
    suspend fun findInCells(cellPrefixes: Set<String>): List<Placement>
}

interface MediaRepository {
    fun observeForObject(objectId: GhostId): Flow<List<MediaAsset>>
    suspend fun get(assetId: String): AppResult<MediaAsset>

    /**
     * Writes [bytes] to private storage and records the file in the database.
     * The file is written to a temp path, then moved atomically. If recording it in the database
     * fails, the file is deleted, so a failure leaves nothing behind.
     */
    suspend fun store(kind: MediaKind, bytes: ByteArray, mimeType: String, extension: String, objectId: GhostId?): AppResult<MediaAsset>
    /** The file's bytes. Files of an unlocked password-protected ghost are decrypted; locked ones fail. */
    suspend fun read(asset: MediaAsset): AppResult<ByteArray>
    /** The file's bytes exactly as stored (encrypted for protected ghosts). */
    suspend fun readRaw(asset: MediaAsset): AppResult<ByteArray>
    suspend fun delete(assetId: String): AppResult<Unit>
    suspend fun verify(asset: MediaAsset): MediaIntegrity
    /**
     * A path a platform API can open (audio playback). For an unlocked protected ghost this is a decrypted copy in a
     * private cache folder that is emptied when the app locks.
     */
    suspend fun absolutePath(asset: MediaAsset): String
    suspend fun storageUsage(): StorageUsage
}

interface SettingsRepository {
    val settings: StateFlow<AppSettings>
    suspend fun update(transform: (AppSettings) -> AppSettings): AppResult<AppSettings>
    suspend fun resetToDefaults(): AppResult<AppSettings>
}

/** Database facts for Diagnostics. */
interface DatabaseInfo {
    val schemaVersion: Long
    suspend fun integrityCheck(): AppResult<String>
    suspend fun tableCounts(): Map<String, Long>
}

/**
 * A file to save together with an object. The draft's content refers to it by [key] (for example
 * `"new:render"`); the composer replaces the key with the real asset id once the file is stored.
 */
class DraftMedia(
    val key: String,
    val kind: MediaKind,
    val bytes: ByteArray,
    val mimeType: String,
    val extension: String,
) {
    init { require(key.startsWith(NEW_PREFIX)) { "draft media keys start with '$NEW_PREFIX'" } }

    companion object {
        const val NEW_PREFIX = "new:"
    }
}

/** Everything a studio produces when the user saves. */
data class GhostDraft(
    val type: GhostObjectType,
    val title: String,
    val description: String = "",
    val content: GhostContent,
    val style: ObjectStyle = ObjectStyle(),
    val media: List<DraftMedia> = emptyList(),
)

/**
 * Saves objects together with their media files, atomically from the user's point of view:
 * a save either fully succeeds or leaves the previous state (no half-written object, no object
 * pointing at a missing file, no orphaned files).
 */
interface GhostComposer {
    suspend fun create(draft: GhostDraft, location: GeoFix? = null): AppResult<GhostObject>

    /**
     * Replaces title, description, content, style and media. Media the new content no longer references is deleted.
     * [touch] false keeps "modified" (password protection re-stores the same ghost encrypted). Refused while the
     * ghost is a sealed, unopened or expired time capsule.
     */
    suspend fun update(id: GhostId, draft: GhostDraft, touch: Boolean = true): AppResult<GhostObject>

    /**
     * Copies the object, its media files, its geographic position (AR anchors are never copied) and its visibility
     * rules. Refused for password-protected ghosts and sealed or expired time capsules.
     */
    suspend fun duplicate(id: GhostId): AppResult<GhostObject>

    /** Moves the object to a new geographic position. Any AR placement is reset, because it no longer applies. */
    suspend fun moveTo(id: GhostId, fix: GeoFix): AppResult<Placement>

    /** Removes the object's position. The object stays in the library. */
    suspend fun removeLocation(id: GhostId): AppResult<Unit>

    /**
     * Corrects the geographic position by hand (for example dragging it on the map to where it really
     * is, when GPS was off by some metres). Unlike [moveTo], any AR placement and its saved surface
     * images are kept: they describe the real spot, which has not changed, only the GPS estimate of it.
     * Corrections of more than [MAX_GEO_CORRECTION_M] are refused; use [moveTo] for a real move.
     */
    suspend fun adjustGeoPosition(id: GhostId, coordinate: com.ghostnotes.shared.domain.spatial.GeoCoordinate, accuracyM: Double): AppResult<Placement>

    companion object {
        const val MAX_GEO_CORRECTION_M = 500.0
    }
}

interface StylePresetRepository {
    fun observeAll(): Flow<List<StylePreset>>
    suspend fun save(name: String, style: ObjectStyle): AppResult<StylePreset>
    suspend fun delete(id: String): AppResult<Unit>
}
