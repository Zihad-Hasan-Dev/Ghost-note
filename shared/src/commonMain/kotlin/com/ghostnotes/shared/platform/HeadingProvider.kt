package com.ghostnotes.shared.platform

import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import kotlinx.coroutines.flow.Flow

/**
 * The device compass: which way the back camera points, relative to true north.
 * Android: rotation-vector sensor (or accelerometer + magnetometer) with the offline World Magnetic
 * Model declination. iOS: CoreMotion's true-north reference frame. No permission is needed on
 * Android; iOS uses the location permission Ghost Notes already asks for to correct to true north.
 */
interface HeadingProvider {
    /** False when the device has no usable compass sensor. */
    fun isAvailable(): Boolean

    /**
     * Headings while collected (a few per second, smoothed). [near] is the current position, used
     * for magnetic declination; without it magnetic north is used (a few degrees off in most places).
     * The sensor runs only while the flow is collected.
     */
    fun headings(near: GeoCoordinate?): Flow<DeviceHeading>
}

/** A device without a compass. Direction indicators then say the direction is unknown. */
object NoHeadingProvider : HeadingProvider {
    override fun isAvailable() = false
    override fun headings(near: GeoCoordinate?): Flow<DeviceHeading> = kotlinx.coroutines.flow.emptyFlow()
}
