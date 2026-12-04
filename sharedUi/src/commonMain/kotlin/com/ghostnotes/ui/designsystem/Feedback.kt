package com.ghostnotes.ui.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * Phase 10: one vocabulary of touch feedback for the whole app, so the same kind of moment always feels the same.
 * The system decides the strength (and turns it off when the user disabled touch feedback).
 */
@Stable
class GhostHaptics(private val haptics: HapticFeedback) {
    /** Something was saved, placed or unlocked. */
    fun success() = haptics.performHapticFeedback(HapticFeedbackType.Confirm)
    /** Something was refused (wrong PIN, nothing to place on). */
    fun reject() = haptics.performHapticFeedback(HapticFeedbackType.Reject)
    /** A switch flipped. */
    fun toggle(on: Boolean) = haptics.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
    /** A step in a choice (segmented control, slider detent, PIN digit). */
    fun tick() = haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    /** A long press picked something up (selection, drag). */
    fun pickUp() = haptics.performHapticFeedback(HapticFeedbackType.LongPress)
}

@Composable
fun rememberGhostHaptics(): GhostHaptics {
    val h = LocalHapticFeedback.current
    return remember(h) { GhostHaptics(h) }
}
