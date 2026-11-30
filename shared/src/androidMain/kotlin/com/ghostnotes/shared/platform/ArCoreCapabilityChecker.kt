package com.ghostnotes.shared.platform

import android.content.Context
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.domain.spatial.SpatialCapability
import com.ghostnotes.shared.domain.spatial.SpatialCapabilityChecker
import com.ghostnotes.shared.domain.spatial.SpatialPlatform
import com.google.ar.core.ArCoreApk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Asks ARCore whether this device supports AR. It does not start a camera session. Detailed
 * features (depth, light estimation) can only be checked on a live session, which Phase 3 adds.
 */
class ArCoreCapabilityChecker(private val context: Context) : SpatialCapabilityChecker {
    private val log = Logger.withTag("ARCore")
    private val _capability = MutableStateFlow(SpatialCapability.Checking)
    override val capability: StateFlow<SpatialCapability> = _capability.asStateFlow()

    override suspend fun refresh(): SpatialCapability = withContext(Dispatchers.Main) {
        val result = runCatching {
            var availability = ArCoreApk.getInstance().checkAvailability(context)
            var attempts = 0
            // The first call can return a transient "checking" state while ARCore looks up the device.
            while (availability.isTransient && attempts < 25) {
                delay(200)
                availability = ArCoreApk.getInstance().checkAvailability(context)
                attempts++
            }
            availability
        }
        val cap = result.fold(
            onSuccess = { a ->
                when (a) {
                    ArCoreApk.Availability.SUPPORTED_INSTALLED -> supported(SpatialCapability.Availability.SUPPORTED, null)
                    ArCoreApk.Availability.SUPPORTED_APK_TOO_OLD,
                    ArCoreApk.Availability.SUPPORTED_NOT_INSTALLED -> supported(
                        SpatialCapability.Availability.SUPPORTED_NEEDS_INSTALL,
                        "Google Play Services for AR needs to be installed or updated",
                    )
                    ArCoreApk.Availability.UNSUPPORTED_DEVICE_NOT_CAPABLE ->
                        SpatialCapability(SpatialPlatform.ARCORE, SpatialCapability.Availability.UNSUPPORTED, detail = "This device is not ARCore certified")
                    else ->
                        SpatialCapability(SpatialPlatform.ARCORE, SpatialCapability.Availability.UNKNOWN, detail = "ARCore status: $a")
                }
            },
            onFailure = {
                log.w(it) { "ARCore availability check failed" }
                SpatialCapability(SpatialPlatform.ARCORE, SpatialCapability.Availability.UNKNOWN, detail = it.message)
            },
        )
        log.i { "AR capability: ${cap.availability}" }
        _capability.value = cap
        cap
    }

    private fun supported(a: SpatialCapability.Availability, detail: String?) = SpatialCapability(
        platform = SpatialPlatform.ARCORE,
        availability = a,
        // Every ARCore-certified device supports horizontal and vertical plane detection.
        supportsVerticalPlanes = true,
        // ARCore estimates lighting on all certified devices.
        supportsLightEstimation = true,
        // Depth support differs between devices and can only be read from a live Session (Phase 3).
        supportsDepth = false,
        // ARCore has no offline map persistence like ARKit's ARWorldMap.
        supportsLocalMapPersistence = false,
        detail = detail ?: "Depth support is checked when the AR session starts",
    )
}
