package com.ghostnotes.ui

import com.ghostnotes.shared.domain.spatial.ar.ArFrameInfo
import com.ghostnotes.ui.feature.ar.arStatusLine
import kotlin.test.Test
import kotlin.test.assertEquals

/** Phase 10: the AR settings line says honestly whether occlusion is working on this device right now. */
class ArStatusLineTest {
    @Test
    fun saysWhatTheEngineIsDoing() {
        assertEquals("Now: 30 fps · depth on · hiding behind real objects", arStatusLine(ArFrameInfo(framesPerSecond = 29.7f, depthSupported = true, depthActive = true, occlusionActive = true), true))
        assertEquals("Now: 30 fps · depth on · hiding behind real objects once depth is ready (move the phone a little)", arStatusLine(ArFrameInfo(framesPerSecond = 30f, depthSupported = true, depthActive = true), true))
        assertEquals("Now: 24 fps · no depth on this device · cannot hide ghosts behind real objects here", arStatusLine(ArFrameInfo(framesPerSecond = 24f), true))
        assertEquals("Now: 30 fps · depth on · hiding behind real objects is off", arStatusLine(ArFrameInfo(framesPerSecond = 30f, depthSupported = true, depthActive = true, occlusionActive = true), false))
    }
}
