package com.ghostnotes.shared.core

import co.touchlab.kermit.Severity
import com.ghostnotes.shared.data.decodeContent
import com.ghostnotes.shared.data.encodeContent
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.settings.AppSettingsCodec
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.shared.domain.settings.DistanceUnit
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

class AppResultTest {
    @Test
    fun appCatchingWrapsValues() {
        assertEquals(AppResult.Ok(3), appCatching { 1 + 2 })
    }

    @Test
    fun appCatchingMapsExceptions() {
        val r = appCatching(mapError = { AppError.Database("db", it) }) { error("boom") }
        assertIs<AppResult.Err>(r)
        assertIs<AppError.Database>(r.error)
    }

    @Test
    fun appCatchingUnwrapsTypedAppException() {
        val r = appCatching { throw AppException(AppError.NotFound("x")) }
        assertEquals(AppError.NotFound("x"), r.errorOrNull())
    }

    @Test
    fun appCatchingNeverSwallowsCancellation() {
        assertFailsWith<CancellationException> { appCatching { throw CancellationException("cancel") } }
    }

    @Test
    fun getOrThrowRaisesTypedError() {
        val e = assertFailsWith<AppException> { AppResult.Err(AppError.Validation("bad")).getOrThrow() }
        assertEquals(AppError.Validation("bad"), e.error)
    }
}

class ContentSerializationTest {
    @Test
    fun plainTextRoundTrips() {
        val c = GhostContent.PlainText("Hello\nworld — ✓")
        assertEquals(c, decodeContent(encodeContent(c)))
    }

    @Test
    fun storedFormatHasStableDiscriminator() {
        assertTrue(encodeContent(GhostContent.PlainText("x")).contains("\"kind\":\"plain_text\""))
    }

    @Test
    fun unknownFutureContentDecodesAsUnsupportedInsteadOfCrashing() {
        assertIs<GhostContent.Unsupported>(decodeContent("""{"kind":"hologram_v9","frames":[1,2,3]}"""))
        assertIs<GhostContent.Unsupported>(decodeContent("not json"))
    }

    @Test
    fun unknownTypeKeyMapsToUnknown() {
        assertEquals(GhostObjectType.UNKNOWN, GhostObjectType.fromStorageKey("hologram"))
        GhostObjectType.entries.forEach { assertEquals(it, GhostObjectType.fromStorageKey(it.storageKey)) }
    }
}

class SettingsCodecTest {
    @Test
    fun roundTrip() {
        val s = AppSettings(DistanceUnit.IMPERIAL, 1_000, reduceMotion = true, attachLocationByDefault = false, verboseLogging = true, onboardingCompleted = true)
        assertEquals(s, AppSettingsCodec.decode(AppSettingsCodec.encode(s)))
    }

    @Test
    fun corruptValuesFallBackToDefaults() {
        val decoded = AppSettingsCodec.decode(
            mapOf(
                AppSettingsCodec.KEY_DISTANCE_UNIT to "parsecs",
                AppSettingsCodec.KEY_DISCOVERY_RADIUS to "-5",
                AppSettingsCodec.KEY_REDUCE_MOTION to "maybe",
                "unknown_future_key" to "x",
            ),
        )
        assertEquals(AppSettings(), decoded)
    }
}

class DistanceFormatterTest {
    @Test
    fun metric() {
        assertEquals("42 m", DistanceFormatter.format(42.4, DistanceUnit.METRIC))
        assertEquals("1.5 km", DistanceFormatter.format(1_499.0, DistanceUnit.METRIC))
    }

    @Test
    fun imperial() {
        assertEquals("328 ft", DistanceFormatter.format(100.0, DistanceUnit.IMPERIAL))
        assertEquals("1.0 mi", DistanceFormatter.format(1_609.344, DistanceUnit.IMPERIAL))
    }

    @Test
    fun compass() {
        assertEquals("N", DistanceFormatter.compassDirection(359.0))
        assertEquals("E", DistanceFormatter.compassDirection(91.0))
        assertEquals("SW", DistanceFormatter.compassDirection(225.0))
        assertEquals("N", DistanceFormatter.compassDirection(-10.0))
    }
}

class DiagnosticsLogBufferTest {
    @Test
    fun keepsOnlyTheNewestEntriesUpToCapacity() {
        val buffer = DiagnosticsLogBuffer(capacity = 3, clock = { Instant.fromEpochMilliseconds(0) })
        (1..5).forEach { buffer.log(Severity.Info, "m$it", "T", null) }
        assertEquals(listOf("m3", "m4", "m5"), buffer.entries.value.map { it.message })
        buffer.clear()
        assertTrue(buffer.entries.value.isEmpty())
    }

    @Test
    fun formatsThrowableSummary() {
        val buffer = DiagnosticsLogBuffer(clock = { Instant.fromEpochMilliseconds(0) })
        buffer.log(Severity.Error, "failed", "Db", IllegalStateException("disk full"))
        assertTrue(buffer.entries.value.single().format().contains("IllegalStateException: disk full"))
    }
}

class AppLifecycleTrackerTest {
    @Test
    fun countsForegroundSessionsAndIgnoresDuplicates() {
        val t = AppLifecycleTracker { Instant.fromEpochMilliseconds(1) }
        assertEquals(AppLifecycleState.NOT_STARTED, t.state.value)
        t.onForeground(); t.onForeground()
        assertEquals(1, t.foregroundSessions)
        t.onBackground(); t.onForeground()
        assertEquals(2, t.foregroundSessions)
        assertEquals(AppLifecycleState.FOREGROUND, t.state.value)
    }
}
