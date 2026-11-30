package com.ghostnotes.shared.domain.repository

import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.SpatialAnchorRef
import com.ghostnotes.shared.domain.spatial.SpatialTransform
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingSnapshot
import com.ghostnotes.shared.domain.spatial.VisualReference

/** A new reference image to store with a placement. */
class ReferenceDraft(
    val png: ByteArray,
    val physicalWidthM: Float,
    val objectInReference: Pose,
    val surface: SurfaceKind,
    val quality: Float,
)

/** Everything an AR placement saves: the geographic fix and the spatial layer, kept apart. */
class ArPlacementDraft(
    val objectId: GhostId,
    /** Reuse this placement row (re-placing an object keeps its id). Null creates one. */
    val placementId: String?,
    val fix: GeoFix,
    val anchor: SpatialAnchorRef,
    val transform: SpatialTransform,
    val surface: SurfaceKind,
    val tracking: TrackingSnapshot,
    val confidence: PlacementConfidence,
    val references: List<ReferenceDraft>,
    val hintPhotoJpeg: ByteArray?,
    val userHint: String?,
    val heightAboveFloorM: Float? = null,
    /** A saved platform map (ARKit ARWorldMap), when supported. */
    val spatialMap: ByteArray? = null,
)

/** A pose change in the current session (move, rotate, resize, lift). */
class PoseUpdate(
    val anchor: SpatialAnchorRef,
    val transform: SpatialTransform,
    /** References whose relation to the object is still known, with recomputed object poses. Others are deleted. */
    val keptReferences: List<VisualReference>,
    val newReferences: List<ReferenceDraft> = emptyList(),
    val surface: SurfaceKind? = null,
    val confidence: PlacementConfidence? = null,
)

/**
 * Saves the spatial layer of placements together with their files (reference images, hint photo,
 * spatial map). Like the composer, every call either fully succeeds or leaves the old state: new
 * files are removed if the row cannot be written, and replaced files are deleted only after the commit.
 */
interface SpatialPlacementService {
    suspend fun save(draft: ArPlacementDraft): AppResult<Placement>
    suspend fun updatePose(placementId: String, update: PoseUpdate): AppResult<Placement>
    suspend fun addReference(placementId: String, reference: ReferenceDraft): AppResult<Placement>
    suspend fun setLocked(placementId: String, locked: Boolean): AppResult<Placement>
    suspend fun setHiddenInAr(placementId: String, hidden: Boolean): AppResult<Placement>
    suspend fun setHint(placementId: String, hint: String?): AppResult<Placement>
    suspend fun saveSpatialMap(placementId: String, map: ByteArray): AppResult<Placement>

    /** Removes the AR placement and its files. The geographic position stays. */
    suspend fun clearSpatial(placementId: String): AppResult<Placement>
}
