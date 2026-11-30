package com.ghostnotes.shared.platform

import com.ghostnotes.shared.domain.spatial.CompassMath
import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.HeadingSmoother
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import platform.CoreMotion.CMAttitudeReferenceFrameXTrueNorthZVertical
import platform.CoreMotion.CMMagneticFieldCalibrationAccuracyHigh
import platform.CoreMotion.CMMagneticFieldCalibrationAccuracyLow
import platform.CoreMotion.CMMagneticFieldCalibrationAccuracyMedium
import platform.CoreMotion.CMMotionManager
import platform.Foundation.NSDate
import platform.Foundation.NSOperationQueue
import platform.Foundation.timeIntervalSince1970

/**
 * The compass on iOS: CoreMotion device motion in the "X true north, Z vertical" reference frame,
 * which is already corrected to true north (iOS uses the location permission Ghost Notes asks for).
 *
 * CoreMotion's attitude matrix maps the reference frame to the device frame, so device axis k in the
 * reference frame is row k: (m_k1, m_k2, m_k3), with reference X = north, Y = west, Z = up. It is
 * rearranged into the device → East-North-Up layout that [CompassMath.cameraHeadingDeg] expects.
 */
@OptIn(ExperimentalForeignApi::class)
class IosHeadingProvider : HeadingProvider {
    private val manager = CMMotionManager()

    override fun isAvailable(): Boolean =
        manager.deviceMotionAvailable && (CMMotionManager.availableAttitudeReferenceFrames() and CMAttitudeReferenceFrameXTrueNorthZVertical) != 0uL

    override fun headings(near: GeoCoordinate?): Flow<DeviceHeading> = callbackFlow {
        if (!isAvailable()) { close(); return@callbackFlow }
        val smoother = HeadingSmoother(alpha = 0.25)
        val motion = CMMotionManager()
        motion.deviceMotionUpdateInterval = 0.1
        motion.startDeviceMotionUpdatesUsingReferenceFrame(CMAttitudeReferenceFrameXTrueNorthZVertical, NSOperationQueue.mainQueue) { data, _ ->
            val dm = data ?: return@startDeviceMotionUpdatesUsingReferenceFrame
            val r = FloatArray(9)
            dm.attitude.rotationMatrix.useContents {
                val rows = arrayOf(doubleArrayOf(m11, m12, m13), doubleArrayOf(m21, m22, m23), doubleArrayOf(m31, m32, m33))
                for (k in 0 until 3) {
                    val (north, west, up) = Triple(rows[k][0], rows[k][1], rows[k][2])
                    r[k] = (-west).toFloat()     // East
                    r[3 + k] = north.toFloat()   // North
                    r[6 + k] = up.toFloat()      // Up
                }
            }
            val heading = CompassMath.cameraHeadingDeg(r) ?: return@startDeviceMotionUpdatesUsingReferenceFrame
            val accuracy = when (dm.magneticField.useContents { accuracy }) {
                CMMagneticFieldCalibrationAccuracyHigh -> 10.0
                CMMagneticFieldCalibrationAccuracyMedium -> 20.0
                CMMagneticFieldCalibrationAccuracyLow -> 35.0
                else -> 60.0
            }
            val smooth = smoother.add(heading)
            val unsteady = (1.0 - smoother.steadiness) * 90.0
            trySend(DeviceHeading(smooth, (accuracy + unsteady).coerceIn(3.0, 90.0), (NSDate().timeIntervalSince1970 * 1000).toLong()))
        }
        awaitClose { motion.stopDeviceMotionUpdates() }
    }.conflate()
}
