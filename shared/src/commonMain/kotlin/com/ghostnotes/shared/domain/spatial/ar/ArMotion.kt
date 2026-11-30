package com.ghostnotes.shared.domain.spatial.ar

import com.ghostnotes.shared.domain.spatial.Vector3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * AMBIENT MOTION. Both renderers (ARCore/GLES and ARKit/SceneKit) animate ghosts with these
 * functions, so they look the same on both platforms and the numbers are unit-tested. Every effect
 * is small and slow on purpose ("avoid excessive animation"), and all of them stop when animations
 * are off (reduce motion, or the AR setting).
 */
object ArMotion {
    /** Half the hover travel: 6 mm up and down. */
    const val HOVER_AMPLITUDE_M = 0.006f
    const val HOVER_PERIOD_MS = 4_800L
    const val APPEAR_MS = 520L
    const val SELECT_MS = 220L
    const val PULSE_PERIOD_MS = 1_800L
    const val FOCUS_PERIOD_MS = 2_600L

    /** A stable 0..1 phase per node, so ghosts near each other do not bob in step. */
    fun phaseOf(id: String): Float = (id.hashCode() and 0xFFFF) / 65_535f

    /** Vertical offset of the drawn node (not of its shadow) at [timeMs]. */
    fun hoverOffsetM(node: ArNode, timeMs: Long, animate: Boolean): Float {
        if (!animate || node.motion != NodeMotion.HOVER || node.ghosted) return 0f
        val t = (timeMs % HOVER_PERIOD_MS) / HOVER_PERIOD_MS.toFloat() + phaseOf(node.id)
        return HOVER_AMPLITUDE_M * (0.5f + 0.5f * sin(2f * PI.toFloat() * t))
    }

    /** 0 → 1 as a newly discovered ghost fades and grows into place (ease-out cubic). */
    fun appear(elapsedMs: Long, animate: Boolean): Float {
        if (!animate) return 1f
        val x = (elapsedMs.toFloat() / APPEAR_MS).coerceIn(0f, 1f)
        val inv = 1f - x
        return 1f - inv * inv * inv
    }

    /** Scale while appearing: from 92 % to full size. */
    fun appearScale(progress: Float): Float = 0.92f + 0.08f * progress.coerceIn(0f, 1f)

    /** A selected ghost grows by 4 % (ease-out) so the choice is felt, then stays there. */
    fun selectionScale(selectedForMs: Long?, animate: Boolean): Float {
        if (selectedForMs == null) return 1f
        if (!animate) return 1.04f
        val x = (selectedForMs.toFloat() / SELECT_MS).coerceIn(0f, 1f)
        return 1f + 0.04f * (1f - (1f - x) * (1f - x))
    }

    /** Halo strength of a selected ghost: a slow breath between 70 % and 100 %. */
    fun selectionPulse(timeMs: Long, animate: Boolean): Float {
        if (!animate) return 1f
        val t = (timeMs % PULSE_PERIOD_MS) / PULSE_PERIOD_MS.toFloat()
        return 0.85f + 0.15f * sin(2f * PI.toFloat() * t)
    }

    /** Halo strength around the ghost being looked for: 20 %..60 %, slower than selection. */
    fun focusPulse(timeMs: Long, animate: Boolean): Float {
        if (!animate) return 0.45f
        val t = (timeMs % FOCUS_PERIOD_MS) / FOCUS_PERIOD_MS.toFloat()
        return 0.4f + 0.2f * sin(2f * PI.toFloat() * t)
    }

    class Bar(val height: Float, val played: Boolean)

    /**
     * The 3D waveform of an audio card: [count] bars, heights 0.08..1. At rest the recording's own
     * shape is shown, breathing very slightly; while playing, bars near the play head swell and the
     * played part is marked, so the sound can be "seen" in the room.
     */
    fun waveformBars(levels: List<Float>, count: Int, timeMs: Long, playing: Boolean, progress: Float, animate: Boolean): List<Bar> {
        require(count > 0)
        val src = if (levels.isEmpty()) List(count) { 0.3f } else levels
        return List(count) { i ->
            val frac = (i + 0.5f) / count
            // Max of the source levels that fall into this bar.
            val a = (i * src.size / count).coerceIn(0, src.size - 1)
            val b = max(a + 1, ((i + 1) * src.size / count).coerceIn(1, src.size))
            var level = 0f
            for (k in a until b) level = max(level, src[k])
            var h = level
            if (animate) {
                if (playing) {
                    val near = 1f - min(1f, abs(frac - progress) * 8f)
                    val wobble = 0.5f + 0.5f * sin(timeMs / 90f + i * 1.7f)
                    h = h * (0.75f + 0.25f * wobble) + 0.35f * near * wobble
                } else {
                    h *= 0.94f + 0.06f * sin(timeMs / 700f + i * 0.45f)
                }
            }
            Bar(h.coerceIn(0.08f, 1f), playing && frac <= progress)
        }
    }
}

/** Where a soft contact shadow falls, given the estimated main light. */
data class ShadowShape(
    /** Horizontal shift of the shadow's centre away from the light, in metres (world x, z). */
    val offsetX: Float,
    val offsetZ: Float,
    /** Size factor ≥ 1: low light stretches the shadow. */
    val stretch: Float,
    /** Opacity factor 0..1: light from straight above gives the darkest shadow. */
    val strength: Float,
)

object ShadowGeometry {
    /**
     * The shadow of an object whose centre is [heightM] above the surface, lit from [towardsLight]
     * (a world direction pointing at the light; y is up). Light from below or a missing estimate
     * gives a centred shadow. The shift is capped so the shadow never detaches from the object.
     */
    fun forLight(towardsLight: Vector3, heightM: Float, valid: Boolean = true): ShadowShape {
        val len = towardsLight.length()
        if (!valid || len < 1e-4f) return ShadowShape(0f, 0f, 1f, 0.8f)
        val l = Vector3(towardsLight.x / len, towardsLight.y / len, towardsLight.z / len)
        if (l.y <= 0.05f) return ShadowShape(0f, 0f, 1f, 0.6f)
        val h = max(0f, heightM)
        val horizontal = sqrt(l.x * l.x + l.z * l.z)
        // A point at height h casts its shadow h·tan(θ) away from the light. Soften to half of that.
        var dx = -l.x / l.y * h * 0.5f
        var dz = -l.z / l.y * h * 0.5f
        val shift = sqrt(dx * dx + dz * dz)
        val cap = 0.6f * h
        if (shift > cap && shift > 0f) { dx *= cap / shift; dz *= cap / shift }
        val stretch = 1f + 0.4f * min(1f, horizontal / l.y)
        return ShadowShape(dx, dz, stretch, (0.55f + 0.45f * l.y).coerceIn(0f, 1f))
    }
}
