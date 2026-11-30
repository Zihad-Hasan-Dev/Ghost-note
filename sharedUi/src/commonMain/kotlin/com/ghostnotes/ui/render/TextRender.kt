package com.ghostnotes.ui.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.ghostnotes.shared.domain.model.NoteAlignment
import com.ghostnotes.shared.domain.model.NoteFont
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.model.ShadowStyle
import com.ghostnotes.shared.domain.model.SpanType
import com.ghostnotes.shared.domain.model.TextNoteStyle
import com.ghostnotes.shared.domain.model.TextSpan

object NoteFonts {
    fun label(f: NoteFont) = when (f) {
        NoteFont.SANS -> "Sans"
        NoteFont.SERIF -> "Serif"
        NoteFont.MONO -> "Mono"
        NoteFont.HANDWRITTEN -> "Script"
        NoteFont.LIGHT -> "Light"
        NoteFont.DISPLAY -> "Display"
    }

    /** System font families, so the same note renders on every device without bundled font files. */
    fun family(f: NoteFont): FontFamily = when (f) {
        NoteFont.SANS, NoteFont.LIGHT -> FontFamily.SansSerif
        NoteFont.SERIF, NoteFont.DISPLAY -> FontFamily.Serif
        NoteFont.MONO -> FontFamily.Monospace
        NoteFont.HANDWRITTEN -> FontFamily.Cursive
    }

    fun weight(f: NoteFont): FontWeight = when (f) {
        NoteFont.LIGHT, NoteFont.DISPLAY -> FontWeight.Light
        else -> FontWeight.Normal
    }

    fun letterSpacing(f: NoteFont): TextUnit = when (f) {
        NoteFont.DISPLAY -> 0.04.em
        NoteFont.MONO -> 0.sp
        else -> 0.01.em
    }
}

fun NoteAlignment.toTextAlign(): TextAlign = when (this) {
    NoteAlignment.START -> TextAlign.Start
    NoteAlignment.CENTER -> TextAlign.Center
    NoteAlignment.END -> TextAlign.End
    NoteAlignment.JUSTIFY -> TextAlign.Justify
}

fun TextNoteStyle.bodyTextStyle(scale: Float = 1f): TextStyle = TextStyle(
    color = textColor.toColor(),
    fontFamily = NoteFonts.family(font),
    fontWeight = NoteFonts.weight(font),
    fontSize = (fontSize * scale).sp,
    lineHeight = (fontSize * lineHeight * scale).sp,
    letterSpacing = NoteFonts.letterSpacing(font),
    textAlign = alignment.toTextAlign(),
)

/** Builds the styled text the editor and every viewer display. */
fun richAnnotated(text: String, spans: List<TextSpan>): AnnotatedString = buildAnnotatedString {
    append(text)
    for (s in spans) {
        val start = s.start.coerceIn(0, text.length)
        val end = s.end.coerceIn(0, text.length)
        if (start >= end) continue
        val style = when (s.type) {
            SpanType.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
            SpanType.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
            SpanType.UNDERLINE -> SpanStyle(textDecoration = TextDecoration.Underline)
            SpanType.STRIKE -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            SpanType.COLOR -> SpanStyle(color = s.value.toColor())
            SpanType.HIGHLIGHT -> SpanStyle(background = s.value.toColor())
            SpanType.SIZE -> SpanStyle(fontSize = (s.value.coerceIn(50, 300) / 100f).em)
        }
        addStyle(style, start, end)
    }
    // Underline and strikethrough can overlap; Compose needs them combined in one decoration.
    val under = spans.filter { it.type == SpanType.UNDERLINE }
    for (st in spans.filter { it.type == SpanType.STRIKE }) for (u in under) {
        val a = maxOf(st.start, u.start).coerceIn(0, text.length)
        val b = minOf(st.end, u.end).coerceIn(0, text.length)
        if (a < b) addStyle(SpanStyle(textDecoration = TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))), a, b)
    }
}

/** A starting look for a note: text style plus the matching object style. */
data class NoteTheme(val id: String, val name: String, val note: TextNoteStyle, val objectStyle: ObjectStyle)

object NoteThemes {
    val all: List<NoteTheme> = listOf(
        NoteTheme("mist", "Mist", TextNoteStyle(textColor = 0xFFEDF2F4, backgroundColor = 0xE61B242C, font = NoteFont.SANS),
            ObjectStyle(cornerRadius = 18f, shadow = ShadowStyle.SOFT, borderColor = 0x33EDF2F4, borderWidth = 1f)),
        NoteTheme("moss", "Moss", TextNoteStyle(textColor = 0xFFEDF2F4, backgroundColor = 0xF0284635, font = NoteFont.SERIF),
            ObjectStyle(cornerRadius = 22f, shadow = ShadowStyle.MEDIUM, glowColor = 0xFF8EB89D, glowIntensity = 0.45f)),
        NoteTheme("slate", "Slate", TextNoteStyle(textColor = 0xFFDCE6EC, backgroundColor = 0xF0344552, font = NoteFont.LIGHT),
            ObjectStyle(cornerRadius = 12f, shadow = ShadowStyle.SOFT)),
        NoteTheme("glass", "Glass", TextNoteStyle(textColor = 0xFFFFFFFF, backgroundColor = 0x33FFFFFF, font = NoteFont.LIGHT),
            ObjectStyle(cornerRadius = 24f, shadow = ShadowStyle.NONE, borderColor = 0x66FFFFFF, borderWidth = 1f, opacity = 0.95f)),
        NoteTheme("signal", "Signal", TextNoteStyle(textColor = 0xFF8EB89D, backgroundColor = 0xF00D1216, font = NoteFont.MONO, fontSize = 15f),
            ObjectStyle(cornerRadius = 6f, shadow = ShadowStyle.NONE, borderColor = 0xFF4A6354, borderWidth = 1.5f, glowColor = 0xFF8EB89D, glowIntensity = 0.3f)),
        NoteTheme("paper", "Paper", TextNoteStyle(textColor = 0xFF1B242C, backgroundColor = 0xFFEDE8DC, font = NoteFont.SERIF),
            ObjectStyle(cornerRadius = 4f, shadow = ShadowStyle.MEDIUM)),
        NoteTheme("ember", "Ember", TextNoteStyle(textColor = 0xFFFFE7CC, backgroundColor = 0xF03A2220, font = NoteFont.DISPLAY),
            ObjectStyle(cornerRadius = 20f, shadow = ShadowStyle.MEDIUM, glowColor = 0xFFF2994A, glowIntensity = 0.4f)),
        NoteTheme("whisper", "Whisper", TextNoteStyle(textColor = 0xFFEDF2F4, backgroundColor = 0x00000000, font = NoteFont.HANDWRITTEN, fontSize = 24f),
            ObjectStyle(cornerRadius = 0f, shadow = ShadowStyle.NONE)),
    )

    fun byId(id: String?): NoteTheme? = all.firstOrNull { it.id == id }
}

/**
 * The rendered text note, exactly as it will look when placed: a card of the chosen size, colours,
 * font and style. [scale] shrinks it for thumbnails.
 */
@Composable
fun TextNoteCard(title: String, note: RichText, objectStyle: ObjectStyle, modifier: Modifier = Modifier, scale: Float = 1f, maxLines: Int = Int.MAX_VALUE) {
    val st = note.style.sanitized()
    val sizeMod = Modifier.width((st.width * scale).dp).let { m -> st.height?.let { m.height((it * scale).dp) } ?: m.heightIn(min = (48 * scale).dp) }
    Column(
        modifier
            .then(sizeMod)
            .ghostObjectStyle(objectStyle, scale)
            .background(st.backgroundColor.toColor())
            .padding((st.padding * scale).dp),
        verticalArrangement = Arrangement.spacedBy((8 * scale).dp),
    ) {
        if (st.showTitle && title.isNotBlank()) {
            Text(
                title,
                style = st.bodyTextStyle(scale).copy(fontSize = (st.fontSize * 1.25f * scale).sp, fontWeight = FontWeight.SemiBold, lineHeight = (st.fontSize * 1.6f * scale).sp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (note.text.isNotEmpty()) {
            Text(
                richAnnotated(note.text, note.spans),
                style = st.bodyTextStyle(scale),
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Phase 1 quick notes shown with the default note style. */
fun plainToRich(text: String): RichText = RichText(text, emptyList(), TextNoteStyle(themeId = "mist"))
