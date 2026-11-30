package com.ghostnotes.shared.domain.map

import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoMath
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

/*
 * The MAP layer uses spherical Web Mercator (EPSG:3857), like every web map, so tiles from any
 * standard XYZ server line up. Like GPS, this is the geographic layer: a map position is never an AR
 * position (see HybridPositioning.kt).
 *
 * "World" coordinates are normalised to [0, 1) on both axes: (0, 0) is the north-west corner of the
 * world at 85.05°N 180°W. Zoom follows the usual web-map convention: the world is 256 × 2^zoom units
 * ("map pixels", density-independent) wide at [zoom].
 */

data class WorldPoint(val x: Double, val y: Double)

data class GeoBounds(val south: Double, val west: Double, val north: Double, val east: Double) {
    init {
        require(south <= north) { "south > north" }
    }

    val center: GeoCoordinate get() = GeoCoordinate((south + north) / 2, (west + east) / 2)
    fun contains(c: GeoCoordinate): Boolean = c.latitude in south..north && c.longitude in west..east

    fun intersects(o: GeoBounds): Boolean = !(o.west > east || o.east < west || o.south > north || o.north < south)

    /** Width and height of the box in metres (measured through its centre). */
    fun sizeMeters(): Pair<Double, Double> {
        val c = center
        val w = GeoMath.distanceMeters(GeoCoordinate(c.latitude, west), GeoCoordinate(c.latitude, east))
        val h = GeoMath.distanceMeters(GeoCoordinate(south, c.longitude), GeoCoordinate(north, c.longitude))
        return w to h
    }

    companion object {
        fun around(points: List<GeoCoordinate>): GeoBounds? {
            if (points.isEmpty()) return null
            return GeoBounds(points.minOf { it.latitude }, points.minOf { it.longitude }, points.maxOf { it.latitude }, points.maxOf { it.longitude })
        }
    }
}

/** An XYZ tile ("slippy map" scheme: y grows southwards). */
data class TileKey(val z: Int, val x: Int, val y: Int) {
    init {
        require(z in 0..WebMercator.MAX_TILE_ZOOM_SUPPORTED) { "zoom $z" }
        val n = 1 shl z
        require(x in 0 until n && y in 0 until n) { "tile $z/$x/$y out of range" }
    }

    val parent: TileKey? get() = if (z == 0) null else TileKey(z - 1, x / 2, y / 2)

    /** The ancestor at zoom [level] (≤ z). */
    fun ancestorAt(level: Int): TileKey {
        require(level in 0..z)
        val d = z - level
        return TileKey(level, x shr d, y shr d)
    }

    val bounds: GeoBounds get() = WebMercator.tileBounds(this)
    override fun toString(): String = "$z/$x/$y"
}

object WebMercator {
    const val MAX_LATITUDE = 85.05112878
    /** Map-pixel size of one tile in the web convention (zoom 0 = 256 units). */
    const val TILE_SIZE = 256.0
    const val MAX_TILE_ZOOM_SUPPORTED = 22

    fun toWorld(c: GeoCoordinate): WorldPoint {
        val lat = c.latitude.coerceIn(-MAX_LATITUDE, MAX_LATITUDE) * PI / 180.0
        val x = (c.longitude + 180.0) / 360.0
        val y = (1.0 - ln(tan(lat) + 1.0 / cos(lat)) / PI) / 2.0
        return WorldPoint(x, y)
    }

    fun toGeo(p: WorldPoint): GeoCoordinate {
        val x = p.x - floor(p.x) // wrap around the antimeridian
        val lon = x * 360.0 - 180.0
        val n = PI - 2.0 * PI * p.y.coerceIn(0.0, 1.0)
        val lat = 180.0 / PI * atan(0.5 * (exp(n) - exp(-n)))
        return GeoCoordinate(lat.coerceIn(-90.0, 90.0), lon.coerceIn(-180.0, 180.0))
    }

    /** Map pixels the whole world spans at [zoom]. */
    fun worldSize(zoom: Double): Double = TILE_SIZE * 2.0.pow(zoom)

    /** Ground metres covered by one map pixel at [latitude] and [zoom]. */
    fun metersPerPixel(latitude: Double, zoom: Double): Double =
        cos(latitude.coerceIn(-MAX_LATITUDE, MAX_LATITUDE) * PI / 180.0) * 2 * PI * GeoMath.EARTH_RADIUS_M / worldSize(zoom)

    fun tileFor(c: GeoCoordinate, z: Int): TileKey {
        val w = toWorld(c)
        val n = 1 shl z
        return TileKey(z, (w.x * n).toInt().coerceIn(0, n - 1), (w.y * n).toInt().coerceIn(0, n - 1))
    }

    fun tileBounds(t: TileKey): GeoBounds {
        val n = (1 shl t.z).toDouble()
        val nw = toGeo(WorldPoint(t.x / n, t.y / n))
        val se = toGeo(WorldPoint((t.x + 1) / n, (t.y + 1) / n))
        // toGeo wraps x = 1.0 to -180; the east edge of the last column is +180.
        val east = if (t.x + 1 == (1 shl t.z)) 180.0 else se.longitude
        return GeoBounds(se.latitude, nw.longitude, nw.latitude, east)
    }

    /** Every tile at [z] that touches [bounds] (west ≤ east; boxes across the antimeridian are split by the caller). */
    fun tilesIn(bounds: GeoBounds, z: Int): List<TileKey> {
        val n = 1 shl z
        val nw = toWorld(GeoCoordinate(bounds.north.coerceIn(-90.0, 90.0), bounds.west))
        val se = toWorld(GeoCoordinate(bounds.south.coerceIn(-90.0, 90.0), bounds.east))
        val x0 = (nw.x * n).toInt().coerceIn(0, n - 1)
        val x1 = (se.x * n - 1e-12).toInt().coerceIn(0, n - 1)
        val y0 = (nw.y * n).toInt().coerceIn(0, n - 1)
        val y1 = (se.y * n - 1e-12).toInt().coerceIn(0, n - 1)
        val out = ArrayList<TileKey>()
        for (x in x0..maxOf(x0, x1)) for (y in y0..maxOf(y0, y1)) out += TileKey(z, x, y)
        return out
    }

    fun countTiles(bounds: GeoBounds, minZ: Int, maxZ: Int): Int {
        var total = 0
        for (z in minZ..maxZ) {
            val n = 1 shl z
            val nw = toWorld(GeoCoordinate(bounds.north, bounds.west))
            val se = toWorld(GeoCoordinate(bounds.south, bounds.east))
            val w = (se.x * n - 1e-12).toInt().coerceIn(0, n - 1) - (nw.x * n).toInt().coerceIn(0, n - 1) + 1
            val h = (se.y * n - 1e-12).toInt().coerceIn(0, n - 1) - (nw.y * n).toInt().coerceIn(0, n - 1) + 1
            total += maxOf(1, w) * maxOf(1, h)
        }
        return total
    }

    /** Circle of [radiusM] around [c] as a bounding box. */
    fun boundsAround(c: GeoCoordinate, radiusM: Double): GeoBounds {
        val n = GeoMath.destination(c, 0.0, radiusM).latitude
        val s = GeoMath.destination(c, 180.0, radiusM).latitude
        val dLon = radiusM / (111_320.0 * cos(c.latitude * PI / 180.0).coerceAtLeast(1e-6))
        return GeoBounds(s, (c.longitude - dLon).coerceAtLeast(-180.0), n, (c.longitude + dLon).coerceAtMost(180.0))
    }
}

/**
 * Where the map looks: a centre, a zoom and the viewport size in map pixels (dp). North is up.
 * Converts between geographic and screen positions; everything the map draws goes through here.
 */
data class MapCamera(
    val center: GeoCoordinate,
    val zoom: Double,
    val widthPx: Double,
    val heightPx: Double,
) {
    val centerWorld: WorldPoint = WebMercator.toWorld(center)
    val worldSize: Double = WebMercator.worldSize(zoom)

    fun toScreen(c: GeoCoordinate): Pair<Double, Double> = toScreen(WebMercator.toWorld(c))

    fun toScreen(w: WorldPoint): Pair<Double, Double> {
        var dx = w.x - centerWorld.x
        // Take the short way round the antimeridian.
        if (dx > 0.5) dx -= 1.0
        if (dx < -0.5) dx += 1.0
        return (dx * worldSize + widthPx / 2) to ((w.y - centerWorld.y) * worldSize + heightPx / 2)
    }

    fun toGeo(sx: Double, sy: Double): GeoCoordinate =
        WebMercator.toGeo(WorldPoint(centerWorld.x + (sx - widthPx / 2) / worldSize, centerWorld.y + (sy - heightPx / 2) / worldSize))

    /** Moves the map so the content follows a finger that moved by (dx, dy) screen pixels. */
    fun panBy(dx: Double, dy: Double): MapCamera {
        val w = WorldPoint(centerWorld.x - dx / worldSize, (centerWorld.y - dy / worldSize).coerceIn(0.0, 1.0))
        return copy(center = WebMercator.toGeo(w))
    }

    /** Zooms by [factor] (2 = one level in) keeping the point under (fx, fy) fixed on screen. */
    fun zoomAround(factor: Double, fx: Double, fy: Double, minZoom: Double = MIN_ZOOM, maxZoom: Double = MAX_ZOOM): MapCamera {
        val newZoom = (zoom + kotlin.math.log2(factor)).coerceIn(minZoom, maxZoom)
        val focus = WorldPoint(centerWorld.x + (fx - widthPx / 2) / worldSize, centerWorld.y + (fy - heightPx / 2) / worldSize)
        val newSize = WebMercator.worldSize(newZoom)
        val c = WorldPoint(focus.x - (fx - widthPx / 2) / newSize, (focus.y - (fy - heightPx / 2) / newSize).coerceIn(0.0, 1.0))
        return copy(center = WebMercator.toGeo(c), zoom = newZoom)
    }

    /** The visible area (may extend past ±180°; longitudes are clamped). */
    val visibleBounds: GeoBounds
        get() {
            val nw = toGeo(0.0, 0.0)
            val se = toGeo(widthPx, heightPx)
            val halfWidthDeg = widthPx / worldSize * 180.0
            val west = (center.longitude - halfWidthDeg).coerceAtLeast(-180.0)
            val east = (center.longitude + halfWidthDeg).coerceAtMost(180.0)
            return GeoBounds(se.latitude, west, nw.latitude, east)
        }

    val metersPerPixel: Double get() = WebMercator.metersPerPixel(center.latitude, zoom)

    /** Vector-tile zoom drawn at this camera: tiles are 512 map pixels, so one level below the web zoom. */
    fun tileZoom(maxTileZoom: Int = 14): Int = (floor(zoom).toInt() - 1).coerceIn(0, maxTileZoom)

    /** Tiles (at [tileZoom]) that cover the screen, nearest the centre first. */
    fun visibleTiles(maxTileZoom: Int = 14, marginPx: Double = 0.0): List<TileKey> {
        val z = tileZoom(maxTileZoom)
        val n = 1 shl z
        val tileWorld = 1.0 / n
        val x0 = floor((centerWorld.x - (widthPx / 2 + marginPx) / worldSize) / tileWorld).toInt()
        val x1 = floor((centerWorld.x + (widthPx / 2 + marginPx) / worldSize) / tileWorld).toInt()
        val y0 = floor((centerWorld.y - (heightPx / 2 + marginPx) / worldSize) / tileWorld).toInt().coerceAtLeast(0)
        val y1 = floor((centerWorld.y + (heightPx / 2 + marginPx) / worldSize) / tileWorld).toInt().coerceAtMost(n - 1)
        val out = LinkedHashSet<TileKey>()
        for (y in y0..y1) for (x in x0..x1) out += TileKey(z, ((x % n) + n) % n, y)
        val cx = centerWorld.x * n
        val cy = centerWorld.y * n
        return out.sortedBy { (it.x + 0.5 - cx).let { d -> d * d } + (it.y + 0.5 - cy).let { d -> d * d } }
    }

    /** Screen rectangle of a tile: left, top, size. (Wrapped tiles use the copy nearest the centre.) */
    fun tileRect(t: TileKey): Triple<Double, Double, Double> {
        val n = 1 shl t.z
        val (left, top) = toScreen(WorldPoint(t.x.toDouble() / n, t.y.toDouble() / n))
        return Triple(left, top, worldSize / n)
    }

    /** A camera that shows all of [bounds] with [paddingPx] around it. */
    fun fitting(bounds: GeoBounds, paddingPx: Double = 48.0, maxZoom: Double = 17.0): MapCamera {
        val nw = WebMercator.toWorld(GeoCoordinate(bounds.north, bounds.west))
        val se = WebMercator.toWorld(GeoCoordinate(bounds.south, bounds.east))
        val dx = (se.x - nw.x).coerceAtLeast(1e-9)
        val dy = (se.y - nw.y).coerceAtLeast(1e-9)
        val availW = (widthPx - 2 * paddingPx).coerceAtLeast(1.0)
        val availH = (heightPx - 2 * paddingPx).coerceAtLeast(1.0)
        val zx = kotlin.math.log2(availW / (dx * WebMercator.TILE_SIZE))
        val zy = kotlin.math.log2(availH / (dy * WebMercator.TILE_SIZE))
        val z = minOf(zx, zy, maxZoom).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val c = WebMercator.toGeo(WorldPoint((nw.x + se.x) / 2, (nw.y + se.y) / 2))
        return copy(center = c, zoom = z)
    }

    companion object {
        const val MIN_ZOOM = 2.0
        const val MAX_ZOOM = 20.0
    }
}

/** Distance from a point to a segment, in screen pixels (used for hit tests on drawn lines). */
internal fun sq(v: Double) = v * v

/** Bearing (°) as an angle for drawing, where 0° is up and angles grow clockwise. */
fun bearingToRadians(bearingDeg: Double): Double = bearingDeg * PI / 180.0

/** Unit vector of a bearing in screen space (y down). */
fun bearingVector(bearingDeg: Double): Pair<Double, Double> = sin(bearingToRadians(bearingDeg)) to -cos(bearingToRadians(bearingDeg))
