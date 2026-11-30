package com.ghostnotes.shared.platform

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.domain.spatial.SpatialCapability
import com.ghostnotes.shared.domain.spatial.SpatialCapabilityChecker
import com.ghostnotes.shared.domain.spatial.SpatialPlatform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.ARKit.ARFrameSemanticSceneDepth
import platform.ARKit.ARWorldTrackingConfiguration

/** Reads ARKit's static support flags. No AR session is started. */
class ArKitCapabilityChecker : SpatialCapabilityChecker {
    private val log = Logger.withTag("ARKit")
    private val _capability = MutableStateFlow(SpatialCapability.Checking)
    override val capability: StateFlow<SpatialCapability> = _capability.asStateFlow()

    override suspend fun refresh(): SpatialCapability {
        val supported = ARWorldTrackingConfiguration.isSupported
        val cap = if (supported) {
            SpatialCapability(
                platform = SpatialPlatform.ARKIT,
                availability = SpatialCapability.Availability.SUPPORTED,
                supportsDepth = ARWorldTrackingConfiguration.supportsFrameSemantics(ARFrameSemanticSceneDepth),
                supportsLightEstimation = true,
                supportsVerticalPlanes = true,
                // ARKit can save and reload an ARWorldMap locally, which is how relocalization works offline.
                supportsLocalMapPersistence = true,
            )
        } else {
            SpatialCapability(SpatialPlatform.ARKIT, SpatialCapability.Availability.UNSUPPORTED, detail = "ARKit world tracking not supported")
        }
        log.i { "AR capability: ${cap.availability}" }
        _capability.value = cap
        return cap
    }
}
