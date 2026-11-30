package com.ghostnotes.shared.domain.map

import kotlin.math.atan2
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * The Ghost Notes map style for the OpenMapTiles schema: a dark, quiet base so the user's own ghosts
 * and places stand out. Colours come from the app palette (#0D1216 background, #284635 / #4A6354
 * moss, #344552 slate).
 *
 * Styling is pure shared code: [MapStyle.style] turns a decoded [VectorTile] into [StyledTile]
 * buckets (one merged path per rule, so a tile is drawn with a few dozen draw calls however many
 * buildings it has) plus labels. The renderer only applies the camera transform.
 */
sealed class StyleRule(val id: String, val color: Long, val minZoom: Double) {
    /** Filled polygons. */
    class Fill(id: String, color: Long, minZoom: Double = 0.0) : StyleRule(id, color, minZoom)

    /**
     * Stroked lines. Width in dp at zoom 15, growing by 2^(0.75 × (zoom − 15)), clamped. [dashDp] is
     * an on/off pattern in dp, or null for a solid line.
     */
    class Line(
        id: String,
        color: Long,
        val widthAt15: Double,
        minZoom: Double = 0.0,
        val minWidth: Double = 0.4,
        val maxWidth: Double = 24.0,
        val dashDp: DoubleArray? = null,
        val growth: Double = 0.75,
    ) : StyleRule(id, color, minZoom) {
        fun widthDp(zoom: Double): Double = (widthAt15 * 2.0.pow(growth * (zoom - 15.0))).coerceIn(minWidth, maxWidth)
    }
}

enum class LabelKind { COUNTRY, STATE, CITY, TOWN, VILLAGE, SUBURB, NEIGHBOURHOOD, WATER, ROAD, POI }

/**
 * A text label at a world position. [angleDeg] is set for labels that follow a road (0 = along +x on
 * screen). Lower [priority] wins when labels collide.
 */
data class MapLabel(
    val text: String,
    val kind: LabelKind,
    val priority: Int,
    val world: WorldPoint,
    val minZoom: Double,
    val angleDeg: Double? = null,
)

/** A styled tile: ordered geometry buckets in tile units (0..extent), and labels. */
class StyledTile(
    val key: TileKey,
    val extent: Int,
    val buckets: List<Pair<StyleRule, List<FloatArray>>>,
    val labels: List<MapLabel>,
    val featureCount: Int,
)

object MapStyle {
    const val BACKGROUND = 0xFF0F151AL

    // Fills, bottom to top.
    private val farmland = StyleRule.Fill("landcover-farmland", 0xFF121C18L)
    private val wood = StyleRule.Fill("landcover-wood", 0xFF13231BL)
    private val grass = StyleRule.Fill("landcover-grass", 0xFF14241CL)
    private val wetland = StyleRule.Fill("landcover-wetland", 0xFF13211EL)
    private val sand = StyleRule.Fill("landcover-sand", 0xFF1A1D1BL)
    private val ice = StyleRule.Fill("landcover-ice", 0xFF1C252AL)
    private val residential = StyleRule.Fill("landuse-residential", 0xFF111920L, minZoom = 10.0)
    private val commercial = StyleRule.Fill("landuse-commercial", 0xFF131A20L, minZoom = 11.0)
    private val institutional = StyleRule.Fill("landuse-institutional", 0xFF141D22L, minZoom = 12.0)
    private val cemetery = StyleRule.Fill("landuse-cemetery", 0xFF14201AL, minZoom = 12.0)
    private val park = StyleRule.Fill("park", 0xFF15261DL)
    private val pitch = StyleRule.Fill("landuse-pitch", 0xFF16281FL, minZoom = 13.0)
    private val water = StyleRule.Fill("water", 0xFF12212CL)
    private val apron = StyleRule.Fill("aeroway-area", 0xFF161E24L, minZoom = 11.0)
    private val building = StyleRule.Fill("building", 0xFF19222AL, minZoom = 14.5)

    // Lines, bottom to top.
    private val stream = StyleRule.Line("waterway-stream", 0xFF16293AL, 0.9, minZoom = 13.0)
    private val river = StyleRule.Line("waterway-river", 0xFF16293AL, 2.2, minZoom = 8.0, minWidth = 0.8)
    private val runway = StyleRule.Line("aeroway-runway", 0xFF1E2830L, 6.0, minZoom = 11.0)
    private val buildingEdge = StyleRule.Line("building-edge", 0xFF222D35L, 0.6, minZoom = 16.0, growth = 0.0, minWidth = 0.6, maxWidth = 0.6)
    private val boundaryState = StyleRule.Line("boundary-state", 0xFF34434DL, 0.8, growth = 0.0, minWidth = 0.8, maxWidth = 0.8, dashDp = doubleArrayOf(4.0, 3.0))
    private val boundaryCountry = StyleRule.Line("boundary-country", 0xFF4A6354L, 1.2, growth = 0.0, minWidth = 1.2, maxWidth = 1.2, dashDp = doubleArrayOf(6.0, 3.0))
    private val tunnel = StyleRule.Line("road-tunnel", 0xFF1D272EL, 1.6, minZoom = 13.0, dashDp = doubleArrayOf(3.0, 2.0))
    private val path = StyleRule.Line("road-path", 0xFF33414BL, 0.9, minZoom = 14.5, minWidth = 0.6, maxWidth = 3.0, dashDp = doubleArrayOf(2.0, 1.5))
    private val service = StyleRule.Line("road-service", 0xFF28343DL, 1.1, minZoom = 14.0)
    private val minor = StyleRule.Line("road-minor", 0xFF2F3C46L, 1.8, minZoom = 12.5)
    private val tertiary = StyleRule.Line("road-tertiary", 0xFF384753L, 2.6, minZoom = 11.0)
    private val secondary = StyleRule.Line("road-secondary", 0xFF3E4F5CL, 3.0, minZoom = 9.0)
    private val primary = StyleRule.Line("road-primary", 0xFF3D5447L, 3.6, minZoom = 7.0)
    private val trunk = StyleRule.Line("road-trunk", 0xFF46604FL, 4.0, minZoom = 5.0, minWidth = 0.6)
    private val motorway = StyleRule.Line("road-motorway", 0xFF4F6B58L, 4.5, minZoom = 4.0, minWidth = 0.7)
    private val rail = StyleRule.Line("rail", 0xFF2C3741L, 1.2, minZoom = 10.0, minWidth = 0.6, maxWidth = 3.0, dashDp = doubleArrayOf(5.0, 3.0))
    private val ferry = StyleRule.Line("ferry", 0xFF24405AL, 1.0, minZoom = 9.0, growth = 0.0, minWidth = 1.0, maxWidth = 1.0, dashDp = doubleArrayOf(4.0, 4.0))

    /** Every rule in drawing order. */
    val rules: List<StyleRule> = listOf(
        farmland, wood, grass, wetland, sand, ice, residential, commercial, institutional, cemetery, park, pitch, water, apron,
        stream, river, runway, building, buildingEdge, boundaryState, boundaryCountry,
        tunnel, path, service, minor, tertiary, secondary, primary, trunk, motorway, rail, ferry,
    )
    private val order: Map<StyleRule, Int> = rules.withIndex().associate { it.value to it.index }

    fun style(key: TileKey, tile: VectorTile, includeBuildings: Boolean = true): StyledTile {
        val buckets = HashMap<StyleRule, ArrayList<FloatArray>>()
        val labels = ArrayList<MapLabel>()
        var count = 0
        fun add(rule: StyleRule, f: VectorFeature) {
            buckets.getOrPut(rule) { ArrayList() }.addAll(f.geometry)
        }
        var extent = 4096
        for (layer in tile.layers) {
            extent = layer.extent
            for (f in layer.features) {
                count++
                when (layer.name) {
                    "water" -> if (f.type == GeomType.POLYGON) add(water, f)
                    "landcover" -> if (f.type == GeomType.POLYGON) when (f.string("class")) {
                        "wood", "forest" -> add(wood, f)
                        "grass", "meadow", "scrub", "park" -> add(grass, f)
                        "farmland", "farm" -> add(farmland, f)
                        "wetland" -> add(wetland, f)
                        "sand", "rock" -> add(sand, f)
                        "ice", "glacier" -> add(ice, f)
                    }
                    "landuse" -> if (f.type == GeomType.POLYGON) when (f.string("class")) {
                        "residential", "suburb", "quarter", "neighbourhood" -> add(residential, f)
                        "commercial", "industrial", "retail", "garages", "railway", "military" -> add(commercial, f)
                        "school", "university", "college", "kindergarten", "hospital", "library", "bus_station" -> add(institutional, f)
                        "cemetery" -> add(cemetery, f)
                        "pitch", "stadium", "playground", "track", "zoo", "theme_park" -> add(pitch, f)
                    }
                    "park" -> if (f.type == GeomType.POLYGON) add(park, f)
                    "aeroway" -> when (f.type) {
                        GeomType.POLYGON -> add(apron, f)
                        GeomType.LINE -> if (f.string("class") == "runway") add(runway, f)
                        else -> Unit
                    }
                    "waterway" -> if (f.type == GeomType.LINE && f.string("brunnel") != "tunnel") {
                        if (f.string("class") == "river" || f.string("class") == "canal") add(river, f) else add(stream, f)
                    }
                    "building" -> if (includeBuildings && f.type == GeomType.POLYGON) { add(building, f); add(buildingEdge, f) }
                    "boundary" -> if (f.type == GeomType.LINE && (f.number("maritime") ?: 0.0) == 0.0) {
                        val level = f.number("admin_level") ?: 10.0
                        if (level <= 2) add(boundaryCountry, f) else if (level <= 4) add(boundaryState, f)
                    }
                    "transportation" -> if (f.type == GeomType.LINE) roadRule(f)?.let { add(it, f) }
                    "place" -> placeLabel(key, layer, f)?.let { labels += it }
                    "water_name" -> pointLabel(key, layer, f, LabelKind.WATER, 40, 11.0)?.let { labels += it }
                    "transportation_name" -> roadLabel(key, layer, f)?.let { labels += it }
                    "poi" -> poiLabel(key, layer, f)?.let { labels += it }
                }
            }
        }
        val ordered = buckets.entries.sortedBy { order[it.key] ?: Int.MAX_VALUE }.map { it.key to (it.value as List<FloatArray>) }
        return StyledTile(key, extent, ordered, labels, count)
    }

    private fun roadRule(f: VectorFeature): StyleRule? {
        val cls = f.string("class") ?: return null
        if (f.string("brunnel") == "tunnel" && cls != "rail" && cls != "transit") return tunnel
        return when (cls) {
            "motorway" -> motorway
            "trunk" -> trunk
            "primary" -> primary
            "secondary" -> secondary
            "tertiary" -> tertiary
            "minor", "residential", "unclassified", "living_street", "busway" -> minor
            "service", "raceway" -> service
            "path", "track", "pedestrian", "footway", "cycleway", "steps", "bridleway" -> path
            "rail", "transit" -> rail
            "ferry" -> ferry
            else -> null
        }
    }

    private fun world(key: TileKey, extent: Int, x: Float, y: Float): WorldPoint {
        val n = (1 shl key.z).toDouble()
        return WorldPoint((key.x + x / extent) / n, (key.y + y / extent) / n)
    }

    private fun inside(extent: Int, x: Float, y: Float) = x >= 0 && y >= 0 && x < extent && y < extent

    /** OpenMapTiles names: the local name, falling back to the Latin one. */
    private fun name(f: VectorFeature): String? =
        (f.string("name") ?: f.string("name:latin") ?: f.string("name_en"))?.trim()?.takeIf { it.isNotEmpty() && it.length <= 80 }

    private fun placeLabel(key: TileKey, layer: VectorLayer, f: VectorFeature): MapLabel? {
        if (f.type != GeomType.POINT) return null
        val text = name(f) ?: return null
        val p = f.geometry.firstOrNull()?.takeIf { it.size >= 2 } ?: return null
        // Labels are kept by the tile that contains the point, so neighbours do not repeat them.
        if (!inside(layer.extent, p[0], p[1])) return null
        val rank = (f.number("rank") ?: 10.0).toInt().coerceIn(0, 30)
        val (kind, base, minZoom) = when (f.string("class")) {
            "country" -> Triple(LabelKind.COUNTRY, 0, 2.0)
            "state", "province" -> Triple(LabelKind.STATE, 10, 5.0)
            "city" -> Triple(LabelKind.CITY, 20, 5.0)
            "town" -> Triple(LabelKind.TOWN, 30, 9.0)
            "village" -> Triple(LabelKind.VILLAGE, 50, 11.5)
            "suburb" -> Triple(LabelKind.SUBURB, 45, 11.5)
            "quarter", "neighbourhood" -> Triple(LabelKind.NEIGHBOURHOOD, 60, 13.5)
            "hamlet", "isolated_dwelling", "locality", "island", "islet" -> Triple(LabelKind.NEIGHBOURHOOD, 70, 14.0)
            else -> return null
        }
        return MapLabel(text, kind, base + rank, world(key, layer.extent, p[0], p[1]), minZoom)
    }

    private fun pointLabel(key: TileKey, layer: VectorLayer, f: VectorFeature, kind: LabelKind, priority: Int, minZoom: Double): MapLabel? {
        val text = name(f) ?: return null
        val part = f.geometry.firstOrNull() ?: return null
        if (part.size < 2) return null
        val mid = (part.size / 4) * 2
        val x = part[mid]
        val y = part[mid + 1]
        if (!inside(layer.extent, x, y)) return null
        return MapLabel(text, kind, priority, world(key, layer.extent, x, y), minZoom)
    }

    private fun roadLabel(key: TileKey, layer: VectorLayer, f: VectorFeature): MapLabel? {
        if (f.type != GeomType.LINE) return null
        val text = name(f) ?: return null
        val cls = f.string("class")
        val (priority, minZoom) = when (cls) {
            "motorway", "trunk" -> 80 to 12.0
            "primary" -> 85 to 13.0
            "secondary", "tertiary" -> 90 to 14.0
            "minor", "residential", "unclassified", "living_street", "service" -> 100 to 15.5
            "path", "pedestrian", "footway", "track" -> 110 to 16.5
            else -> 105 to 16.0
        }
        // The longest straight segment inside the tile carries the label.
        var best = -1.0
        var bx = 0f; var by = 0f; var angle = 0.0
        for (part in f.geometry) {
            var i = 0
            while (i + 3 < part.size) {
                val x0 = part[i]; val y0 = part[i + 1]; val x1 = part[i + 2]; val y1 = part[i + 3]
                val len = sqrt(((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0)).toDouble())
                val mx = (x0 + x1) / 2; val my = (y0 + y1) / 2
                if (len > best && inside(layer.extent, mx, my)) {
                    best = len; bx = mx; by = my
                    angle = atan2((y1 - y0).toDouble(), (x1 - x0).toDouble()) * 180.0 / kotlin.math.PI
                }
                i += 2
            }
        }
        // Too short to read along (a short segment would put the text across the road).
        if (best < layer.extent / 20.0) return null
        // Keep text upright.
        if (angle > 90) angle -= 180
        if (angle < -90) angle += 180
        return MapLabel(text, LabelKind.ROAD, priority, world(key, layer.extent, bx, by), minZoom, angleDeg = angle)
    }

    private fun poiLabel(key: TileKey, layer: VectorLayer, f: VectorFeature): MapLabel? {
        if (f.type != GeomType.POINT) return null
        val text = name(f) ?: return null
        val p = f.geometry.firstOrNull()?.takeIf { it.size >= 2 } ?: return null
        if (!inside(layer.extent, p[0], p[1])) return null
        val rank = (f.number("rank") ?: 30.0).toInt().coerceIn(0, 60)
        val minZoom = if (rank <= 5) 15.5 else if (rank <= 15) 16.5 else 17.5
        return MapLabel(text, LabelKind.POI, 120 + rank, world(key, layer.extent, p[0], p[1]), minZoom)
    }
}
