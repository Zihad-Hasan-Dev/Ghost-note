package com.ghostnotes.shared.domain.spatial

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * GEOGRAPHIC LAYER. A WGS-84 position from GNSS or network location.
 *
 * It is accurate to a few metres at best. It is only used for **discovery**: finding which saved
 * objects are near the user. It is never used to place content in the camera view. That is the
 * job of the spatial layer ([Pose], [SpatialAnchorRef]), and the two coordinate systems are kept
 * apart on purpose.
 */
@Serializable
data class GeoCoordinate(val latitude: Double, val longitude: Double) {
    init {
        require(latitude in -90.0..90.0) { "latitude out of range: $latitude" }
        require(longitude in -180.0..180.0) { "longitude out of range: $longitude" }
    }
}

@Serializable
enum class LocationSource { GNSS, FUSED, NETWORK, MANUAL, UNKNOWN }

/** One location fix, with its reported accuracy. */
@Serializable
data class GeoFix(
    val coordinate: GeoCoordinate,
    /** Radius of 68% confidence, in metres, as reported by the platform. */
    val horizontalAccuracyM: Double,
    val altitudeM: Double? = null,
    val verticalAccuracyM: Double? = null,
    val bearingDeg: Double? = null,
    val speedMps: Double? = null,
    val timestampMillis: Long,
    val source: LocationSource = LocationSource.UNKNOWN,
)

object GeoMath {
    const val EARTH_RADIUS_M = 6_371_008.8

    private fun Double.toRad() = this * PI / 180.0
    private fun Double.toDeg() = this * 180.0 / PI

    /** Great-circle distance using the haversine formula, in metres. */
    fun distanceMeters(a: GeoCoordinate, b: GeoCoordinate): Double {
        val dLat = (b.latitude - a.latitude).toRad()
        val dLon = (b.longitude - a.longitude).toRad()
        val h = sin(dLat / 2).let { it * it } +
            cos(a.latitude.toRad()) * cos(b.latitude.toRad()) * sin(dLon / 2).let { it * it }
        return 2 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** Initial bearing from [from] to [to], in degrees clockwise from true north, in [0, 360). */
    fun initialBearingDeg(from: GeoCoordinate, to: GeoCoordinate): Double {
        val phi1 = from.latitude.toRad()
        val phi2 = to.latitude.toRad()
        val dLon = (to.longitude - from.longitude).toRad()
        val y = sin(dLon) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
        return (atan2(y, x).toDeg() + 360.0) % 360.0
    }

    /** The point reached by travelling [distanceM] from [origin] along [bearingDeg]. */
    fun destination(origin: GeoCoordinate, bearingDeg: Double, distanceM: Double): GeoCoordinate {
        val delta = distanceM / EARTH_RADIUS_M
        val theta = bearingDeg.toRad()
        val phi1 = origin.latitude.toRad()
        val lambda1 = origin.longitude.toRad()
        val phi2 = asin(sin(phi1) * cos(delta) + cos(phi1) * sin(delta) * cos(theta))
        val lambda2 = lambda1 + atan2(sin(theta) * sin(delta) * cos(phi1), cos(delta) - sin(phi1) * sin(phi2))
        val lon = ((lambda2.toDeg() + 540.0) % 360.0) - 180.0
        return GeoCoordinate(phi2.toDeg().coerceIn(-90.0, 90.0), lon)
    }
}

/**
 * Standard base-32 geohash. Each saved placement stores its geohash, so "what is near me" becomes
 * an indexed prefix lookup followed by an exact distance filter, instead of a full table scan.
 */
object Geohash {
    private const val BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz"

    const val STORAGE_PRECISION = 9

    fun encode(c: GeoCoordinate, precision: Int = STORAGE_PRECISION): String {
        require(precision in 1..12)
        var latRange = -90.0 to 90.0
        var lonRange = -180.0 to 180.0
        val sb = StringBuilder()
        var bit = 0
        var ch = 0
        var even = true
        while (sb.length < precision) {
            if (even) {
                val mid = (lonRange.first + lonRange.second) / 2
                if (c.longitude >= mid) { ch = ch or (1 shl (4 - bit)); lonRange = mid to lonRange.second } else lonRange = lonRange.first to mid
            } else {
                val mid = (latRange.first + latRange.second) / 2
                if (c.latitude >= mid) { ch = ch or (1 shl (4 - bit)); latRange = mid to latRange.second } else latRange = latRange.first to mid
            }
            even = !even
            if (bit < 4) bit++ else { sb.append(BASE32[ch]); bit = 0; ch = 0 }
        }
        return sb.toString()
    }

    data class Bounds(val minLat: Double, val maxLat: Double, val minLon: Double, val maxLon: Double) {
        val center: GeoCoordinate get() = GeoCoordinate((minLat + maxLat) / 2, (minLon + maxLon) / 2)
    }

    fun bounds(hash: String): Bounds {
        var latRange = -90.0 to 90.0
        var lonRange = -180.0 to 180.0
        var even = true
        for (c in hash) {
            val idx = BASE32.indexOf(c)
            require(idx >= 0) { "invalid geohash char '$c'" }
            for (b in 4 downTo 0) {
                val on = (idx shr b) and 1 == 1
                if (even) {
                    val mid = (lonRange.first + lonRange.second) / 2
                    lonRange = if (on) mid to lonRange.second else lonRange.first to mid
                } else {
                    val mid = (latRange.first + latRange.second) / 2
                    latRange = if (on) mid to latRange.second else latRange.first to mid
                }
                even = !even
            }
        }
        return Bounds(latRange.first, latRange.second, lonRange.first, lonRange.second)
    }

    /** Cell size in degrees (latitude span, longitude span) at [precision]. */
    fun cellSizeDegrees(precision: Int): Pair<Double, Double> {
        val bits = precision * 5
        val lonBits = (bits + 1) / 2
        val latBits = bits / 2
        return (180.0 / (1L shl latBits)) to (360.0 / (1L shl lonBits))
    }

    /**
     * Picks the finest precision whose cells are at least [radiusM] tall and wide at [latitude],
     * so the 3×3 block of cells around the centre always covers the whole search circle.
     * Cells get narrower towards the poles, which is why the latitude matters.
     */
    fun precisionForRadius(radiusM: Double, latitude: Double = 0.0): Int {
        val metersPerDegLat = 111_320.0
        val cosLat = cos(latitude * PI / 180.0).coerceAtLeast(1e-6)
        val neededLat = radiusM / metersPerDegLat
        val neededLon = radiusM / (metersPerDegLat * cosLat)
        for (p in 12 downTo 1) {
            val (latDeg, lonDeg) = cellSizeDegrees(p)
            if (latDeg >= neededLat && lonDeg >= neededLon) return p
        }
        return 1
    }

    /**
     * Geohash prefixes that together cover a circle of [radiusM] around [center]: the centre cell
     * and its 8 neighbours at a precision chosen by [precisionForRadius]. Results can include
     * points outside the circle, so callers must still filter by exact distance.
     */
    fun coveringCells(center: GeoCoordinate, radiusM: Double): Set<String> {
        val precision = precisionForRadius(radiusM, center.latitude)
        val b = bounds(encode(center, precision))
        val dLat = b.maxLat - b.minLat
        val dLon = b.maxLon - b.minLon
        val c = b.center
        val cells = LinkedHashSet<String>()
        for (dy in -1..1) for (dx in -1..1) {
            val lat = (c.latitude + dy * dLat).coerceIn(-89.999999, 89.999999)
            var lon = c.longitude + dx * dLon
            if (lon > 180) lon -= 360
            if (lon < -180) lon += 360
            cells += encode(GeoCoordinate(lat, lon), precision)
        }
        return cells
    }
}
