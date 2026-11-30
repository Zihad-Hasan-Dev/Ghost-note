package com.ghostnotes.shared.domain.creative

import com.ghostnotes.shared.domain.model.SpanType
import com.ghostnotes.shared.domain.model.TextSpan

/**
 * Formatting logic for the rich text editor. Pure functions over `[start, end)` spans, so the
 * editor behaves the same on every platform and is covered by unit tests.
 *
 * Conventions:
 * - Spans never overlap another span of the same type (they are merged or split).
 * - Typing at the end of a formatted run continues that format, like most editors.
 * - Spans are always clamped to the text and empty spans are dropped.
 */
object RichTextEditing {

    /** Types whose spans carry a value (a colour or a size). */
    private val valued = setOf(SpanType.COLOR, SpanType.HIGHLIGHT, SpanType.SIZE)

    /**
     * Moves spans to follow an edit from [old] to [new]. The edit is found as the longest common
     * prefix and suffix, which is exactly what a single keystroke, paste, or deletion produces.
     *
     * [pending] holds formats toggled while the cursor was collapsed. They are applied to the
     * inserted text: a value means "add this format", null means "remove this format".
     */
    fun adjustForEdit(
        old: String,
        new: String,
        spans: List<TextSpan>,
        pending: Map<SpanType, Long?> = emptyMap(),
    ): List<TextSpan> {
        if (old == new) return spans
        var prefix = 0
        val maxPrefix = minOf(old.length, new.length)
        while (prefix < maxPrefix && old[prefix] == new[prefix]) prefix++
        var suffix = 0
        while (suffix < old.length - prefix && suffix < new.length - prefix &&
            old[old.length - 1 - suffix] == new[new.length - 1 - suffix]
        ) suffix++

        val deletedEnd = old.length - suffix // exclusive, in old coordinates
        val insertedEnd = new.length - suffix // exclusive, in new coordinates
        val delta = new.length - old.length
        val inserted = insertedEnd - prefix
        val pureInsertion = deletedEnd == prefix

        val moved = spans.mapNotNull { s ->
            // A span starting exactly where text was inserted moves right: it does not swallow the new text.
            val start = when {
                s.start < prefix -> s.start
                s.start >= deletedEnd -> s.start + delta
                else -> prefix // inside the deleted range
            }
            val end = when {
                s.end < prefix -> s.end
                // Typing right at the end of a run extends the run.
                s.end == prefix && pureInsertion -> if (s.start < prefix) s.end + inserted else s.end
                s.end >= deletedEnd -> s.end + delta
                else -> prefix
            }
            if (start < end) s.copy(start = start, end = end) else null
        }

        var result = normalize(moved, new.length)
        if (inserted > 0) {
            pending.forEach { (type, value) ->
                result = if (value == null) remove(result, type, prefix, insertedEnd, new.length)
                else apply(result, type, value, prefix, insertedEnd, new.length)
            }
        }
        return result
    }

    /**
     * Whether [type] applies to the selection. For a collapsed cursor this asks about the
     * character before it (what typing would continue).
     */
    fun isActive(spans: List<TextSpan>, type: SpanType, start: Int, end: Int): Boolean {
        val ofType = spans.filter { it.type == type }
        if (start == end) {
            if (start == 0) return false
            val p = start - 1
            return ofType.any { p >= it.start && p < it.end }
        }
        // Every position in [start, end) must be covered.
        var pos = start
        for (s in ofType.sortedBy { it.start }) {
            if (s.start > pos) break
            if (s.end > pos) pos = s.end
            if (pos >= end) return true
        }
        return pos >= end
    }

    /** The value (colour or size) in effect at the selection start, or null if none. */
    fun valueAt(spans: List<TextSpan>, type: SpanType, start: Int, end: Int): Long? {
        val p = if (start == end) start - 1 else start
        if (p < 0) return null
        return spans.firstOrNull { it.type == type && p >= it.start && p < it.end }?.value
    }

    /** Turns [type] off over the range if it is fully on, otherwise on. */
    fun toggle(spans: List<TextSpan>, type: SpanType, start: Int, end: Int, textLength: Int): List<TextSpan> =
        if (isActive(spans, type, start, end)) remove(spans, type, start, end, textLength)
        else apply(spans, type, 0, start, end, textLength)

    /** Sets [type] to [value] over the range, replacing whatever value it had there. */
    fun apply(spans: List<TextSpan>, type: SpanType, value: Long, start: Int, end: Int, textLength: Int): List<TextSpan> {
        val (s, e) = order(start, end, textLength)
        if (s == e) return spans
        val cleared = remove(spans, type, s, e, textLength)
        return normalize(cleared + TextSpan(s, e, type, if (type in valued) value else 0), textLength)
    }

    /** Removes [type] from the range, splitting spans that extend past it. */
    fun remove(spans: List<TextSpan>, type: SpanType, start: Int, end: Int, textLength: Int): List<TextSpan> {
        val (s, e) = order(start, end, textLength)
        if (s == e) return spans
        val out = ArrayList<TextSpan>(spans.size + 1)
        for (span in spans) {
            if (span.type != type || span.end <= s || span.start >= e) {
                out += span
                continue
            }
            if (span.start < s) out += span.copy(end = s)
            if (span.end > e) out += span.copy(start = e)
        }
        return normalize(out, textLength)
    }

    fun clearAll(spans: List<TextSpan>, start: Int, end: Int, textLength: Int): List<TextSpan> =
        SpanType.entries.fold(spans) { acc, t -> remove(acc, t, start, end, textLength) }

    /** Clamps to the text, drops empty spans, and merges touching spans of the same type and value. */
    fun normalize(spans: List<TextSpan>, textLength: Int): List<TextSpan> {
        val clamped = spans.mapNotNull {
            val s = it.start.coerceIn(0, textLength)
            val e = it.end.coerceIn(0, textLength)
            if (s < e) it.copy(start = s, end = e) else null
        }
        val out = ArrayList<TextSpan>()
        clamped.groupBy { it.type }.forEach { (type, group) ->
            // For valued types a later span wins over an earlier one where they overlap.
            val sorted = if (type in valued) resolveValued(group) else group.sortedBy { it.start }
            var current: TextSpan? = null
            for (span in sorted) {
                val c = current
                current = when {
                    c == null -> span
                    span.start <= c.end && span.value == c.value -> c.copy(end = maxOf(c.end, span.end))
                    else -> { out += c; span }
                }
            }
            current?.let(out::add)
        }
        return out.sortedWith(compareBy({ it.start }, { it.type.ordinal }))
    }

    /** Flattens overlapping valued spans so each position has one value (the latest span's). */
    private fun resolveValued(group: List<TextSpan>): List<TextSpan> {
        if (group.size < 2) return group
        val bounds = group.flatMap { listOf(it.start, it.end) }.distinct().sorted()
        val pieces = ArrayList<TextSpan>()
        for (i in 0 until bounds.size - 1) {
            val a = bounds[i]
            val b = bounds[i + 1]
            val winner = group.lastOrNull { it.start <= a && it.end >= b } ?: continue
            pieces += winner.copy(start = a, end = b)
        }
        return pieces
    }

    private fun order(a: Int, b: Int, len: Int): Pair<Int, Int> {
        val s = minOf(a, b).coerceIn(0, len)
        val e = maxOf(a, b).coerceIn(0, len)
        return s to e
    }
}
