package com.ghostnotes.shared.domain

import com.ghostnotes.shared.data.GhostJson
import com.ghostnotes.shared.data.decodeContent
import com.ghostnotes.shared.data.decodeStyle
import com.ghostnotes.shared.data.encodeContent
import com.ghostnotes.shared.data.encodeStyle
import com.ghostnotes.shared.domain.creative.FloodFill
import com.ghostnotes.shared.domain.creative.PrimitiveMeshes
import com.ghostnotes.shared.domain.creative.RichTextEditing
import com.ghostnotes.shared.domain.creative.Waveform
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.BrushKind
import com.ghostnotes.shared.domain.model.DrawOp
import com.ghostnotes.shared.domain.model.Drawing
import com.ghostnotes.shared.domain.model.DrawingDocument
import com.ghostnotes.shared.domain.model.DrawingLayer
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.Handwriting
import com.ghostnotes.shared.domain.model.MaterialKind
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.PaperStyle
import com.ghostnotes.shared.domain.model.Photo
import com.ghostnotes.shared.domain.model.PhotoEdit
import com.ghostnotes.shared.domain.model.PhotoFrame
import com.ghostnotes.shared.domain.model.PrimitiveShape
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.model.ShadowStyle
import com.ghostnotes.shared.domain.model.ShapeKind
import com.ghostnotes.shared.domain.model.SpanType
import com.ghostnotes.shared.domain.model.Sticker
import com.ghostnotes.shared.domain.model.TextNoteStyle
import com.ghostnotes.shared.domain.model.TextSpan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RichTextEditingTest {
    private fun bold(s: Int, e: Int) = TextSpan(s, e, SpanType.BOLD)

    @Test
    fun typingAtTheEndOfARunContinuesIt() {
        val spans = RichTextEditing.adjustForEdit("Hello", "Hello!", listOf(bold(0, 5)))
        assertEquals(listOf(bold(0, 6)), spans)
    }

    @Test
    fun typingBeforeARunDoesNotJoinIt() {
        val spans = RichTextEditing.adjustForEdit("Hello", "Oh Hello", listOf(bold(0, 5)))
        assertEquals(listOf(bold(3, 8)), spans)
    }

    @Test
    fun typingInsideARunGrowsIt() {
        assertEquals(listOf(bold(0, 6)), RichTextEditing.adjustForEdit("Hello", "Helxlo", listOf(bold(0, 5))))
    }

    @Test
    fun deletingShrinksAndRemovesRuns() {
        // "Hello world", bold "world" (6..11). Delete "lo wo" (3..8).
        assertEquals(listOf(bold(3, 6)), RichTextEditing.adjustForEdit("Hello world", "Helrld", listOf(bold(6, 11))))
        // Deleting a whole run removes it.
        assertEquals(emptyList(), RichTextEditing.adjustForEdit("ab XY cd", "ab  cd", listOf(bold(3, 5))))
    }

    @Test
    fun spansAfterAnEditShift() {
        val spans = RichTextEditing.adjustForEdit("one two", "one, two", listOf(TextSpan(4, 7, SpanType.ITALIC)))
        assertEquals(listOf(TextSpan(5, 8, SpanType.ITALIC)), spans)
    }

    @Test
    fun toggleTurnsOnThenOffAndSplits() {
        val on = RichTextEditing.toggle(emptyList(), SpanType.BOLD, 0, 10, 10)
        assertEquals(listOf(bold(0, 10)), on)
        assertTrue(RichTextEditing.isActive(on, SpanType.BOLD, 2, 5))
        val split = RichTextEditing.toggle(on, SpanType.BOLD, 3, 6, 10)
        assertEquals(listOf(bold(0, 3), bold(6, 10)), split)
        assertFalse(RichTextEditing.isActive(split, SpanType.BOLD, 2, 7))
        // Partially covered selection → toggling turns it fully on, merging.
        assertEquals(listOf(bold(0, 10)), RichTextEditing.toggle(split, SpanType.BOLD, 2, 8, 10))
    }

    @Test
    fun collapsedCursorReportsTheCharacterBefore() {
        val spans = listOf(bold(0, 3))
        assertTrue(RichTextEditing.isActive(spans, SpanType.BOLD, 3, 3))
        assertFalse(RichTextEditing.isActive(spans, SpanType.BOLD, 0, 0))
        assertFalse(RichTextEditing.isActive(spans, SpanType.BOLD, 4, 4))
    }

    @Test
    fun valuedSpansReplaceEachOther() {
        val red = 0xFFFF0000; val blue = 0xFF0000FF
        val a = RichTextEditing.apply(emptyList(), SpanType.COLOR, red, 0, 10, 10)
        val b = RichTextEditing.apply(a, SpanType.COLOR, blue, 4, 6, 10)
        assertEquals(listOf(TextSpan(0, 4, SpanType.COLOR, red), TextSpan(4, 6, SpanType.COLOR, blue), TextSpan(6, 10, SpanType.COLOR, red)), b)
        assertEquals(blue, RichTextEditing.valueAt(b, SpanType.COLOR, 4, 5))
    }

    @Test
    fun pendingFormatsApplyToInsertedText() {
        val added = RichTextEditing.adjustForEdit("ab", "abc", emptyList(), mapOf(SpanType.ITALIC to 0L))
        assertEquals(listOf(TextSpan(2, 3, SpanType.ITALIC)), added)
        // Turning bold off at the end of a bold run: the new character is not bold.
        val removed = RichTextEditing.adjustForEdit("ab", "abc", listOf(bold(0, 2)), mapOf(SpanType.BOLD to null))
        assertEquals(listOf(bold(0, 2)), removed)
    }

    @Test
    fun normalizeClampsAndMerges() {
        val n = RichTextEditing.normalize(listOf(bold(0, 3), bold(3, 6), bold(8, 50), TextSpan(2, 2, SpanType.ITALIC)), 10)
        assertEquals(listOf(bold(0, 6), bold(8, 10)), n)
    }

    @Test
    fun clearAllRemovesEveryFormatInRange() {
        val spans = listOf(bold(0, 10), TextSpan(0, 10, SpanType.UNDERLINE))
        val cleared = RichTextEditing.clearAll(spans, 2, 8, 10)
        assertEquals(4, cleared.size)
        assertFalse(RichTextEditing.isActive(cleared, SpanType.UNDERLINE, 3, 4))
    }
}

class FloodFillTest {
    private val W = 0xFFFFFFFF.toInt()
    private val K = 0xFF000000.toInt()

    @Test
    fun fillStopsAtWalls() {
        // 5×5 white with a black vertical wall at x = 2.
        val px = IntArray(25) { i -> if (i % 5 == 2) K else W }
        val spans = FloodFill.spans(px, 5, 5, 0, 0, 0)
        val count = spans.toList().chunked(3).sumOf { it[2] - it[1] + 1 }
        assertEquals(10, count) // columns 0 and 1 of 5 rows
        assertTrue(spans.toList().chunked(3).all { it[2] <= 1 })
    }

    @Test
    fun fillReachesAroundCorners() {
        // A U shape: wall row at y = 2 from x = 0..3; the fill must flow around through x = 4.
        val px = IntArray(25) { i -> if (i / 5 == 2 && i % 5 < 4) K else W }
        val spans = FloodFill.spans(px, 5, 5, 0, 0, 0)
        assertEquals(21, spans.toList().chunked(3).sumOf { it[2] - it[1] + 1 })
    }

    @Test
    fun toleranceIncludesSimilarColours() {
        val px = intArrayOf(0xFFFFFFFF.toInt(), 0xFFF0F0F0.toInt(), 0xFF000000.toInt())
        assertEquals(1, FloodFill.spans(px, 3, 1, 0, 0, 0).toList().chunked(3).sumOf { it[2] - it[1] + 1 })
        assertEquals(2, FloodFill.spans(px, 3, 1, 0, 0, 32).toList().chunked(3).sumOf { it[2] - it[1] + 1 })
    }

    @Test
    fun outOfBoundsSeedFillsNothing() {
        assertEquals(0, FloodFill.spans(IntArray(4), 2, 2, 5, 5, 0).size)
    }
}

class WaveformAndMeshTest {
    @Test
    fun downsampleTakesPeaksAndNormalises() {
        val bars = Waveform.downsample(listOf(0.1f, 0.5f, 0.2f, 0.25f), 2)
        assertEquals(listOf(1f, 0.5f), bars)
        assertEquals(emptyList(), Waveform.downsample(emptyList(), 10))
        assertEquals(3, Waveform.downsample(listOf(0.1f, 0.2f, 0.3f), 50).size)
    }

    @Test
    fun sliceFollowsTheTrim() {
        val wf = List(100) { it / 100f }
        val s = Waveform.slice(wf, 10_000, 2_500, 5_000)
        assertEquals(25, s.size)
        assertEquals(0.25f, s.first())
    }

    @Test
    fun durationsFormat() {
        assertEquals("0:00.0", Waveform.formatDuration(0))
        assertEquals("1:05.3", Waveform.formatDuration(65_340))
    }

    @Test
    fun everyPrimitiveIsAValidMeshInsideTheUnitCube() {
        for (shape in PrimitiveShape.entries) {
            val m = PrimitiveMeshes.build(shape)
            assertTrue(m.triangleCount > 0, "$shape has triangles")
            assertTrue(m.triangles.all { it in 0 until m.vertexCount }, "$shape indices are valid")
            assertTrue(m.vertices.all { it >= -0.5001f && it <= 0.5001f }, "$shape fits the unit cube")
        }
    }
}

class Phase2ContentTest {
    private val doc = DrawingDocument(
        width = 800, height = 600, background = 0, paper = PaperStyle.GRID,
        layers = listOf(
            DrawingLayer("a", "Ink", ops = listOf(
                DrawOp.Stroke("s1", BrushKind.FOUNTAIN, 0xFF112233, 6f, 0.8f, listOf(1f, 2f, 0.5f, 3f, 4f, 1f)),
                DrawOp.Shape("sh", ShapeKind.STAR, 10f, 10f, 90f, 90f, 0xFFFFFFFF, 2f, 0xFF00FF00),
                DrawOp.Fill("f", 40f, 40f, 0xFFFF0000, 20),
            )),
            DrawingLayer("b", "Photo", visible = false, opacity = 0.5f, ops = listOf(DrawOp.Image("i", "key1", 100f, 100f, 50f, 40f, 15f))),
        ),
    )

    @Test
    fun drawingDocumentsRoundTrip() {
        val json = GhostJson.encodeToString(DrawingDocument.serializer(), doc)
        assertEquals(doc, GhostJson.decodeFromString(DrawingDocument.serializer(), json))
        assertEquals(setOf("key1"), doc.imageKeys)
        assertEquals(4, doc.opCount)
    }

    @Test
    fun everyContentTypeRoundTripsAndKeepsItsStoredName() {
        val contents: List<Pair<GhostContent, String>> = listOf(
            RichText("Hi", listOf(TextSpan(0, 2, SpanType.BOLD)), TextNoteStyle(width = 400f, height = 200f)) to "rich_text",
            Handwriting("d", "r", 1080, 1350, 12) to "handwriting",
            Drawing("d", "r", 800, 600, 2, mapOf("key1" to "img")) to "drawing",
            Photo("o", "r", 4000, 3000, PhotoEdit(quarterTurns = 1, frame = PhotoFrame.POLAROID), "Tea stall") to "photo",
            Audio("a", "audio/mp4", 5_000, 500, 4_000, listOf(0.1f, 0.9f)) to "audio",
            Sticker("ribbon", label = "Here") to "sticker",
            Model3D(PrimitiveShape.TORUS, material = MaterialKind.GLASS) to "model3d",
        )
        for ((c, kind) in contents) {
            val json = encodeContent(c)
            assertTrue(json.contains("\"kind\":\"$kind\""), "stored kind for $kind")
            assertEquals(c, decodeContent(json))
        }
    }

    @Test
    fun mediaIdsAndRemapping() {
        val d = Drawing("new:doc", "new:render", 1, 1, 1, mapOf("k" to "new:img-k"))
        assertEquals(setOf("new:doc", "new:render", "new:img-k"), d.mediaIds)
        val r = d.remapMedia(mapOf("new:doc" to "A", "new:render" to "B", "new:img-k" to "C")) as Drawing
        assertEquals(setOf("A", "B", "C"), r.mediaIds)
        assertEquals(mapOf("k" to "C"), r.images)
        assertEquals(emptySet(), RichText("x").mediaIds)
        assertEquals(setOf("x"), (Audio("a", "m", 10).remapMedia(mapOf("a" to "x")) as Audio).mediaIds)
    }

    @Test
    fun stylesSanitiseAndSurviveBadData() {
        val s = ObjectStyle(opacity = 0f, cornerRadius = 500f, borderWidth = -1f, glowIntensity = Float.NaN).sanitized()
        assertEquals(ObjectStyle.MIN_OPACITY, s.opacity)
        assertEquals(ObjectStyle.MAX_CORNER, s.cornerRadius)
        assertEquals(0f, s.borderWidth)
        assertEquals(0.5f, s.glowIntensity)
        val styled = ObjectStyle(shadow = ShadowStyle.STRONG, glowColor = 0xFF8EB89D)
        assertEquals(styled, decodeStyle(encodeStyle(styled)))
        assertEquals(ObjectStyle(), decodeStyle("{}"))
        assertEquals(ObjectStyle(), decodeStyle("garbage"))
        assertEquals(ObjectStyle(), decodeStyle(null))
    }

    @Test
    fun photoEditsSanitise() {
        val e = PhotoEdit(cropLeft = 0.9f, cropRight = 0.91f, quarterTurns = -1, zoom = 10f, straightenDeg = 90f).sanitized()
        assertEquals(0f, e.cropLeft); assertEquals(1f, e.cropRight) // too small a crop resets
        assertEquals(3, e.quarterTurns)
        assertEquals(4f, e.zoom)
        assertEquals(45f, e.straightenDeg)
    }
}
