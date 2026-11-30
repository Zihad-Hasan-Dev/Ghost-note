package com.ghostnotes.ui

import androidx.compose.ui.graphics.Color
import com.ghostnotes.shared.domain.model.DrawOp
import com.ghostnotes.shared.domain.model.DrawingDocument
import com.ghostnotes.shared.domain.model.DrawingLayer
import com.ghostnotes.shared.domain.model.BrushKind
import com.ghostnotes.shared.domain.model.PhotoEdit
import com.ghostnotes.shared.domain.model.ShapeKind
import com.ghostnotes.ui.feature.studio.StudioRegistry
import com.ghostnotes.ui.render.NoteThemes
import com.ghostnotes.ui.render.PhotoMath
import com.ghostnotes.ui.render.StickerCatalog
import com.ghostnotes.ui.render.hex
import com.ghostnotes.ui.render.parseHexColor
import com.ghostnotes.ui.render.resized
import com.ghostnotes.ui.render.toArgbLong
import com.ghostnotes.ui.render.toColor
import com.ghostnotes.shared.domain.model.GhostObjectType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RenderMathTest {
    @Test
    fun coloursRoundTripThroughStorage() {
        val c = Color(0x80, 0x40, 0x20, 0xCC)
        assertEquals(c, c.toArgbLong().toColor())
        assertEquals(0xFF8EB89D, Color(0xFF8EB89D).toArgbLong())
        assertEquals("#8EB89D", Color(0xFF8EB89D).hex())
        assertEquals(Color(0xFFAABBCC), parseHexColor("#abc"))
        assertEquals(Color(0x80112233), parseHexColor("80112233"))
        assertNull(parseHexColor("#12345"))
    }

    @Test
    fun photoGeometry() {
        assertEquals(androidx.compose.ui.geometry.Size(480f, 640f), PhotoMath.rotatedSize(640, 480, 1))
        assertEquals(androidx.compose.ui.geometry.Size(640f, 480f), PhotoMath.rotatedSize(640, 480, 2))
        val crop = PhotoMath.cropSize(1000, 500, PhotoEdit(cropLeft = 0.25f, cropRight = 0.75f))
        assertEquals(500f, crop.width); assertEquals(500f, crop.height)
        assertEquals(1f, PhotoMath.coverScale(0f, 300f, 200f))
        assertTrue(PhotoMath.coverScale(30f, 300f, 200f) > 1.2f)
        // A neutral edit is detected so no colour filter is applied at all.
        assertTrue(PhotoMath.isNeutral(PhotoEdit()))
        val m = PhotoMath.colorMatrix(PhotoEdit(brightness = 0.5f)).values
        assertTrue(abs(m[4] - 48f) < 0.01f) // brightness shifts the red offset
    }

    @Test
    fun canvasResizeScalesAndCentresContent() {
        val doc = DrawingDocument(width = 1000, height = 1000, layers = listOf(DrawingLayer("a", "a", ops = listOf(
            DrawOp.Shape("s", ShapeKind.RECTANGLE, 0f, 0f, 1000f, 1000f, 0xFFFFFFFF, 10f),
            DrawOp.Stroke("t", BrushKind.PEN, 0xFFFFFFFF, 10f, 1f, listOf(500f, 500f, 1f)),
        ))))
        val scaled = doc.resized(500, 1000, scaleContent = true)
        val shape = scaled.layers[0].ops[0] as DrawOp.Shape
        assertEquals(0f, shape.x1); assertEquals(500f, shape.x2); assertEquals(250f, shape.y1); assertEquals(5f, shape.strokeWidth)
        val kept = doc.resized(2000, 2000, scaleContent = false)
        assertEquals(listOf(1000f, 1000f, 1f), (kept.layers[0].ops[1] as DrawOp.Stroke).points)
        // Sizes are clamped to the supported range.
        assertEquals(DrawingDocument.MAX_DIMENSION, doc.resized(99_999, 10, true).width)
        assertEquals(DrawingDocument.MIN_DIMENSION, doc.resized(99_999, 10, true).height)
    }

    @Test
    fun catalogueAndRegistryAreConsistent() {
        assertEquals(StickerCatalog.all.size, StickerCatalog.all.map { it.id }.toSet().size, "sticker ids are unique")
        assertTrue(StickerCatalog.all.size >= 30)
        assertEquals(NoteThemes.all.size, NoteThemes.all.map { it.id }.toSet().size)
        // Every creatable type has a studio.
        GhostObjectType.entries.filter { it != GhostObjectType.UNKNOWN }.forEach { assertTrue(StudioRegistry.canEdit(it), "$it has a studio") }
    }
}
