package com.ghostnotes.shared.domain

import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoMath
import com.ghostnotes.shared.domain.spatial.Geohash
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GeoMathTest {
    @Test
    fun distanceBetweenKnownCitiesIsCorrect() {
        val london = GeoCoordinate(51.5007, -0.1246)
        val paris = GeoCoordinate(48.8584, 2.2945)
        val d = GeoMath.distanceMeters(london, paris)
        assertTrue(abs(d - 340_500) < 2_000, "London–Paris should be ~340.5 km, was $d")
    }

    @Test
    fun distanceToSelfIsZero() {
        val p = GeoCoordinate(23.8103, 90.4125)
        assertEquals(0.0, GeoMath.distanceMeters(p, p), 1e-9)
    }

    @Test
    fun bearingCardinalDirections() {
        val o = GeoCoordinate(0.0, 0.0)
        assertEquals(0.0, GeoMath.initialBearingDeg(o, GeoCoordinate(1.0, 0.0)), 1e-6)
        assertEquals(90.0, GeoMath.initialBearingDeg(o, GeoCoordinate(0.0, 1.0)), 1e-6)
        assertEquals(180.0, GeoMath.initialBearingDeg(o, GeoCoordinate(-1.0, 0.0)), 1e-6)
        assertEquals(270.0, GeoMath.initialBearingDeg(o, GeoCoordinate(0.0, -1.0)), 1e-6)
    }

    @Test
    fun destinationRoundTripsWithDistanceAndBearing() {
        val origin = GeoCoordinate(40.7128, -74.0060)
        for (bearing in listOf(0.0, 45.0, 133.0, 250.0, 359.0)) {
            val dest = GeoMath.destination(origin, bearing, 1_234.0)
            assertEquals(1_234.0, GeoMath.distanceMeters(origin, dest), 0.5)
        }
    }

    @Test
    fun destinationWrapsAcrossAntimeridian() {
        val dest = GeoMath.destination(GeoCoordinate(0.0, 179.9999), 90.0, 1_000.0)
        assertTrue(dest.longitude < -179.99, "expected wrap to negative longitude, was ${dest.longitude}")
    }

    @Test
    fun invalidCoordinatesAreRejected() {
        assertFailsWith<IllegalArgumentException> { GeoCoordinate(91.0, 0.0) }
        assertFailsWith<IllegalArgumentException> { GeoCoordinate(0.0, -181.0) }
    }
}

class GeohashTest {
    @Test
    fun encodesReferenceVector() {
        // Standard published example (Jutland, Denmark).
        assertEquals("u4pruydqqvj", Geohash.encode(GeoCoordinate(57.64911, 10.40744), 11))
    }

    @Test
    fun boundsContainEncodedPoint() {
        val rnd = Random(42)
        repeat(500) {
            val c = GeoCoordinate(rnd.nextDouble(-89.0, 89.0), rnd.nextDouble(-179.0, 179.0))
            val b = Geohash.bounds(Geohash.encode(c, 9))
            assertTrue(c.latitude in b.minLat..b.maxLat && c.longitude in b.minLon..b.maxLon)
        }
    }

    @Test
    fun cellSizesMatchSpecification() {
        val (lat5, lon5) = Geohash.cellSizeDegrees(5)
        assertEquals(180.0 / 4096, lat5, 1e-12)
        assertEquals(360.0 / 8192, lon5, 1e-12)
    }

    @Test
    fun smallerRadiusGivesFinerPrecision() {
        assertTrue(Geohash.precisionForRadius(20.0) > Geohash.precisionForRadius(2_000.0))
        assertTrue(Geohash.precisionForRadius(5_000_000.0) == 1)
    }

    @Test
    fun coveringCellsIncludeEveryPointInsideRadius() {
        // The core guarantee of geographic discovery: no saved object inside the radius may be missed.
        val rnd = Random(7)
        val centres = listOf(
            GeoCoordinate(23.8103, 90.4125), // Dhaka
            GeoCoordinate(64.1466, -21.9426), // Reykjavík (high latitude, narrow cells)
            GeoCoordinate(-33.8688, 151.2093), // Sydney
            GeoCoordinate(0.0001, 179.9995), // antimeridian
        )
        for (centre in centres) for (radius in listOf(30.0, 250.0, 1_000.0, 5_000.0)) {
            val cells = Geohash.coveringCells(centre, radius)
            repeat(300) {
                val p = GeoMath.destination(centre, rnd.nextDouble(0.0, 360.0), rnd.nextDouble(0.0, radius))
                val hash = Geohash.encode(p)
                assertTrue(cells.any { hash.startsWith(it) }, "point at ${GeoMath.distanceMeters(centre, p)} m missed for r=$radius at $centre")
            }
        }
    }
}
