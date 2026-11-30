package com.ghostnotes.shared.domain.creative

import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.AudioClip
import com.ghostnotes.shared.domain.model.TimeRange
import kotlin.math.max
import kotlin.math.min

/** One continuous piece of a recording in the edited timeline ("program"). */
data class AudioSegment(
    val clipIndex: Int,
    val clipId: String,
    val assetId: String,
    /** The part of the recording, in recording time. */
    val fromMs: Long,
    val toMs: Long,
    /** Where it starts in the program. */
    val programStartMs: Long,
) {
    val lengthMs: Long get() = toMs - fromMs
    val programEndMs: Long get() = programStartMs + lengthMs
}

/**
 * Phase 8 audio editing as pure maths: an audio ghost's clips, trims and cuts become a list of segments played one
 * after another. Splitting, cutting, fades, the overview waveform and validation all live here, so the studio,
 * the detail page, AR and the tests agree.
 */
object AudioPrograms {
    /** The kept ranges of a clip: its trim minus its cuts (merged and clipped), in order. */
    fun keptRanges(c: AudioClip): List<TimeRange> {
        val start = c.trimStartMs.coerceIn(0, c.durationMs)
        val end = c.trimEndMs.coerceIn(start, c.durationMs)
        val cuts = mergeRanges(c.cuts.map { TimeRange(it.startMs.coerceIn(start, end), it.endMs.coerceIn(start, end)) }.filter { it.lengthMs > 0 })
        val out = ArrayList<TimeRange>()
        var cursor = start
        for (cut in cuts) {
            if (cut.startMs > cursor) out += TimeRange(cursor, cut.startMs)
            cursor = max(cursor, cut.endMs)
        }
        if (end > cursor) out += TimeRange(cursor, end)
        return out
    }

    fun mergeRanges(ranges: List<TimeRange>): List<TimeRange> {
        val sorted = ranges.sortedBy { it.startMs }
        val out = ArrayList<TimeRange>()
        for (r in sorted) {
            val last = out.lastOrNull()
            if (last != null && r.startMs <= last.endMs) out[out.lastIndex] = TimeRange(last.startMs, max(last.endMs, r.endMs)) else out += r
        }
        return out
    }

    fun clipLengthMs(c: AudioClip): Long = keptRanges(c).sumOf { it.lengthMs }

    fun segments(audio: Audio): List<AudioSegment> = segments(audio.allClips)

    fun segments(clips: List<AudioClip>): List<AudioSegment> {
        val out = ArrayList<AudioSegment>()
        var t = 0L
        clips.forEachIndexed { i, c ->
            for (r in keptRanges(c)) {
                out += AudioSegment(i, c.id, c.assetId, r.startMs, r.endMs, t)
                t += r.lengthMs
            }
        }
        return out
    }

    fun totalMs(audio: Audio): Long = audio.allClips.sumOf { clipLengthMs(it) }

    /** The segment playing at [programMs] (the last one at or past the end). */
    fun locate(segments: List<AudioSegment>, programMs: Long): Int {
        if (segments.isEmpty()) return -1
        val i = segments.indexOfFirst { programMs < it.programEndMs }
        return if (i < 0) segments.lastIndex else i
    }

    /** Where a clip starts in the program. */
    fun clipStartMs(clips: List<AudioClip>, index: Int): Long = clips.take(index).sumOf { clipLengthMs(it) }

    /** Program time → time inside clip [index]'s recording (null if [programMs] is outside that clip). */
    fun programToClip(clips: List<AudioClip>, index: Int, programMs: Long): Long? {
        var t = clipStartMs(clips, index)
        for (r in keptRanges(clips[index])) {
            if (programMs < t + r.lengthMs) return if (programMs >= t) r.startMs + (programMs - t) else null
            t += r.lengthMs
        }
        return null
    }

    /**
     * The volume at program time [programMs] inside clip [index]: its gain, faded in over its first [AudioClip.fadeInMs]
     * and out over its last [AudioClip.fadeOutMs] of kept audio.
     */
    fun volumeAt(clips: List<AudioClip>, index: Int, programMs: Long): Float {
        val c = clips.getOrNull(index) ?: return 1f
        val start = clipStartMs(clips, index)
        val len = clipLengthMs(c)
        val local = (programMs - start).coerceIn(0, len)
        var v = c.gain.coerceIn(0f, 1f)
        if (c.fadeInMs > 0 && local < c.fadeInMs) v *= local.toFloat() / c.fadeInMs
        if (c.fadeOutMs > 0 && len - local < c.fadeOutMs) v *= (len - local).toFloat() / c.fadeOutMs
        return v.coerceIn(0f, 1f)
    }

    /** Splits clip [c] at [atMs] (recording time) into two clips over the same file. */
    fun split(c: AudioClip, atMs: Long, newId: String): Pair<AudioClip, AudioClip>? {
        if (atMs <= c.trimStartMs + MIN_PIECE_MS || atMs >= c.trimEndMs - MIN_PIECE_MS) return null
        val first = c.copy(trimEndMs = atMs, cuts = c.cuts.filter { it.startMs < atMs }.map { TimeRange(it.startMs, min(it.endMs, atMs)) }, fadeOutMs = 0)
        val second = c.copy(id = newId, name = (c.name.ifBlank { "Clip" } + " (2)").take(NAME_MAX), trimStartMs = atMs,
            cuts = c.cuts.filter { it.endMs > atMs }.map { TimeRange(max(it.startMs, atMs), it.endMs) }, fadeInMs = 0)
        // Both parts must keep some sound (a split inside a cut is fine: the cut is shared out).
        if (clipLengthMs(first) < MIN_PIECE_MS || clipLengthMs(second) < MIN_PIECE_MS) return null
        return first to second
    }

    /** Removes [range] (recording time) from the clip, keeping the original file. */
    fun cut(c: AudioClip, range: TimeRange): AudioClip? {
        val r = TimeRange(range.startMs.coerceIn(c.trimStartMs, c.trimEndMs), range.endMs.coerceIn(c.trimStartMs, c.trimEndMs))
        if (r.lengthMs < MIN_PIECE_MS) return null
        val next = c.copy(cuts = mergeRanges(c.cuts + r))
        return if (clipLengthMs(next) < Audio.MIN_TRIMMED_MS) null else next
    }

    /** The waveform of the edited program, [bars] peaks (each clip's waveform covers its whole recording). */
    fun overview(audio: Audio, bars: Int): List<Float> {
        val clips = audio.allClips
        val segs = segments(clips)
        val total = segs.lastOrNull()?.programEndMs ?: 0L
        if (total <= 0 || bars <= 0) return emptyList()
        return List(bars) { i ->
            val t = (i + 0.5) / bars * total
            val s = segs[locate(segs, t.toLong())]
            val c = clips[s.clipIndex]
            val recMs = s.fromMs + (t.toLong() - s.programStartMs)
            val wf = c.waveform
            if (wf.isEmpty() || c.durationMs <= 0) 0f else wf[((recMs.toDouble() / c.durationMs) * wf.size).toInt().coerceIn(0, wf.lastIndex)] * c.gain.coerceIn(0f, 1f)
        }
    }

    fun validate(audio: Audio): String? {
        if (audio.clips.size > Audio.MAX_CLIPS) return "An audio ghost can hold up to ${Audio.MAX_CLIPS} recordings"
        if (audio.markers.size > Audio.MAX_MARKERS) return "Up to ${Audio.MAX_MARKERS} markers"
        if (audio.speed.isNaN() || audio.speed < Audio.MIN_SPEED || audio.speed > Audio.MAX_SPEED) return "The speed must be between ${Audio.MIN_SPEED}× and ${Audio.MAX_SPEED}×"
        for (c in audio.clips) {
            if (c.durationMs <= 0 || c.trimStartMs < 0 || c.trimEndMs > c.durationMs || c.trimEndMs <= c.trimStartMs) return "The trim of “${c.name.ifBlank { "a recording" }}” is not valid"
            if (c.cuts.any { it.startMs < 0 || it.endMs > c.durationMs || it.endMs <= it.startMs }) return "A cut of “${c.name.ifBlank { "a recording" }}” is not valid"
            if (clipLengthMs(c) < Audio.MIN_TRIMMED_MS.coerceAtMost(c.durationMs)) return "“${c.name.ifBlank { "A recording" }}” is too short after editing"
            if (c.gain.isNaN() || c.gain !in 0f..1f || c.fadeInMs < 0 || c.fadeOutMs < 0) return "The volume settings of “${c.name.ifBlank { "a recording" }}” are not valid"
            if (c.name.length > NAME_MAX) return "A recording name is longer than $NAME_MAX characters"
        }
        val total = totalMs(audio)
        if (audio.markers.any { it.atMs < 0 || it.atMs > total || it.label.length > NAME_MAX }) return "A marker is outside the recording"
        if (audio.clips.isNotEmpty() && audio.clips.first().assetId != audio.audioAssetId) return "The first recording does not match"
        return null
    }

    /** Builds the stored content from clips: the top-level fields describe the first clip. */
    fun compose(clips: List<AudioClip>, markers: List<com.ghostnotes.shared.domain.model.AudioMarker>, speed: Float, loop: Boolean): Audio {
        val first = clips.first()
        return Audio(first.assetId, first.mimeType, first.durationMs, first.trimStartMs, first.trimEndMs, first.waveform, clips, markers, speed.coerceIn(Audio.MIN_SPEED, Audio.MAX_SPEED), loop)
    }

    const val MIN_PIECE_MS = 100L
    const val NAME_MAX = 60
}
