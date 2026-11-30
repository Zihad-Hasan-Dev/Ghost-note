package com.ghostnotes.shared.domain.map

import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import kotlin.math.floor

/** Something drawn on the map at a geographic position. */
data class MapPoint(val id: String, val coordinate: GeoCoordinate) {
    val world: WorldPoint = WebMercator.toWorld(coordinate)
}

/** One marker on screen: a single point, or a cluster of points that would overlap at this zoom. */
data class MapCluster(val members: List<MapPoint>, val world: WorldPoint) {
    val isSingle: Boolean get() = members.size == 1
    val size: Int get() = members.size
    val coordinate: GeoCoordinate get() = WebMercator.toGeo(world)
    val bounds: GeoBounds get() = GeoBounds.around(members.map { it.coordinate })!!

    /** True when the members are so close together that zooming in further cannot separate them. */
    fun inseparable(maxZoom: Double = MapCamera.MAX_ZOOM, radiusPx: Double = MarkerClusterer.DEFAULT_RADIUS_PX): Boolean {
        val b = bounds
        val nw = WebMercator.toWorld(GeoCoordinate(b.north, b.west))
        val se = WebMercator.toWorld(GeoCoordinate(b.south, b.east))
        val spanPx = maxOf(se.x - nw.x, se.y - nw.y) * WebMercator.worldSize(maxZoom)
        return spanPx < radiusPx
    }
}

/**
 * Greedy screen-space clustering: at a given zoom, points closer than [radiusPx] map pixels to an
 * earlier cluster's seed join it. A grid of [radiusPx] cells keeps it linear in the number of points.
 * Deterministic: points are visited in id order, so markers do not jump between frames.
 */
object MarkerClusterer {
    const val DEFAULT_RADIUS_PX = 44.0

    fun cluster(points: List<MapPoint>, zoom: Double, radiusPx: Double = DEFAULT_RADIUS_PX): List<MapCluster> {
        if (points.isEmpty()) return emptyList()
        val size = WebMercator.worldSize(zoom)
        val sorted = points.sortedBy { it.id }
        val px = DoubleArray(sorted.size) { sorted[it].world.x * size }
        val py = DoubleArray(sorted.size) { sorted[it].world.y * size }
        val grid = HashMap<Long, MutableList<Int>>()
        fun cellKey(cx: Long, cy: Long) = (cx shl 32) xor (cy and 0xFFFFFFFFL)
        for (i in sorted.indices) {
            val k = cellKey(floor(px[i] / radiusPx).toLong(), floor(py[i] / radiusPx).toLong())
            grid.getOrPut(k) { ArrayList() } += i
        }
        val assigned = BooleanArray(sorted.size)
        val r2 = radiusPx * radiusPx
        val out = ArrayList<MapCluster>()
        for (i in sorted.indices) {
            if (assigned[i]) continue
            assigned[i] = true
            val members = arrayListOf(i)
            val cx = floor(px[i] / radiusPx).toLong()
            val cy = floor(py[i] / radiusPx).toLong()
            for (dy in -1L..1L) for (dx in -1L..1L) {
                val cell = grid[cellKey(cx + dx, cy + dy)] ?: continue
                for (j in cell) {
                    if (assigned[j]) continue
                    val ddx = px[j] - px[i]
                    val ddy = py[j] - py[i]
                    if (ddx * ddx + ddy * ddy <= r2) { assigned[j] = true; members += j }
                }
            }
            val mx = members.sumOf { sorted[it].world.x } / members.size
            val my = members.sumOf { sorted[it].world.y } / members.size
            out += MapCluster(members.map { sorted[it] }, WorldPoint(mx, my))
        }
        return out
    }
}
