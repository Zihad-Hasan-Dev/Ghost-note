package com.ghostnotes.ui.feature.studio.text

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.creative.RichTextEditing
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.NoteAlignment
import com.ghostnotes.shared.domain.model.NoteFont
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.model.SpanType
import com.ghostnotes.shared.domain.model.TextNoteStyle
import com.ghostnotes.shared.domain.model.TextSpan
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.feature.studio.ChoiceChips
import com.ghostnotes.ui.feature.studio.ColorRow
import com.ghostnotes.ui.feature.studio.DetailsPanel
import com.ghostnotes.ui.feature.studio.LabeledSlider
import com.ghostnotes.ui.feature.studio.StudioSaver
import com.ghostnotes.ui.feature.studio.StudioScaffold
import com.ghostnotes.ui.feature.studio.StudioViewModel
import com.ghostnotes.ui.feature.studio.StylePanel
import com.ghostnotes.ui.feature.studio.ToolButton
import com.ghostnotes.ui.render.NoteFonts
import com.ghostnotes.ui.render.NoteThemes
import com.ghostnotes.ui.render.bodyTextStyle
import com.ghostnotes.ui.render.ghostObjectStyle
import com.ghostnotes.ui.render.richAnnotated
import com.ghostnotes.ui.render.toArgbLong
import com.ghostnotes.ui.render.toColor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.math.min
import kotlin.math.roundToInt

data class TextEditorState(
    val value: TextFieldValue = TextFieldValue(""),
    val spans: List<TextSpan> = emptyList(),
    val note: TextNoteStyle = NoteThemes.all.first().note.copy(themeId = NoteThemes.all.first().id),
    /** Formats toggled with a collapsed cursor, applied to the next typed text (null = remove). */
    val pending: Map<SpanType, Long?> = emptyMap(),
) {
    val selection: TextRange get() = value.selection
    fun isActive(type: SpanType): Boolean {
        if (pending.containsKey(type)) return pending[type] != null
        return RichTextEditing.isActive(spans, type, selection.min, selection.max)
    }
}

class TextStudioViewModel(objectId: String, saver: StudioSaver) : StudioViewModel(objectId, saver, GhostObjectType.TEXT) {
    private val _editor = MutableStateFlow(TextEditorState())
    val editor: StateFlow<TextEditorState> = _editor.asStateFlow()

    init { start(NoteThemes.all.first().objectStyle) }

    override suspend fun onLoad(obj: GhostObject): AppResult<Unit> {
        val rich = when (val c = obj.content) {
            is RichText -> c
            is GhostContent.PlainText -> RichText(c.text, emptyList(), _editor.value.note) // Phase 1 quick notes become rich text when edited
            else -> return AppResult.Err(com.ghostnotes.shared.core.AppError.Validation("This is not a text note"))
        }
        _editor.value = TextEditorState(TextFieldValue(rich.text, TextRange(rich.text.length)), rich.spans, rich.style)
        return AppResult.Ok(Unit)
    }

    fun onValueChange(v: TextFieldValue) {
        val limited = if (v.text.length > RichText.MAX_LENGTH) v.copy(text = v.text.take(RichText.MAX_LENGTH)) else v
        val textChanged = limited.text != _editor.value.value.text
        _editor.update { s ->
            val spans = if (textChanged) RichTextEditing.adjustForEdit(s.value.text, limited.text, s.spans, s.pending) else s.spans
            // Pending formats apply to one burst of typing at one place; moving the cursor clears them.
            val keepPending = !textChanged && limited.selection == s.value.selection
            s.copy(value = limited, spans = spans, pending = if (keepPending) s.pending else emptyMap())
        }
        if (textChanged) markDirty()
    }

    fun toggle(type: SpanType) {
        _editor.update { s ->
            val sel = s.selection
            if (sel.collapsed) {
                val active = s.isActive(type)
                s.copy(pending = s.pending + (type to if (active) null else 0L))
            } else {
                s.copy(spans = RichTextEditing.toggle(s.spans, type, sel.min, sel.max, s.value.text.length))
            }
        }
        markDirty()
    }

    /** Sets a valued format (colour, highlight, size) on the selection; null removes it. */
    fun setValued(type: SpanType, value: Long?) {
        _editor.update { s ->
            val sel = s.selection
            if (sel.collapsed) s.copy(pending = s.pending + (type to value))
            else if (value == null) s.copy(spans = RichTextEditing.remove(s.spans, type, sel.min, sel.max, s.value.text.length))
            else s.copy(spans = RichTextEditing.apply(s.spans, type, value, sel.min, sel.max, s.value.text.length))
        }
        markDirty()
    }

    fun clearFormatting() {
        _editor.update { s ->
            val sel = s.selection
            if (sel.collapsed) s.copy(spans = emptyList(), pending = emptyMap())
            else s.copy(spans = RichTextEditing.clearAll(s.spans, sel.min, sel.max, s.value.text.length))
        }
        markDirty()
    }

    fun setNote(transform: (TextNoteStyle) -> TextNoteStyle) {
        _editor.update { it.copy(note = transform(it.note).sanitized()) }
        markDirty()
    }

    fun applyTheme(id: String) {
        val theme = NoteThemes.byId(id) ?: return
        _editor.update { it.copy(note = it.note.copy(textColor = theme.note.textColor, backgroundColor = theme.note.backgroundColor, font = theme.note.font, fontSize = theme.note.fontSize, themeId = theme.id)) }
        setStyle(theme.objectStyle)
    }

    override suspend fun buildDraft(title: String, description: String, style: ObjectStyle): AppResult<GhostDraft> {
        val e = _editor.value
        val content = RichText(e.value.text, RichTextEditing.normalize(e.spans, e.value.text.length), e.note.sanitized())
        return AppResult.Ok(GhostDraft(GhostObjectType.TEXT, title, description, content, style))
    }
}

/** Applies the rich-text spans to what the text field draws, without changing its text. */
private class SpanTransformation(private val spans: List<TextSpan>) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText = TransformedText(richAnnotated(text.text, spans), OffsetMapping.Identity)
    override fun equals(other: Any?) = other is SpanTransformation && other.spans == spans
    override fun hashCode() = spans.hashCode()
}

private val tabs = listOf("Format", "Font", "Colours", "Theme", "Card", "Style", "Details")

@Composable
fun TextStudioScreen(objectId: String, onClose: () -> Unit, onSaved: (GhostId) -> Unit, vm: TextStudioViewModel = koinViewModel(key = "text-$objectId") { parametersOf(objectId) }) {
    val save by vm.save.collectAsStateWithLifecycle()
    val editor by vm.editor.collectAsStateWithLifecycle()
    val style by vm.style.collectAsStateWithLifecycle()
    val presets by vm.presets.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }

    StudioScaffold(
        title = if (save.isEdit) "Edit text note" else "New text note",
        save = save,
        tabs = tabs,
        selectedTab = tab,
        onTab = { tab = it },
        onClose = onClose,
        onSave = { vm.save() },
        onSaveWithoutLocation = { vm.save(forceWithoutLocation = true) },
        onSaved = onSaved,
        preview = {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val scale = min(1f, (maxWidth.value - 16f) / editor.note.width)
                    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
                        NoteEditorCard(save.title, vm::onTitle, editor, style, scale, vm::onValueChange)
                    }
                }
                FormatBar(editor, vm)
            }
        },
    ) {
        when (tab) {
            0 -> FormatPanel(editor, vm)
            1 -> {
                Text("Font", style = MaterialTheme.typography.bodyMedium)
                ChoiceChips(NoteFont.entries, editor.note.font, NoteFonts::label, { f -> vm.setNote { it.copy(font = f) } })
                LabeledSlider("Size", editor.note.fontSize, TextNoteStyle.MIN_FONT..TextNoteStyle.MAX_FONT, "${editor.note.fontSize.roundToInt()} pt", { v -> vm.setNote { it.copy(fontSize = v) } })
                LabeledSlider("Line spacing", editor.note.lineHeight, 1f..2.5f, "×${(editor.note.lineHeight * 100).roundToInt() / 100f}", { v -> vm.setNote { it.copy(lineHeight = v) } })
                Text("Alignment", style = MaterialTheme.typography.bodyMedium)
                ChoiceChips(NoteAlignment.entries, editor.note.alignment, { it.name.lowercase().replaceFirstChar(Char::uppercase) }, { a -> vm.setNote { it.copy(alignment = a) } })
            }
            2 -> {
                ColorRow("Text colour", editor.note.textColor.toColor(), { c -> vm.setNote { it.copy(textColor = c.toArgbLong()) } }, allowAlpha = false)
                ColorRow("Background", editor.note.backgroundColor.toColor(), { c -> vm.setNote { it.copy(backgroundColor = c.toArgbLong()) } })
                LabeledSlider("Background opacity", editor.note.backgroundColor.toColor().alpha, 0f..1f, "${(editor.note.backgroundColor.toColor().alpha * 100).roundToInt()}%", { a ->
                    vm.setNote { it.copy(backgroundColor = it.backgroundColor.toColor().copy(alpha = a).toArgbLong()) }
                })
            }
            3 -> {
                Text("A theme sets the colours, font and frame together. You can change any of them afterwards.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ChoiceChips(NoteThemes.all.map { it.id }, editor.note.themeId, { id -> NoteThemes.byId(id)?.name ?: id }, vm::applyTheme)
            }
            4 -> {
                LabeledSlider("Width", editor.note.width, TextNoteStyle.MIN_SIZE..TextNoteStyle.MAX_SIZE, "${editor.note.width.roundToInt()} pt", { v -> vm.setNote { it.copy(width = v) } })
                ToggleRow("Fit height to text", "Off to set a fixed height", editor.note.height == null) { fit ->
                    vm.setNote { it.copy(height = if (fit) null else 240f) }
                }
                editor.note.height?.let { h ->
                    LabeledSlider("Height", h, TextNoteStyle.MIN_SIZE..TextNoteStyle.MAX_SIZE, "${h.roundToInt()} pt", { v -> vm.setNote { it.copy(height = v) } })
                }
                LabeledSlider("Padding", editor.note.padding, 0f..64f, "${editor.note.padding.roundToInt()} pt", { v -> vm.setNote { it.copy(padding = v) } })
                ToggleRow("Show title on the note", null, editor.note.showTitle) { v -> vm.setNote { it.copy(showTitle = v) } }
            }
            5 -> StylePanel(style, vm::setStyle, presets, { vm.savePreset(it) }, { vm.deletePreset(it) })
            else -> DetailsPanel(save, vm::onTitle, vm::onDescription, vm::onAttachLocation)
        }
    }
}

/** The editable note, drawn exactly like the finished one (WYSIWYG). */
@Composable
private fun NoteEditorCard(title: String, onTitle: (String) -> Unit, editor: TextEditorState, style: ObjectStyle, scale: Float, onValueChange: (TextFieldValue) -> Unit) {
    val note = editor.note
    val textStyle = note.bodyTextStyle(scale)
    val transformation = remember(editor.spans) { SpanTransformation(editor.spans) }
    Column(
        Modifier
            .padding(vertical = 12.dp)
            .width((note.width * scale).dp)
            .let { m -> note.height?.let { m.height((it * scale).dp) } ?: m.heightIn(min = (120 * scale).dp) }
            .ghostObjectStyle(style, scale)
            .background(note.backgroundColor.toColor())
            .padding((note.padding * scale).dp),
        verticalArrangement = Arrangement.spacedBy((8 * scale).dp),
    ) {
        if (note.showTitle) {
            BasicTextField(
                value = title,
                onValueChange = onTitle,
                singleLine = true,
                textStyle = textStyle.copy(fontSize = (note.fontSize * 1.25f * scale).sp, fontWeight = FontWeight.SemiBold),
                cursorBrush = SolidColor(note.textColor.toColor()),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Note title" },
                decorationBox = { inner ->
                    if (title.isEmpty()) Text("Title", style = textStyle.copy(fontSize = (note.fontSize * 1.25f * scale).sp, color = note.textColor.toColor().copy(alpha = 0.4f)))
                    inner()
                },
            )
        }
        BasicTextField(
            value = editor.value,
            onValueChange = onValueChange,
            textStyle = textStyle,
            visualTransformation = transformation,
            cursorBrush = SolidColor(note.textColor.toColor()),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Note text" },
            decorationBox = { inner ->
                Box {
                    if (editor.value.text.isEmpty()) Text("Write something to leave here…", style = textStyle.copy(color = note.textColor.toColor().copy(alpha = 0.4f)))
                    inner()
                }
            },
        )
    }
}

@Composable
private fun FormatBar(editor: TextEditorState, vm: TextStudioViewModel) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        ToolButton("Bold", editor.isActive(SpanType.BOLD), { vm.toggle(SpanType.BOLD) })
        ToolButton("Italic", editor.isActive(SpanType.ITALIC), { vm.toggle(SpanType.ITALIC) })
        ToolButton("Underline", editor.isActive(SpanType.UNDERLINE), { vm.toggle(SpanType.UNDERLINE) })
        ToolButton("Strike", editor.isActive(SpanType.STRIKE), { vm.toggle(SpanType.STRIKE) })
        ToolButton("Clear", false, vm::clearFormatting)
    }
}

@Composable
private fun FormatPanel(editor: TextEditorState, vm: TextStudioViewModel) {
    val sel = editor.selection
    Text(
        if (sel.collapsed) "Formatting applies to what you type next. Select text to format it."
        else "Formatting ${sel.length} selected character${if (sel.length == 1) "" else "s"}.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val current = RichTextEditing.valueAt(editor.spans, SpanType.COLOR, sel.min, sel.max)
    ColorRow("Text colour", current?.toColor(), { vm.setValued(SpanType.COLOR, it.copy(alpha = 1f).toArgbLong()) }, allowNone = true, onNone = { vm.setValued(SpanType.COLOR, null) }, allowAlpha = false)
    val hl = RichTextEditing.valueAt(editor.spans, SpanType.HIGHLIGHT, sel.min, sel.max)
    ColorRow("Highlight", hl?.toColor(), { vm.setValued(SpanType.HIGHLIGHT, it.copy(alpha = 0.45f).toArgbLong()) }, allowNone = true, onNone = { vm.setValued(SpanType.HIGHLIGHT, null) })
    SectionLabel("Relative size")
    val size = RichTextEditing.valueAt(editor.spans, SpanType.SIZE, sel.min, sel.max) ?: 100L
    ChoiceChips(listOf(75L, 100L, 125L, 150L, 200L), size, { "$it%" }, { v -> vm.setValued(SpanType.SIZE, if (v == 100L) null else v) })
    Text(
        "Bold, italic, underline and strikethrough are in the bar under the note.",
        style = MaterialTheme.typography.bodySmall,
        color = GhostTheme.colors.textTertiary,
        textDecoration = TextDecoration.None,
    )
}
