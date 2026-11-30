package com.ghostnotes.ui.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Ghost Notes' own line icons (24×24, 1.75 stroke). They are drawn in white and tinted by
 * `Icon`, so they follow the theme like the Material icons do.
 */
object GhostIcons {
    private fun icon(name: String, block: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = block,
            )
        }.build()

    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
        moveTo(cx - r, cy)
        arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = cx + r, y1 = cy)
        arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = cx - r, y1 = cy)
        close()
    }

    /** Explore: radar sweep. */
    val Explore: ImageVector by lazy {
        icon("Explore") {
            circle(12f, 12f, 9f)
            circle(12f, 12f, 4.5f)
            moveTo(12f, 12f); lineTo(18.4f, 5.6f)
            moveTo(16.5f, 15.2f); lineTo(16.6f, 15.3f)
        }
    }

    /** Map: folded map. */
    val Map: ImageVector by lazy {
        icon("Map") {
            moveTo(3f, 6.5f); lineTo(9f, 4f); lineTo(15f, 6.5f); lineTo(21f, 4f); lineTo(21f, 17.5f)
            lineTo(15f, 20f); lineTo(9f, 17.5f); lineTo(3f, 20f); close()
            moveTo(9f, 4f); lineTo(9f, 17.5f)
            moveTo(15f, 6.5f); lineTo(15f, 20f)
        }
    }

    /** Create: plus inside a soft square. */
    val Create: ImageVector by lazy {
        icon("Create") {
            moveTo(7f, 3.5f); lineTo(17f, 3.5f)
            arcTo(3.5f, 3.5f, 0f, false, true, 20.5f, 7f); lineTo(20.5f, 17f)
            arcTo(3.5f, 3.5f, 0f, false, true, 17f, 20.5f); lineTo(7f, 20.5f)
            arcTo(3.5f, 3.5f, 0f, false, true, 3.5f, 17f); lineTo(3.5f, 7f)
            arcTo(3.5f, 3.5f, 0f, false, true, 7f, 3.5f); close()
            moveTo(12f, 8f); lineTo(12f, 16f)
            moveTo(8f, 12f); lineTo(16f, 12f)
        }
    }

    /** Library: stacked layers. */
    val Library: ImageVector by lazy {
        icon("Library") {
            moveTo(12f, 3.5f); lineTo(21f, 8f); lineTo(12f, 12.5f); lineTo(3f, 8f); close()
            moveTo(3f, 12f); lineTo(12f, 16.5f); lineTo(21f, 12f)
            moveTo(3f, 16f); lineTo(12f, 20.5f); lineTo(21f, 16f)
        }
    }

    /** Settings: sliders. */
    val Settings: ImageVector by lazy {
        icon("Settings") {
            moveTo(4f, 7f); lineTo(20f, 7f)
            moveTo(4f, 12f); lineTo(20f, 12f)
            moveTo(4f, 17f); lineTo(20f, 17f)
            circle(9f, 7f, 2f)
            circle(15f, 12f, 2f)
            circle(7f, 17f, 2f)
        }
    }

    /** The Ghost Notes mark: a ghost outline with a location dot. */
    val Ghost: ImageVector by lazy {
        icon("Ghost") {
            moveTo(5f, 20.5f); lineTo(5f, 10f)
            arcTo(7f, 7f, 0f, false, true, 19f, 10f); lineTo(19f, 20.5f)
            lineTo(16.7f, 18.8f); lineTo(14.3f, 20.5f); lineTo(12f, 18.8f); lineTo(9.7f, 20.5f); lineTo(7.3f, 18.8f); close()
            moveTo(9.5f, 10.5f); lineTo(9.5f, 10.6f)
            moveTo(14.5f, 10.5f); lineTo(14.5f, 10.6f)
        }
    }

    val Location: ImageVector by lazy {
        icon("Location") {
            moveTo(12f, 21f)
            curveTo(12f, 21f, 5f, 14.5f, 5f, 9.5f)
            arcTo(7f, 7f, 0f, false, true, 19f, 9.5f)
            curveTo(19f, 14.5f, 12f, 21f, 12f, 21f); close()
            circle(12f, 9.5f, 2.5f)
        }
    }

    val Camera: ImageVector by lazy {
        icon("Camera") {
            moveTo(4f, 7.5f); lineTo(7.5f, 7.5f); lineTo(9f, 5f); lineTo(15f, 5f); lineTo(16.5f, 7.5f); lineTo(20f, 7.5f)
            lineTo(20f, 19f); lineTo(4f, 19f); close()
            circle(12f, 13f, 3.5f)
        }
    }

    val Microphone: ImageVector by lazy {
        icon("Microphone") {
            moveTo(9f, 6f); arcTo(3f, 3f, 0f, false, true, 15f, 6f); lineTo(15f, 11f)
            arcTo(3f, 3f, 0f, false, true, 9f, 11f); close()
            moveTo(5.5f, 11f); arcTo(6.5f, 6.5f, 0f, false, false, 18.5f, 11f)
            moveTo(12f, 17.5f); lineTo(12f, 21f)
        }
    }

    val Text: ImageVector by lazy {
        icon("Text") {
            moveTo(5f, 6f); lineTo(19f, 6f)
            moveTo(12f, 6f); lineTo(12f, 19f)
            moveTo(9f, 19f); lineTo(15f, 19f)
        }
    }

    val Handwriting: ImageVector by lazy {
        icon("Handwriting") {
            moveTo(3.5f, 17f)
            curveTo(6f, 10f, 8f, 9f, 9f, 13f)
            curveTo(10f, 17f, 12f, 15f, 13.5f, 11.5f)
            curveTo(15f, 8f, 17f, 10f, 17f, 13f)
            curveTo(17f, 15f, 19f, 15f, 20.5f, 13.5f)
            moveTo(3.5f, 20.5f); lineTo(20.5f, 20.5f)
        }
    }

    val Drawing: ImageVector by lazy {
        icon("Drawing") {
            moveTo(15.5f, 4.5f); lineTo(19.5f, 8.5f); lineTo(9f, 19f); lineTo(4.5f, 19.5f); lineTo(5f, 15f); close()
            moveTo(13.5f, 6.5f); lineTo(17.5f, 10.5f)
        }
    }

    val Photo: ImageVector by lazy {
        icon("Photo") {
            moveTo(4f, 5f); lineTo(20f, 5f); lineTo(20f, 19f); lineTo(4f, 19f); close()
            moveTo(4f, 16f); lineTo(9f, 11f); lineTo(13f, 15f); lineTo(15.5f, 12.5f); lineTo(20f, 17f)
            circle(15.5f, 8.5f, 1.3f)
        }
    }

    val Audio: ImageVector by lazy {
        icon("Audio") {
            moveTo(4f, 10f); lineTo(4f, 14f)
            moveTo(8f, 7f); lineTo(8f, 17f)
            moveTo(12f, 4f); lineTo(12f, 20f)
            moveTo(16f, 8f); lineTo(16f, 16f)
            moveTo(20f, 10.5f); lineTo(20f, 13.5f)
        }
    }

    val Sticker: ImageVector by lazy {
        icon("Sticker") {
            moveTo(20f, 12f); arcTo(8f, 8f, 0f, true, true, 12f, 4f); lineTo(20f, 12f); close()
            moveTo(12f, 4f); lineTo(12f, 9f); arcTo(3f, 3f, 0f, false, false, 15f, 12f); lineTo(20f, 12f)
        }
    }

    val Cube: ImageVector by lazy {
        icon("Cube") {
            moveTo(12f, 3f); lineTo(20f, 7.5f); lineTo(20f, 16.5f); lineTo(12f, 21f); lineTo(4f, 16.5f); lineTo(4f, 7.5f); close()
            moveTo(4f, 7.5f); lineTo(12f, 12f); lineTo(20f, 7.5f)
            moveTo(12f, 12f); lineTo(12f, 21f)
        }
    }

    val Shield: ImageVector by lazy {
        icon("Shield") {
            moveTo(12f, 3f); lineTo(19.5f, 6f); lineTo(19.5f, 11.5f)
            curveTo(19.5f, 16f, 16.5f, 19.5f, 12f, 21f)
            curveTo(7.5f, 19.5f, 4.5f, 16f, 4.5f, 11.5f); lineTo(4.5f, 6f); close()
        }
    }

    val Pulse: ImageVector by lazy {
        icon("Pulse") {
            moveTo(3f, 12f); lineTo(7f, 12f); lineTo(9.5f, 6f); lineTo(14f, 18f); lineTo(16.5f, 12f); lineTo(21f, 12f)
        }
    }

    val Info: ImageVector by lazy {
        icon("Info") {
            circle(12f, 12f, 9f)
            moveTo(12f, 11f); lineTo(12f, 16.5f)
            moveTo(12f, 7.6f); lineTo(12f, 7.7f)
        }
    }

    val ChevronRight: ImageVector by lazy { icon("ChevronRight") { moveTo(9.5f, 6f); lineTo(15.5f, 12f); lineTo(9.5f, 18f) } }
    val Back: ImageVector by lazy { icon("Back") { moveTo(14.5f, 6f); lineTo(8.5f, 12f); lineTo(14.5f, 18f) } }
    val Close: ImageVector by lazy { icon("Close") { moveTo(6f, 6f); lineTo(18f, 18f); moveTo(18f, 6f); lineTo(6f, 18f) } }
    val Check: ImageVector by lazy { icon("Check") { moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7f) } }
    val Refresh: ImageVector by lazy {
        icon("Refresh") {
            moveTo(19.5f, 12f); arcTo(7.5f, 7.5f, 0f, true, true, 17.3f, 6.7f)
            moveTo(19.5f, 3.5f); lineTo(19.5f, 7.5f); lineTo(15.5f, 7.5f)
        }
    }
    val Trash: ImageVector by lazy {
        icon("Trash") {
            moveTo(4.5f, 6.5f); lineTo(19.5f, 6.5f)
            moveTo(9.5f, 6.5f); lineTo(9.5f, 4f); lineTo(14.5f, 4f); lineTo(14.5f, 6.5f)
            moveTo(6.5f, 6.5f); lineTo(7.5f, 20f); lineTo(16.5f, 20f); lineTo(17.5f, 6.5f)
        }
    }
    val Lock: ImageVector by lazy {
        icon("Lock") {
            moveTo(5.5f, 11f); lineTo(18.5f, 11f); lineTo(18.5f, 20f); lineTo(5.5f, 20f); close()
            moveTo(8.5f, 11f); lineTo(8.5f, 8f); arcTo(3.5f, 3.5f, 0f, false, true, 15.5f, 8f); lineTo(15.5f, 11f)
        }
    }

    // ── Phase 2: creation studio
    val Undo: ImageVector by lazy { icon("Undo") { moveTo(8.5f, 5f); lineTo(4.5f, 9f); lineTo(8.5f, 13f); moveTo(4.5f, 9f); lineTo(14f, 9f); arcTo(5f, 5f, 0f, false, true, 14f, 19f); lineTo(10f, 19f) } }
    val Redo: ImageVector by lazy { icon("Redo") { moveTo(15.5f, 5f); lineTo(19.5f, 9f); lineTo(15.5f, 13f); moveTo(19.5f, 9f); lineTo(10f, 9f); arcTo(5f, 5f, 0f, false, false, 10f, 19f); lineTo(14f, 19f) } }
    val Plus: ImageVector by lazy { icon("Plus") { moveTo(12f, 5f); lineTo(12f, 19f); moveTo(5f, 12f); lineTo(19f, 12f) } }
    val Play: ImageVector by lazy { icon("Play") { moveTo(8f, 5.5f); lineTo(18.5f, 12f); lineTo(8f, 18.5f); close() } }
    val Pause: ImageVector by lazy { icon("Pause") { moveTo(8.5f, 5.5f); lineTo(8.5f, 18.5f); moveTo(15.5f, 5.5f); lineTo(15.5f, 18.5f) } }
    val Stop: ImageVector by lazy { icon("Stop") { moveTo(6.5f, 6.5f); lineTo(17.5f, 6.5f); lineTo(17.5f, 17.5f); lineTo(6.5f, 17.5f); close() } }
    val Record: ImageVector by lazy { icon("Record") { circle(12f, 12f, 6.5f); circle(12f, 12f, 2.5f) } }
    val Eye: ImageVector by lazy { icon("Eye") { moveTo(2.5f, 12f); quadTo(12f, 3f, 21.5f, 12f); quadTo(12f, 21f, 2.5f, 12f); close(); circle(12f, 12f, 3f) } }
    val EyeOff: ImageVector by lazy { icon("EyeOff") { moveTo(2.5f, 12f); quadTo(12f, 3f, 21.5f, 12f); quadTo(12f, 21f, 2.5f, 12f); close(); moveTo(4f, 20f); lineTo(20f, 4f) } }
    val Layers: ImageVector by lazy { icon("Layers") { moveTo(12f, 3.5f); lineTo(21f, 8.5f); lineTo(12f, 13.5f); lineTo(3f, 8.5f); close(); moveTo(3f, 12.5f); lineTo(12f, 17.5f); lineTo(21f, 12.5f); moveTo(3f, 16f); lineTo(12f, 21f); lineTo(21f, 16f) } }
    val Copy: ImageVector by lazy { icon("Copy") { moveTo(8.5f, 8.5f); lineTo(19.5f, 8.5f); lineTo(19.5f, 19.5f); lineTo(8.5f, 19.5f); close(); moveTo(15.5f, 8.5f); lineTo(15.5f, 4.5f); lineTo(4.5f, 4.5f); lineTo(4.5f, 15.5f); lineTo(8.5f, 15.5f) } }
    val Edit: ImageVector by lazy { icon("Edit") { moveTo(4.5f, 19.5f); lineTo(5.5f, 15f); lineTo(16f, 4.5f); lineTo(19.5f, 8f); lineTo(9f, 18.5f); close(); moveTo(13.5f, 7f); lineTo(17f, 10.5f) } }
    val Move: ImageVector by lazy { icon("Move") { moveTo(12f, 3f); lineTo(12f, 21f); moveTo(3f, 12f); lineTo(21f, 12f); moveTo(9f, 6f); lineTo(12f, 3f); lineTo(15f, 6f); moveTo(9f, 18f); lineTo(12f, 21f); lineTo(15f, 18f); moveTo(6f, 9f); lineTo(3f, 12f); lineTo(6f, 15f); moveTo(18f, 9f); lineTo(21f, 12f); lineTo(18f, 15f) } }
    val Export: ImageVector by lazy { icon("Export") { moveTo(12f, 15f); lineTo(12f, 3.5f); moveTo(7.5f, 8f); lineTo(12f, 3.5f); lineTo(16.5f, 8f); moveTo(5f, 13f); lineTo(5f, 20f); lineTo(19f, 20f); lineTo(19f, 13f) } }
    val Image: ImageVector by lazy { icon("Image") { moveTo(3.5f, 5f); lineTo(20.5f, 5f); lineTo(20.5f, 19f); lineTo(3.5f, 19f); close(); moveTo(3.5f, 16f); lineTo(9f, 11f); lineTo(13f, 15f); lineTo(16f, 12.5f); lineTo(20.5f, 16.5f); circle(15.5f, 8.8f, 1.4f) } }
    val Brush: ImageVector by lazy { icon("Brush") { moveTo(20f, 4f); lineTo(11f, 13f); moveTo(11f, 13f); quadTo(7f, 12f, 6f, 16f); quadTo(5.5f, 19f, 3.5f, 20f); quadTo(9f, 21f, 10.5f, 17.5f); quadTo(11.5f, 15f, 11f, 13f) } }
    val Eraser: ImageVector by lazy { icon("Eraser") { moveTo(9f, 20f); lineTo(4f, 15f); lineTo(14f, 5f); lineTo(20f, 11f); lineTo(11f, 20f); close(); moveTo(9f, 10f); lineTo(15f, 16f); moveTo(11f, 20f); lineTo(20f, 20f) } }
    val Shape: ImageVector by lazy { icon("Shape") { circle(8.5f, 8.5f, 4.5f); moveTo(11f, 11f); lineTo(20f, 11f); lineTo(20f, 20f); lineTo(11f, 20f); close() } }
    val Fill: ImageVector by lazy { icon("Fill") { moveTo(4f, 11f); lineTo(11f, 4f); lineTo(18f, 11f); lineTo(11f, 18f); close(); moveTo(4f, 11f); lineTo(18f, 11f); moveTo(19.5f, 14f); quadTo(21.5f, 17f, 19.5f, 19f); quadTo(17.5f, 17f, 19.5f, 14f) } }
    val Rotate: ImageVector by lazy { icon("Rotate") { moveTo(5f, 12f); arcTo(7f, 7f, 0f, true, true, 7.2f, 17f); moveTo(4f, 7.5f); lineTo(5f, 12f); lineTo(9.5f, 11f) } }
    val Crop: ImageVector by lazy { icon("Crop") { moveTo(6.5f, 3f); lineTo(6.5f, 17.5f); lineTo(21f, 17.5f); moveTo(3f, 6.5f); lineTo(17.5f, 6.5f); lineTo(17.5f, 21f) } }
    val Resize: ImageVector by lazy { icon("Resize") { moveTo(4f, 9f); lineTo(4f, 4f); lineTo(9f, 4f); moveTo(4f, 4f); lineTo(10f, 10f); moveTo(20f, 15f); lineTo(20f, 20f); lineTo(15f, 20f); moveTo(20f, 20f); lineTo(14f, 14f) } }
    /** Torch / flash: a lightning bolt. */
    val Flash: ImageVector by lazy { icon("Flash") { moveTo(13f, 3f); lineTo(6f, 13.5f); lineTo(11f, 13.5f); lineTo(10f, 21f); lineTo(18f, 10f); lineTo(12.5f, 10f); close() } }
    /** Snapshot: a shutter ring. */
    val Shutter: ImageVector by lazy { icon("Shutter") { circle(12f, 12f, 8.5f); circle(12f, 12f, 4f) } }
    /** Collapse / expand: chevrons up and down. */
    val ChevronUp: ImageVector by lazy { icon("ChevronUp") { moveTo(6f, 14.5f); lineTo(12f, 8.5f); lineTo(18f, 14.5f) } }
    val ChevronDown: ImageVector by lazy { icon("ChevronDown") { moveTo(6f, 9.5f); lineTo(12f, 15.5f); lineTo(18f, 9.5f) } }
    val Hand: ImageVector by lazy { icon("Hand") { moveTo(8f, 13f); lineTo(8f, 5.5f); arcTo(1.5f, 1.5f, 0f, false, true, 11f, 5.5f); lineTo(11f, 11f); lineTo(11f, 4f); arcTo(1.5f, 1.5f, 0f, false, true, 14f, 4f); lineTo(14f, 11f); lineTo(14f, 5.5f); arcTo(1.5f, 1.5f, 0f, false, true, 17f, 5.5f); lineTo(17f, 14f); quadTo(17f, 20.5f, 11.5f, 20.5f); quadTo(8f, 20.5f, 5.5f, 16f); lineTo(4.5f, 13.5f); arcTo(1.4f, 1.4f, 0f, false, true, 7f, 12.5f); lineTo(8f, 14f) } }

    // Phase 5: map and places.
    val Search: ImageVector by lazy { icon("Search") { circle(10.5f, 10.5f, 6f); moveTo(15f, 15f); lineTo(20f, 20f) } }
    val Filter: ImageVector by lazy { icon("Filter") { moveTo(4f, 6f); lineTo(20f, 6f); moveTo(7f, 12f); lineTo(17f, 12f); moveTo(10f, 18f); lineTo(14f, 18f) } }
    val Minus: ImageVector by lazy { icon("Minus") { moveTo(5f, 12f); lineTo(19f, 12f) } }
    val MyLocation: ImageVector by lazy { icon("MyLocation") { circle(12f, 12f, 6.5f); circle(12f, 12f, 2f); moveTo(12f, 2.5f); lineTo(12f, 5.5f); moveTo(12f, 18.5f); lineTo(12f, 21.5f); moveTo(2.5f, 12f); lineTo(5.5f, 12f); moveTo(18.5f, 12f); lineTo(21.5f, 12f) } }
    val Pin: ImageVector by lazy { icon("Pin") { moveTo(12f, 21f); quadTo(5f, 14f, 5f, 9.5f); arcTo(7f, 7f, 0f, false, true, 19f, 9.5f); quadTo(19f, 14f, 12f, 21f); close(); circle(12f, 9.5f, 2.5f) } }
    val Navigate: ImageVector by lazy { icon("Navigate") { moveTo(12f, 3f); lineTo(19f, 20f); lineTo(12f, 16f); lineTo(5f, 20f); close() } }
    val Download: ImageVector by lazy { icon("Download") { moveTo(12f, 4f); lineTo(12f, 15f); moveTo(7.5f, 10.5f); lineTo(12f, 15f); lineTo(16.5f, 10.5f); moveTo(5f, 19.5f); lineTo(19f, 19.5f) } }
    val History: ImageVector by lazy { icon("History") { moveTo(4.5f, 12f); arcTo(7.5f, 7.5f, 0f, true, true, 6.7f, 17.3f); moveTo(3f, 9.5f); lineTo(4.5f, 12f); lineTo(7f, 10.5f); moveTo(12f, 8f); lineTo(12f, 12.5f); lineTo(15f, 14f) } }
    val Collection: ImageVector by lazy { icon("Collection") { moveTo(4f, 8f); lineTo(20f, 8f); lineTo(20f, 20f); lineTo(4f, 20f); close(); moveTo(6f, 5f); lineTo(18f, 5f); moveTo(8f, 2.5f); lineTo(16f, 2.5f) } }
    val Star: ImageVector by lazy { icon("Star") { moveTo(12f, 3.5f); lineTo(14.6f, 9f); lineTo(20.5f, 9.6f); lineTo(16f, 13.6f); lineTo(17.3f, 19.5f); lineTo(12f, 16.5f); lineTo(6.7f, 19.5f); lineTo(8f, 13.6f); lineTo(3.5f, 9.6f); lineTo(9.4f, 9f); close() } }
    val Home: ImageVector by lazy { icon("Home") { moveTo(3.5f, 11f); lineTo(12f, 4f); lineTo(20.5f, 11f); moveTo(6f, 9.5f); lineTo(6f, 20f); lineTo(18f, 20f); lineTo(18f, 9.5f); moveTo(10f, 20f); lineTo(10f, 14f); lineTo(14f, 14f); lineTo(14f, 20f) } }
    val Briefcase: ImageVector by lazy { icon("Briefcase") { moveTo(3.5f, 8f); lineTo(20.5f, 8f); lineTo(20.5f, 19f); lineTo(3.5f, 19f); close(); moveTo(9f, 8f); lineTo(9f, 5f); lineTo(15f, 5f); lineTo(15f, 8f); moveTo(3.5f, 13f); lineTo(20.5f, 13f) } }
    val Cup: ImageVector by lazy { icon("Cup") { moveTo(5f, 9f); lineTo(16f, 9f); lineTo(16f, 15f); quadTo(16f, 19.5f, 10.5f, 19.5f); quadTo(5f, 19.5f, 5f, 15f); close(); moveTo(16f, 10.5f); quadTo(20f, 10.5f, 20f, 13f); quadTo(20f, 15.5f, 16f, 15.5f); moveTo(8f, 3.5f); lineTo(8f, 6f); moveTo(12f, 3.5f); lineTo(12f, 6f) } }
    val Leaf: ImageVector by lazy { icon("Leaf") { moveTo(5f, 19f); quadTo(4f, 6f, 19f, 5f); quadTo(19f, 19f, 5f, 19f); close(); moveTo(5f, 19f); lineTo(13f, 11f) } }
    val Landmark: ImageVector by lazy { icon("Landmark") { moveTo(3.5f, 9f); lineTo(12f, 4f); lineTo(20.5f, 9f); close(); moveTo(6f, 11f); lineTo(6f, 17f); moveTo(10f, 11f); lineTo(10f, 17f); moveTo(14f, 11f); lineTo(14f, 17f); moveTo(18f, 11f); lineTo(18f, 17f); moveTo(3.5f, 20f); lineTo(20.5f, 20f) } }
    val Bag: ImageVector by lazy { icon("Bag") { moveTo(5f, 8f); lineTo(19f, 8f); lineTo(18f, 20f); lineTo(6f, 20f); close(); moveTo(9f, 10f); lineTo(9f, 6.5f); arcTo(3f, 3f, 0f, false, true, 15f, 6.5f); lineTo(15f, 10f) } }
    val Ball: ImageVector by lazy { icon("Ball") { circle(12f, 12f, 8.5f); moveTo(3.5f, 12f); lineTo(20.5f, 12f); moveTo(12f, 3.5f); quadTo(7f, 12f, 12f, 20.5f); moveTo(12f, 3.5f); quadTo(17f, 12f, 12f, 20.5f) } }
    val Bus: ImageVector by lazy { icon("Bus") { moveTo(6f, 4f); lineTo(18f, 4f); lineTo(18f, 18f); lineTo(6f, 18f); close(); moveTo(6f, 11f); lineTo(18f, 11f); moveTo(8f, 18f); lineTo(8f, 20.5f); moveTo(16f, 18f); lineTo(16f, 20.5f); moveTo(8.5f, 14.5f); lineTo(8.6f, 14.5f); moveTo(15.4f, 14.5f); lineTo(15.5f, 14.5f) } }
    val Suitcase: ImageVector by lazy { icon("Suitcase") { moveTo(5f, 7.5f); lineTo(19f, 7.5f); lineTo(19f, 19.5f); lineTo(5f, 19.5f); close(); moveTo(9.5f, 7.5f); lineTo(9.5f, 4.5f); lineTo(14.5f, 4.5f); lineTo(14.5f, 7.5f); moveTo(9f, 7.5f); lineTo(9f, 19.5f); moveTo(15f, 7.5f); lineTo(15f, 19.5f) } }
    val Wifi: ImageVector by lazy { icon("Wifi") { moveTo(3f, 9.5f); quadTo(12f, 2f, 21f, 9.5f); moveTo(6f, 13f); quadTo(12f, 8f, 18f, 13f); moveTo(9f, 16.5f); quadTo(12f, 14f, 15f, 16.5f); moveTo(12f, 19.5f); lineTo(12.1f, 19.5f) } }

    // Phase 6: library and organisation.
    val Folder: ImageVector by lazy { icon("Folder") { moveTo(3.5f, 6.5f); lineTo(9.5f, 6.5f); lineTo(11.5f, 8.5f); lineTo(20.5f, 8.5f); lineTo(20.5f, 18.5f); lineTo(3.5f, 18.5f); close() } }
    val Archive: ImageVector by lazy { icon("Archive") { moveTo(3.5f, 4.5f); lineTo(20.5f, 4.5f); lineTo(20.5f, 8.5f); lineTo(3.5f, 8.5f); close(); moveTo(5f, 8.5f); lineTo(5f, 19.5f); lineTo(19f, 19.5f); lineTo(19f, 8.5f); moveTo(10f, 12.5f); lineTo(14f, 12.5f) } }
    val Tag: ImageVector by lazy { icon("Tag") { moveTo(3.5f, 4.5f); lineTo(11f, 4.5f); lineTo(20f, 13.5f); lineTo(13f, 20.5f); lineTo(3.5f, 11f); close(); circle(8f, 9f, 1.4f) } }
    val Label: ImageVector by lazy { icon("Label") { moveTo(4f, 7f); lineTo(16f, 7f); lineTo(20.5f, 12f); lineTo(16f, 17f); lineTo(4f, 17f); close() } }
    val Grid: ImageVector by lazy { icon("Grid") { moveTo(4f, 4f); lineTo(10.5f, 4f); lineTo(10.5f, 10.5f); lineTo(4f, 10.5f); close(); moveTo(13.5f, 4f); lineTo(20f, 4f); lineTo(20f, 10.5f); lineTo(13.5f, 10.5f); close(); moveTo(4f, 13.5f); lineTo(10.5f, 13.5f); lineTo(10.5f, 20f); lineTo(4f, 20f); close(); moveTo(13.5f, 13.5f); lineTo(20f, 13.5f); lineTo(20f, 20f); lineTo(13.5f, 20f); close() } }
    val Rows: ImageVector by lazy { icon("Rows") { moveTo(4f, 6f); lineTo(20f, 6f); moveTo(4f, 12f); lineTo(20f, 12f); moveTo(4f, 18f); lineTo(20f, 18f) } }
    val Sort: ImageVector by lazy { icon("Sort") { moveTo(7f, 4f); lineTo(7f, 20f); moveTo(3.5f, 16.5f); lineTo(7f, 20f); lineTo(10.5f, 16.5f); moveTo(17f, 20f); lineTo(17f, 4f); moveTo(13.5f, 7.5f); lineTo(17f, 4f); lineTo(20.5f, 7.5f) } }
    val Select: ImageVector by lazy { icon("Select") { circle(12f, 12f, 8.5f); moveTo(8f, 12.3f); lineTo(10.8f, 15f); lineTo(16f, 9.5f) } }
    val Unselected: ImageVector by lazy { icon("Unselected") { circle(12f, 12f, 8.5f) } }

    // Phase 7 ------------------------------------------------------------------------------------------

    /** Time capsule: an hourglass. */
    val Hourglass: ImageVector by lazy {
        icon("Hourglass") {
            moveTo(6.5f, 3.5f); lineTo(17.5f, 3.5f)
            moveTo(6.5f, 20.5f); lineTo(17.5f, 20.5f)
            moveTo(7.5f, 3.5f); curveTo(7.5f, 8f, 16.5f, 8.5f, 16.5f, 12f); curveTo(16.5f, 15.5f, 7.5f, 16f, 7.5f, 20.5f)
            moveTo(16.5f, 3.5f); curveTo(16.5f, 8f, 7.5f, 8.5f, 7.5f, 12f); curveTo(7.5f, 15.5f, 16.5f, 16f, 16.5f, 20.5f)
            moveTo(10f, 18.5f); lineTo(14f, 18.5f)
        }
    }

    /** Time of day: a clock. */
    val Clock: ImageVector by lazy {
        icon("Clock") {
            circle(12f, 12f, 8.5f)
            moveTo(12f, 7.5f); lineTo(12f, 12f); lineTo(15f, 14f)
        }
    }

    /** Dates: a calendar page. */
    val Calendar: ImageVector by lazy {
        icon("Calendar") {
            moveTo(5.5f, 5.5f); lineTo(18.5f, 5.5f); lineTo(18.5f, 19.5f); lineTo(5.5f, 19.5f); close()
            moveTo(5.5f, 9.5f); lineTo(18.5f, 9.5f)
            moveTo(9f, 3.5f); lineTo(9f, 7f)
            moveTo(15f, 3.5f); lineTo(15f, 7f)
            moveTo(9f, 13.5f); lineTo(9.1f, 13.5f)
            moveTo(12f, 13.5f); lineTo(12.1f, 13.5f)
            moveTo(15f, 13.5f); lineTo(15.1f, 13.5f)
        }
    }

    /** Notifications: a bell. */
    val Bell: ImageVector by lazy {
        icon("Bell") {
            moveTo(6f, 16.5f); lineTo(6f, 11f); curveTo(6f, 7.5f, 8.7f, 5f, 12f, 5f); curveTo(15.3f, 5f, 18f, 7.5f, 18f, 11f); lineTo(18f, 16.5f)
            lineTo(19.5f, 18f); lineTo(4.5f, 18f); close()
            moveTo(10f, 20.5f); lineTo(14f, 20.5f)
        }
    }

    /** Password: a key. */
    val Key: ImageVector by lazy {
        icon("Key") {
            circle(8f, 15f, 4f)
            moveTo(10.8f, 12.2f); lineTo(19.5f, 3.5f)
            moveTo(16f, 7f); lineTo(18.5f, 9.5f)
            moveTo(18f, 5f); lineTo(20f, 7f)
        }
    }

    /** Memories: a small sparkle. */
    val Sparkle: ImageVector by lazy {
        icon("Sparkle") {
            moveTo(12f, 3.5f); curveTo(12.6f, 8.5f, 13.5f, 9.6f, 18.5f, 10.5f); curveTo(13.5f, 11.4f, 12.6f, 12.5f, 12f, 17.5f)
            curveTo(11.4f, 12.5f, 10.5f, 11.4f, 5.5f, 10.5f); curveTo(10.5f, 9.6f, 11.4f, 8.5f, 12f, 3.5f); close()
            moveTo(18f, 16f); lineTo(18f, 20f)
            moveTo(16f, 18f); lineTo(20f, 18f)
        }
    }

    // ───────────── Phase 8

    /** A trail: a winding path between two stops, ending at a flag. */
    val Trail: ImageVector by lazy {
        icon("Trail") {
            circle(5.5f, 18.5f, 2f)
            moveTo(7.5f, 18f); curveTo(12f, 17f, 6f, 11f, 11f, 10f); curveTo(14f, 9.5f, 15f, 12f, 17.5f, 11f)
            moveTo(17.5f, 11f); lineTo(17.5f, 3.5f); lineTo(21f, 5.2f); lineTo(17.5f, 7f)
        }
    }

    val Flag: ImageVector by lazy {
        icon("Flag") {
            moveTo(6f, 21f); lineTo(6f, 3.5f)
            moveTo(6f, 4f); lineTo(18f, 4f); lineTo(15.5f, 8f); lineTo(18f, 12f); lineTo(6f, 12f)
        }
    }

    /** A treasure chest. */
    val Treasure: ImageVector by lazy {
        icon("Treasure") {
            moveTo(3.5f, 10f); lineTo(20.5f, 10f); lineTo(20.5f, 19.5f); lineTo(3.5f, 19.5f); close()
            moveTo(3.5f, 10f); curveTo(3.5f, 5f, 20.5f, 5f, 20.5f, 10f)
            moveTo(10.5f, 12f); lineTo(13.5f, 12f); lineTo(13.5f, 15f); lineTo(10.5f, 15f); close()
        }
    }

    val Compass: ImageVector by lazy {
        icon("Compass") {
            circle(12f, 12f, 8.5f)
            moveTo(15.5f, 8.5f); lineTo(13f, 13f); lineTo(8.5f, 15.5f); lineTo(11f, 11f); close()
        }
    }

    /** A hint: a light bulb. */
    val Hint: ImageVector by lazy {
        icon("Hint") {
            moveTo(9f, 17f); curveTo(9f, 14f, 6f, 13f, 6f, 9.5f); curveTo(6f, 6f, 8.7f, 3.5f, 12f, 3.5f); curveTo(15.3f, 3.5f, 18f, 6f, 18f, 9.5f); curveTo(18f, 13f, 15f, 14f, 15f, 17f); close()
            moveTo(9.5f, 20.5f); lineTo(14.5f, 20.5f)
        }
    }

    /** Playback speed: a gauge. */
    val Speed: ImageVector by lazy {
        icon("Speed") {
            moveTo(3.5f, 16f); curveTo(3.5f, 9f, 9f, 5f, 12f, 5f); curveTo(15f, 5f, 20.5f, 9f, 20.5f, 16f)
            moveTo(12f, 16f); lineTo(16f, 10f)
            circle(12f, 16f, 1.2f)
        }
    }

    val Loop: ImageVector by lazy {
        icon("Loop") {
            moveTo(4f, 12f); curveTo(4f, 8f, 7f, 6f, 10f, 6f); lineTo(18f, 6f)
            moveTo(15.5f, 3.5f); lineTo(18f, 6f); lineTo(15.5f, 8.5f)
            moveTo(20f, 12f); curveTo(20f, 16f, 17f, 18f, 14f, 18f); lineTo(6f, 18f)
            moveTo(8.5f, 15.5f); lineTo(6f, 18f); lineTo(8.5f, 20.5f)
        }
    }

    /** Split or cut: scissors. */
    val Scissors: ImageVector by lazy {
        icon("Scissors") {
            circle(6.5f, 17.5f, 2.5f)
            circle(6.5f, 6.5f, 2.5f)
            moveTo(8.5f, 8f); lineTo(20f, 18f)
            moveTo(8.5f, 16f); lineTo(20f, 6f)
        }
    }

    /** A rectangular selection. */
    val Marquee: ImageVector by lazy {
        icon("Marquee") {
            moveTo(4f, 4f); lineTo(7f, 4f); moveTo(10f, 4f); lineTo(14f, 4f); moveTo(17f, 4f); lineTo(20f, 4f); lineTo(20f, 7f)
            moveTo(20f, 10f); lineTo(20f, 14f); moveTo(20f, 17f); lineTo(20f, 20f); lineTo(17f, 20f)
            moveTo(14f, 20f); lineTo(10f, 20f); moveTo(7f, 20f); lineTo(4f, 20f); lineTo(4f, 17f)
            moveTo(4f, 14f); lineTo(4f, 10f); moveTo(4f, 7f); lineTo(4f, 4f)
        }
    }

    /** A free-hand selection. */
    val Lasso: ImageVector by lazy {
        icon("Lasso") {
            moveTo(12f, 4f); curveTo(17f, 4f, 20.5f, 6.5f, 20.5f, 9.5f); curveTo(20.5f, 12.5f, 17f, 15f, 12f, 15f); curveTo(7f, 15f, 3.5f, 12.5f, 3.5f, 9.5f); curveTo(3.5f, 6.5f, 7f, 4f, 12f, 4f)
            moveTo(8f, 14.5f); curveTo(7f, 17f, 9f, 18f, 8f, 20.5f)
        }
    }

    /** Effects: a magic wand with sparks. */
    val Wand: ImageVector by lazy {
        icon("Wand") {
            moveTo(4f, 20f); lineTo(15f, 9f)
            moveTo(17f, 3f); lineTo(17f, 6f); moveTo(15.5f, 4.5f); lineTo(18.5f, 4.5f)
            moveTo(20f, 9f); lineTo(20f, 11f); moveTo(19f, 10f); lineTo(21f, 10f)
            moveTo(11f, 4f); lineTo(11f, 6f); moveTo(10f, 5f); lineTo(12f, 5f)
        }
    }

    val Volume: ImageVector by lazy {
        icon("Volume") {
            moveTo(4f, 9.5f); lineTo(7.5f, 9.5f); lineTo(12f, 5.5f); lineTo(12f, 18.5f); lineTo(7.5f, 14.5f); lineTo(4f, 14.5f); close()
            moveTo(15f, 9f); curveTo(16.5f, 10.5f, 16.5f, 13.5f, 15f, 15f)
            moveTo(17.5f, 6.5f); curveTo(20.5f, 9.5f, 20.5f, 14.5f, 17.5f, 17.5f)
        }
    }

    /** Ambient sound: waves. */
    val Waves: ImageVector by lazy {
        icon("Waves") {
            moveTo(3f, 8f); curveTo(6f, 5.5f, 8f, 10.5f, 12f, 8f); curveTo(16f, 5.5f, 18f, 10.5f, 21f, 8f)
            moveTo(3f, 12.5f); curveTo(6f, 10f, 8f, 15f, 12f, 12.5f); curveTo(16f, 10f, 18f, 15f, 21f, 12.5f)
            moveTo(3f, 17f); curveTo(6f, 14.5f, 8f, 19.5f, 12f, 17f); curveTo(16f, 14.5f, 18f, 19.5f, 21f, 17f)
        }
    }

    /** Light: a sun. */
    val Sun: ImageVector by lazy {
        icon("Sun") {
            circle(12f, 12f, 4f)
            moveTo(12f, 2.5f); lineTo(12f, 4.5f); moveTo(12f, 19.5f); lineTo(12f, 21.5f)
            moveTo(2.5f, 12f); lineTo(4.5f, 12f); moveTo(19.5f, 12f); lineTo(21.5f, 12f)
            moveTo(5.3f, 5.3f); lineTo(6.7f, 6.7f); moveTo(17.3f, 17.3f); lineTo(18.7f, 18.7f)
            moveTo(5.3f, 18.7f); lineTo(6.7f, 17.3f); moveTo(17.3f, 6.7f); lineTo(18.7f, 5.3f)
        }
    }

    /** Importing a file: a tray with an arrow into it. */
    val Import: ImageVector by lazy {
        icon("Import") {
            moveTo(12f, 3.5f); lineTo(12f, 14f)
            moveTo(8f, 10f); lineTo(12f, 14f); lineTo(16f, 10f)
            moveTo(4f, 15f); lineTo(4f, 20f); lineTo(20f, 20f); lineTo(20f, 15f)
        }
    }
}
