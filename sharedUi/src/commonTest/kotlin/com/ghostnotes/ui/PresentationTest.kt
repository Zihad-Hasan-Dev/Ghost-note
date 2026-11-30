package com.ghostnotes.ui

import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.platform.PermissionStatus
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.Tone
import com.ghostnotes.ui.navigation.TopLevelDestination
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class PresentationTest {
    @Test
    fun coordinatesUseHemisphereSuffixes() {
        assertEquals("23.78080°N  90.27920°E", Presentation.coordinate(GeoCoordinate(23.7808, 90.2792)))
        assertEquals("33.86880°S  151.20930°E", Presentation.coordinate(GeoCoordinate(-33.8688, 151.2093)))
        assertEquals("0.00000°N  0.05000°W", Presentation.coordinate(GeoCoordinate(0.0, -0.05)))
    }

    @Test
    fun bytesAreHumanReadable() {
        assertEquals("512 B", Presentation.bytes(512))
        assertEquals("1.5 KB", Presentation.bytes(1_536))
        assertEquals("3.0 MB", Presentation.bytes(3L * 1024 * 1024))
        assertEquals("—", Presentation.bytes(null))
    }

    @Test
    fun relativeTimes() {
        val utc = TimeZone.UTC
        val now = Instant.parse("2026-11-29T15:00:00Z")
        assertEquals("Just now", Presentation.relative(now - 10.seconds, now, utc))
        assertEquals("5 min ago", Presentation.relative(now - 5.minutes, now, utc))
        assertEquals("Today 12:00", Presentation.relative(now - 3.hours, now, utc))
        assertEquals("28 Nov 2026, 15:00", Presentation.relative(now - 24.hours, now, utc))
    }

    @Test
    fun permissionTones() {
        assertEquals(Tone.POSITIVE, Presentation.permission(PermissionStatus.GRANTED).second)
        assertEquals(Tone.NEGATIVE, Presentation.permission(PermissionStatus.DENIED_PERMANENTLY).second)
    }

    @Test
    fun everyTypeHasALabel() {
        GhostObjectType.entries.forEach { assertTrue(Presentation.typeLabel(it).isNotBlank()) }
    }

    @Test
    fun fivePrimaryDestinationsInOrder() {
        assertEquals(listOf("Explore", "Map", "Create", "Library", "Settings"), TopLevelDestination.entries.map { it.label })
    }
}
