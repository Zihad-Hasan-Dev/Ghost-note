package com.ghostnotes.shared.domain

import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppInfo
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.Platform
import com.ghostnotes.shared.domain.map.ArStatusFilter
import com.ghostnotes.shared.domain.map.GeoBounds
import com.ghostnotes.shared.domain.map.GeomType
import com.ghostnotes.shared.domain.map.GuidePhase
import com.ghostnotes.shared.domain.map.GuidanceModel
import com.ghostnotes.shared.domain.map.LabelKind
import com.ghostnotes.shared.domain.map.MapCamera
import com.ghostnotes.shared.domain.map.MapFilter
import com.ghostnotes.shared.domain.map.MapGhost
import com.ghostnotes.shared.domain.map.MapPoint
import com.ghostnotes.shared.domain.map.MapQuery
import com.ghostnotes.shared.domain.map.MapSearch
import com.ghostnotes.shared.domain.map.MapSearchResult
import com.ghostnotes.shared.domain.map.MapStyle
import com.ghostnotes.shared.domain.map.MapTileService
import com.ghostnotes.shared.domain.map.MapTileStore
import com.ghostnotes.shared.domain.map.MarkerClusterer
import com.ghostnotes.shared.domain.map.MvtFormatException
import com.ghostnotes.shared.domain.map.NetworkHealth
import com.ghostnotes.shared.domain.map.OfflineRegion
import com.ghostnotes.shared.domain.map.PlaceName
import com.ghostnotes.shared.domain.map.PlaceNameIndex
import com.ghostnotes.shared.domain.map.RegionStatus
import com.ghostnotes.shared.domain.map.SourceTemplate
import com.ghostnotes.shared.domain.map.StoredTile
import com.ghostnotes.shared.domain.map.StyleRule
import com.ghostnotes.shared.domain.map.TileKey
import com.ghostnotes.shared.domain.map.TileOutcome
import com.ghostnotes.shared.domain.map.TileStorageUsage
import com.ghostnotes.shared.domain.map.VectorTile
import com.ghostnotes.shared.domain.map.WebMercator
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.places.GhostCollection
import com.ghostnotes.shared.domain.places.LocationCategory
import com.ghostnotes.shared.domain.places.LocationGroup
import com.ghostnotes.shared.domain.places.LocationVisit
import com.ghostnotes.shared.domain.places.NewSavedLocation
import com.ghostnotes.shared.domain.places.SavedLocation
import com.ghostnotes.shared.domain.places.SavedLocationRepository
import com.ghostnotes.shared.domain.places.VisitEvent
import com.ghostnotes.shared.domain.places.VisitRepository
import com.ghostnotes.shared.domain.places.VisitSummary
import com.ghostnotes.shared.domain.places.VisitTracker
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.settings.AppSettingsCodec
import com.ghostnotes.shared.domain.map.MapLayer
import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.GeoMath
import com.ghostnotes.shared.platform.HttpClient
import com.ghostnotes.shared.platform.HttpResponse
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

private val dhaka = GeoCoordinate(23.7808, 90.2792)

class WebMercatorTest {
    @Test fun worldRoundTrip() {
        for (c in listOf(dhaka, GeoCoordinate(0.0, 0.0), GeoCoordinate(-33.86, 151.21), GeoCoordinate(64.1, -21.9), GeoCoordinate(51.5, -0.12))) {
            val back = WebMercator.toGeo(WebMercator.toWorld(c))
            assertTrue(abs(back.latitude - c.latitude) < 1e-9 && abs(back.longitude - c.longitude) < 1e-9, "$c → $back")
        }
    }

    @Test fun tileForKnownPlace() {
        // The fixture tile fetched from OpenFreeMap for this point is 14/12300/7077.
        assertEquals(TileKey(14, 12300, 7077), WebMercator.tileFor(dhaka, 14))
        assertTrue(WebMercator.tileBounds(TileKey(14, 12300, 7077)).contains(dhaka))
        assertEquals(TileKey(13, 6150, 3538), TileKey(14, 12300, 7077).parent)
        assertEquals(TileKey(0, 0, 0), TileKey(14, 12300, 7077).ancestorAt(0))
    }

    @Test fun tileCountsMatchTileLists() {
        val b = WebMercator.boundsAround(dhaka, 3_000.0)
        val listed = (10..14).sumOf { WebMercator.tilesIn(b, it).size }
        assertEquals(listed, WebMercator.countTiles(b, 10, 14))
        // Every point of the box is in one of the listed tiles.
        val keys = WebMercator.tilesIn(b, 14).toSet()
        for (lat in listOf(b.south + 1e-6, b.center.latitude, b.north - 1e-6)) for (lon in listOf(b.west + 1e-6, b.center.longitude, b.east - 1e-6)) {
            assertTrue(WebMercator.tileFor(GeoCoordinate(lat, lon), 14) in keys)
        }
    }

    @Test fun metersPerPixelAtTheEquator() {
        // Zoom 0: the equator (on the same sphere the distances use) over 256 map pixels.
        val equator = 2 * kotlin.math.PI * GeoMath.EARTH_RADIUS_M
        assertEquals(equator / 256, WebMercator.metersPerPixel(0.0, 0.0), 1e-6)
        assertEquals(equator / 256 / 2, WebMercator.metersPerPixel(60.0, 0.0), 1e-3)
        assertEquals(equator / 256 / 65_536, WebMercator.metersPerPixel(0.0, 16.0), 1e-9)
    }

    @Test fun cameraScreenRoundTripPanAndZoom() {
        val cam = MapCamera(dhaka, 16.0, 393.0, 700.0)
        val (cx, cy) = cam.toScreen(dhaka)
        assertTrue(abs(cx - 196.5) < 1e-6 && abs(cy - 350.0) < 1e-6)
        val p = cam.toGeo(50.0, 80.0)
        val (sx, sy) = cam.toScreen(p)
        assertTrue(abs(sx - 50.0) < 1e-6 && abs(sy - 80.0) < 1e-6)

        // Dragging moves content with the finger.
        val panned = cam.panBy(100.0, -40.0)
        val (px, py) = panned.toScreen(dhaka)
        assertTrue(abs(px - 296.5) < 1e-6 && abs(py - 310.0) < 1e-6)

        // Zooming keeps the point under the fingers fixed.
        val focus = cam.toGeo(300.0, 120.0)
        val zoomed = cam.zoomAround(2.0, 300.0, 120.0)
        assertEquals(17.0, zoomed.zoom, 1e-9)
        val (zx, zy) = zoomed.toScreen(focus)
        assertTrue(abs(zx - 300.0) < 1e-6 && abs(zy - 120.0) < 1e-6)
        assertEquals(MapCamera.MAX_ZOOM, cam.zoomAround(1e9, 0.0, 0.0).zoom)
    }

    @Test fun visibleTilesCoverTheScreen() {
        val cam = MapCamera(dhaka, 15.5, 393.0, 852.0)
        assertEquals(14, cam.tileZoom())
        val tiles = cam.visibleTiles().toSet()
        for ((x, y) in listOf(0.0 to 0.0, 393.0 to 0.0, 0.0 to 852.0, 393.0 to 852.0, 196.0 to 426.0)) {
            assertTrue(WebMercator.tileFor(cam.toGeo(x, y), 14) in tiles, "corner $x,$y")
        }
        assertEquals(WebMercator.tileFor(dhaka, 14), cam.visibleTiles().first(), "nearest the centre first")
        // Over zoom 15 the tiles stay at 14 and are drawn larger (vector data has no zoom 15+).
        assertEquals(14, MapCamera(dhaka, 19.0, 393.0, 852.0).tileZoom())
    }

    @Test fun antimeridianTakesTheShortWay() {
        val cam = MapCamera(GeoCoordinate(0.0, 179.9), 10.0, 400.0, 400.0)
        val (x, _) = cam.toScreen(GeoCoordinate(0.0, -179.9))
        assertTrue(x > 200 && x < 400, "east of the centre, on screen: $x")
    }

    @Test fun fittingShowsTheWholeBox() {
        val b = GeoBounds(23.70, 90.30, 23.85, 90.45)
        val cam = MapCamera(dhaka, 3.0, 400.0, 800.0).fitting(b, paddingPx = 40.0)
        val (x0, y0) = cam.toScreen(GeoCoordinate(b.north, b.west))
        val (x1, y1) = cam.toScreen(GeoCoordinate(b.south, b.east))
        assertTrue(x0 >= 39.0 && y0 >= 39.0 && x1 <= 361.0 && y1 <= 761.0)
    }
}

/** A tiny protobuf writer, to build vector tiles in tests. */
internal class Pb {
    private val out = ArrayList<Byte>()
    fun varint(v: Long): Pb { var x = v; while (true) { if (x and 0x7FL.inv() == 0L) { out += x.toByte(); return this }; out += ((x and 0x7F) or 0x80).toByte(); x = x ushr 7 } }
    fun tag(field: Int, wire: Int) = varint(((field shl 3) or wire).toLong())
    fun bytes(field: Int, b: ByteArray) = tag(field, 2).varint(b.size.toLong()).also { b.forEach { out += it } }
    fun string(field: Int, s: String) = bytes(field, s.encodeToByteArray())
    fun uint(field: Int, v: Long) = tag(field, 0).varint(v)
    fun packed(field: Int, v: IntArray) = bytes(field, Pb().also { p -> v.forEach { p.varint(it.toLong() and 0xFFFFFFFFL) } }.build())
    fun build() = out.toByteArray()

    companion object {
        fun cmd(id: Int, count: Int) = (id and 7) or (count shl 3)
        fun zz(n: Int) = (n shl 1) xor (n shr 31)
        /** MoveTo + LineTo… (+ ClosePath) from absolute points. */
        fun geom(points: List<Pair<Int, Int>>, close: Boolean): IntArray {
            val g = ArrayList<Int>()
            var x = 0; var y = 0
            g += cmd(1, 1); g += zz(points[0].first - x); g += zz(points[0].second - y); x = points[0].first; y = points[0].second
            if (points.size > 1) {
                g += cmd(2, points.size - 1)
                for (p in points.drop(1)) { g += zz(p.first - x); g += zz(p.second - y); x = p.first; y = p.second }
            }
            if (close) g += cmd(7, 1)
            return g.toIntArray()
        }
        fun feature(type: Int, tags: IntArray, geometry: IntArray, id: Long = 1) =
            Pb().uint(1, id).packed(2, tags).uint(3, type.toLong()).packed(4, geometry).build()
        fun layer(name: String, keys: List<String>, values: List<Any>, features: List<ByteArray>, extent: Int = 4096): ByteArray {
            val p = Pb().uint(15, 2).string(1, name)
            features.forEach { p.bytes(2, it) }
            keys.forEach { p.string(3, it) }
            values.forEach { v ->
                p.bytes(4, when (v) {
                    is String -> Pb().string(1, v).build()
                    is Long -> Pb().uint(5, v).build()
                    is Boolean -> Pb().uint(7, if (v) 1 else 0).build()
                    else -> error("unsupported $v")
                })
            }
            p.uint(5, extent.toLong())
            return p.build()
        }
        fun tile(vararg layers: ByteArray) = Pb().also { p -> layers.forEach { p.bytes(3, it) } }.build()
    }
}

/** A synthetic tile: a lake, a primary road with a name, a footpath, a village label, a park, a building. */
internal fun sampleTile(): ByteArray = Pb.tile(
    Pb.layer("water", listOf("class"), listOf("lake"), listOf(Pb.feature(3, intArrayOf(0, 0), Pb.geom(listOf(100 to 100, 900 to 100, 900 to 900, 100 to 900), close = true)))),
    Pb.layer(
        "transportation", listOf("class"), listOf("primary", "path"),
        listOf(
            Pb.feature(2, intArrayOf(0, 0), Pb.geom(listOf(0 to 2000, 4096 to 2100), close = false), id = 2),
            Pb.feature(2, intArrayOf(0, 1), Pb.geom(listOf(500 to 500, 600 to 3000), close = false), id = 3),
        ),
    ),
    Pb.layer("transportation_name", listOf("name", "class"), listOf("Mirpur Road", "primary"), listOf(Pb.feature(2, intArrayOf(0, 0, 1, 1), Pb.geom(listOf(3000 to 2050, 0 to 2000), close = false)))),
    Pb.layer(
        "place", listOf("name", "class", "rank"), listOf("Gabtoli", "village", 5L, "Outside", "town"),
        listOf(
            Pb.feature(1, intArrayOf(0, 0, 1, 1, 2, 2), Pb.geom(listOf(2000 to 1000), close = false)),
            // Outside the tile (in the buffer): the neighbour tile owns this label.
            Pb.feature(1, intArrayOf(0, 3, 1, 4), Pb.geom(listOf(-50 to 1000), close = false), id = 9),
        ),
    ),
    Pb.layer("park", emptyList(), emptyList(), listOf(Pb.feature(3, intArrayOf(), Pb.geom(listOf(2000 to 2000, 3000 to 2000, 3000 to 3000), close = true)))),
    Pb.layer("building", emptyList(), emptyList(), listOf(Pb.feature(3, intArrayOf(), Pb.geom(listOf(10 to 10, 20 to 10, 20 to 20), close = true)))),
    Pb.layer("unknown_layer", listOf("x"), listOf("y"), listOf(Pb.feature(1, intArrayOf(0, 0), Pb.geom(listOf(1 to 1), close = false)))),
)

class VectorTileTest {
    @Test fun decodesLayersTagsAndGeometry() {
        val t = VectorTile.decode(sampleTile())
        assertEquals(listOf("water", "transportation", "transportation_name", "place", "park", "building", "unknown_layer"), t.layers.map { it.name })
        val water = t.layer("water")!!.features.single()
        assertEquals(GeomType.POLYGON, water.type)
        assertEquals("lake", water.string("class"))
        assertEquals(listOf(100f, 100f, 900f, 100f, 900f, 900f, 100f, 900f), water.geometry.single().toList())
        val place = t.layer("place")!!.features.first()
        assertEquals(5.0, place.number("rank"))
        assertEquals(mapOf("name" to "Gabtoli", "class" to "village", "rank" to 5L), place.properties())
        // Negative coordinates (the tile buffer) decode through zigzag.
        assertEquals(listOf(-50f, 1000f), t.layer("place")!!.features[1].geometry.single().toList())
        assertEquals(4096, t.layer("water")!!.extent)
    }

    @Test fun emptyBytesAreAnEmptyTile() {
        assertTrue(VectorTile.decode(ByteArray(0)).layers.isEmpty())
    }

    @Test fun rejectsBrokenData() {
        val good = sampleTile()
        assertFailsWith<MvtFormatException> { VectorTile.decode(good.copyOf(good.size / 2)) }
        assertFailsWith<MvtFormatException> { VectorTile.decode(byteArrayOf(0x1a, 0x7f, 0x01)) }
    }

    @Test fun styleBucketsLabelsAndOrder() {
        val key = TileKey(14, 12300, 7076)
        val s = MapStyle.style(key, VectorTile.decode(sampleTile()))
        val ids = s.buckets.map { it.first.id }
        assertTrue(ids.containsAll(listOf("water", "road-primary", "road-path", "park", "building", "building-edge")), "$ids")
        // Drawing order follows the style: parks and water below roads, roads below nothing else.
        assertTrue(ids.indexOf("park") < ids.indexOf("water") || ids.indexOf("water") < ids.indexOf("road-primary"))
        assertTrue(ids.indexOf("water") < ids.indexOf("road-primary"))
        assertTrue(ids.indexOf("building") < ids.indexOf("road-path"))
        assertEquals(MapStyle.rules.filter { it.id in ids }.map { it.id }, ids, "buckets are in style order")

        // The village inside the tile is labelled; the one in the buffer is left to its own tile.
        val places = s.labels.filter { it.kind == LabelKind.VILLAGE || it.kind == LabelKind.TOWN }
        assertEquals(listOf("Gabtoli"), places.map { it.text })
        assertTrue(WebMercator.tileBounds(key).contains(WebMercator.toGeo(places.single().world)))
        // Road names follow the road and stay upright.
        val road = s.labels.single { it.kind == LabelKind.ROAD }
        assertEquals("Mirpur Road", road.text)
        assertTrue(road.angleDeg!! in -90.0..90.0)
        assertTrue(abs(road.angleDeg!!) < 5)

        // Without buildings (the layer switch) they are not styled at all.
        assertTrue(MapStyle.style(key, VectorTile.decode(sampleTile()), includeBuildings = false).buckets.none { it.first.id.startsWith("building") })
    }

    @Test fun lineWidthsGrowWithZoomWithinLimits() {
        val primary = MapStyle.rules.first { it.id == "road-primary" } as StyleRule.Line
        assertEquals(3.6, primary.widthDp(15.0), 1e-9)
        assertTrue(primary.widthDp(17.0) > primary.widthDp(15.0))
        assertTrue(primary.widthDp(3.0) >= primary.minWidth)
        assertTrue(primary.widthDp(30.0) <= primary.maxWidth)
    }
}

class ClusteringTest {
    private val pts = listOf(
        MapPoint("a", GeoCoordinate(23.7800, 90.2790)),
        MapPoint("b", GeoCoordinate(23.7801, 90.2791)),
        MapPoint("c", GeoCoordinate(23.7803, 90.2789)),
        MapPoint("d", GeoCoordinate(23.8100, 90.4100)),
    )

    @Test fun closePointsClusterWhenZoomedOutAndSplitWhenZoomedIn() {
        val far = MarkerClusterer.cluster(pts, 12.0)
        assertEquals(2, far.size)
        assertEquals(3, far.first { it.size > 1 }.size)
        val near = MarkerClusterer.cluster(pts, 20.0)
        assertEquals(4, near.size)
        assertTrue(near.all { it.isSingle })
    }

    @Test fun deterministicRegardlessOfInputOrder() {
        assertEquals(MarkerClusterer.cluster(pts, 14.0), MarkerClusterer.cluster(pts.reversed(), 14.0))
    }

    @Test fun pointsAtTheSameSpotCannotBeSeparated() {
        val same = listOf(MapPoint("x", dhaka), MapPoint("y", dhaka))
        val c = MarkerClusterer.cluster(same, 20.0).single()
        assertEquals(2, c.size)
        assertTrue(c.inseparable())
        assertFalse(MarkerClusterer.cluster(pts, 10.0).first { it.size == 3 }.inseparable())
    }
}

private fun ghost(id: String, type: GhostObjectType, c: GeoCoordinate, ar: Boolean = false, fav: Boolean = false, collections: Set<String> = emptySet(), archived: Boolean = false, title: String = id) =
    MapGhost(GhostId(id), "p-$id", title, "", type, c, 5.0, ar, fav, archived, collections, 0)

private fun place(id: String, c: GeoCoordinate, radius: Double = 40.0, cat: LocationCategory = LocationCategory.OTHER, group: String? = null, label: String = id) =
    SavedLocation(id, label, "", cat, group, c, radius, Instant.fromEpochMilliseconds(0), Instant.fromEpochMilliseconds(0))

class MapQueryTest {
    private val cafe = place("cafe", dhaka, 50.0, LocationCategory.FOOD, group = "g1", label = "Tea stall")
    private val park = place("park", GeoMath.destination(dhaka, 90.0, 2_000.0), 200.0, LocationCategory.NATURE)
    private val g1 = ghost("note", GhostObjectType.TEXT, GeoMath.destination(dhaka, 0.0, 10.0), ar = true, collections = setOf("poems"), title = "Bench note")
    private val g2 = ghost("photo", GhostObjectType.PHOTO, GeoMath.destination(dhaka, 90.0, 2_050.0), fav = true, title = "Sunset photo")
    private val g3 = ghost("song", GhostObjectType.AUDIO, GeoMath.destination(dhaka, 180.0, 9_000.0), archived = true, title = "Old song")
    private val all = listOf(g1, g2, g3)
    private val places = listOf(cafe, park)

    private fun ids(f: MapFilter) = MapQuery.filterGhosts(all, places, f).map { it.objectId.value }.toSet()

    @Test fun eachFilterDimension() {
        assertEquals(setOf("note", "photo"), ids(MapFilter()), "archived hidden by default")
        assertEquals(setOf("note", "photo", "song"), ids(MapFilter(includeArchived = true)))
        assertEquals(setOf("photo"), ids(MapFilter(types = setOf(GhostObjectType.PHOTO))))
        assertEquals(setOf("note"), ids(MapFilter(categories = setOf(LocationCategory.FOOD))))
        assertEquals(setOf("photo"), ids(MapFilter(categories = setOf(LocationCategory.NATURE))))
        assertEquals(setOf("note"), ids(MapFilter(groups = setOf("g1"))))
        assertEquals(setOf("note"), ids(MapFilter(collections = setOf("poems"))))
        assertEquals(setOf("photo"), ids(MapFilter(favoritesOnly = true)))
        assertEquals(setOf("note"), ids(MapFilter(arStatus = setOf(ArStatusFilter.PLACED_IN_AR))))
        assertEquals(setOf("photo"), ids(MapFilter(arStatus = setOf(ArStatusFilter.GPS_ONLY))))
        assertEquals(setOf("note"), ids(MapFilter(center = dhaka, radiusM = 500.0)))
        assertEquals(setOf("note", "photo"), ids(MapFilter(center = dhaka, radiusM = 5_000.0)))
        assertEquals(emptySet(), ids(MapFilter(types = setOf(GhostObjectType.PHOTO), categories = setOf(LocationCategory.FOOD))), "filters combine with AND")
        assertEquals(3, MapFilter(types = setOf(GhostObjectType.TEXT), favoritesOnly = true, center = dhaka, radiusM = 1.0).activeCount)
    }

    @Test fun placesFilterAndMembership() {
        assertEquals(listOf("cafe"), MapQuery.filterPlaces(places, MapFilter(categories = setOf(LocationCategory.FOOD))).map { it.id })
        assertEquals(listOf("cafe"), MapQuery.filterPlaces(places, MapFilter(center = dhaka, radiusM = 100.0)).map { it.id })
        assertEquals(cafe, MapQuery.placeAt(g1.coordinate, places))
        assertNull(MapQuery.placeAt(g3.coordinate, places))
        assertEquals(listOf(g1), MapQuery.ghostsIn(cafe, all))
        // The smallest containing place wins.
        val inner = place("inner", dhaka, 15.0)
        assertEquals(inner, MapQuery.placeAt(dhaka, places + inner))
    }

    @Test fun searchAcrossEverything() {
        val names = listOf(PlaceName("Gabtoli", LabelKind.VILLAGE, dhaka), PlaceName("Gabtoli", LabelKind.VILLAGE, dhaka), PlaceName("Mirpur Road", LabelKind.ROAD, dhaka))
        val groups = listOf(LocationGroup("g1", "Morning walks", Instant.fromEpochMilliseconds(0)))
        val cols = listOf(GhostCollection("poems", "Rooftop poems", Instant.fromEpochMilliseconds(0), Instant.fromEpochMilliseconds(0)))
        fun run(q: String) = MapSearch.search(q, all, places, groups, cols, names, from = dhaka)
        assertIs<MapSearchResult.Ghost>(run("bench").single())
        assertIs<MapSearchResult.Place>(run("tea").single())
        assertIs<MapSearchResult.Group>(run("walk").single())
        assertEquals(listOf(g1), (run("rooftop").single() as MapSearchResult.Collection).ghosts)
        assertEquals(1, run("gabtoli").size, "duplicate map names are merged")
        // Places come before ghosts, then the user's groups, then names from the map.
        val mixed = MapSearch.search("o", all, places, groups, cols, names, from = dhaka)
        assertTrue(mixed.indexOfFirst { it is MapSearchResult.Ghost } > mixed.indexOfFirst { it is MapSearchResult.Place } || mixed.none { it is MapSearchResult.Place })
        assertTrue(run("zzz").isEmpty())
        assertTrue(run("  ").isEmpty())
        assertIs<MapSearchResult.Coordinate>(run("23.78, 90.27").single())
    }

    @Test fun coordinateFormats() {
        fun near(a: GeoCoordinate?, lat: Double, lon: Double) = assertTrue(a != null && abs(a.latitude - lat) < 1e-4 && abs(a.longitude - lon) < 1e-4, "$a")
        near(MapSearch.parseCoordinate("23.7808, 90.2792"), 23.7808, 90.2792)
        near(MapSearch.parseCoordinate("23.7808 90.2792"), 23.7808, 90.2792)
        near(MapSearch.parseCoordinate("-33.86,151.21"), -33.86, 151.21)
        near(MapSearch.parseCoordinate("33.86S 151.21E"), -33.86, 151.21)
        near(MapSearch.parseCoordinate("N 64.1 W 21.9"), 64.1, -21.9)
        near(MapSearch.parseCoordinate("90.2792E 23.7808N"), 23.7808, 90.2792)
        near(MapSearch.parseCoordinate("23°46'51\"N 90°16'45\"E"), 23.7808, 90.2792)
        assertNull(MapSearch.parseCoordinate("95, 10"))
        assertNull(MapSearch.parseCoordinate("10, 200"))
        assertNull(MapSearch.parseCoordinate("tea stall"))
        assertNull(MapSearch.parseCoordinate("23.78E 90.27E"))
    }
}

class GuidanceTest {
    @Test fun phasesArrowAndTime() {
        val target = GeoMath.destination(dhaka, 90.0, 500.0)
        val fix = GeoFix(dhaka, 5.0, timestampMillis = 0)
        assertEquals(GuidePhase.NO_FIX, GuidanceModel.compute(null, target, 3.0, null).phase)

        val noCompass = GuidanceModel.compute(fix, target, 3.0, null)
        assertEquals(GuidePhase.FAR, noCompass.phase)
        assertEquals(500.0, noCompass.distanceM, 1.0)
        assertEquals(90.0, noCompass.bearingDeg, 0.5)
        assertNull(noCompass.relativeDeg)
        assertEquals(7, noCompass.walkingMinutes) // 500 m at 1.35 m/s ≈ 6.2 min, rounded up
        assertEquals(8.0, noCompass.uncertaintyM)

        // Facing north, the target due east is 90° to the right; facing east it is straight ahead.
        assertEquals(90.0, GuidanceModel.compute(fix, target, 3.0, DeviceHeading(0.0, 10.0, 0)).relativeDeg!!, 0.5)
        assertEquals(0.0, GuidanceModel.compute(fix, target, 3.0, DeviceHeading(90.0, 10.0, 0)).relativeDeg!!, 0.5)
        assertEquals(-90.0, GuidanceModel.compute(fix, target, 3.0, DeviceHeading(180.0, 10.0, 0)).relativeDeg!!, 0.5)

        assertEquals(GuidePhase.NEAR, GuidanceModel.compute(fix, GeoMath.destination(dhaka, 0.0, 40.0), 3.0, null).phase)
        assertEquals(GuidePhase.ARRIVED, GuidanceModel.compute(fix, GeoMath.destination(dhaka, 0.0, 8.0), 3.0, null).phase)
        // With a poor fix, "arrived" is as close as GPS can tell.
        assertEquals(GuidePhase.ARRIVED, GuidanceModel.compute(fix.copy(horizontalAccuracyM = 40.0), GeoMath.destination(dhaka, 0.0, 30.0), 3.0, null).phase)
    }
}

/* ------------------------------------------------------------------------------------------------
 * Visit tracker
 * --------------------------------------------------------------------------------------------- */

internal class MemorySettings(initial: AppSettings = AppSettings()) : SettingsRepository {
    private val state = MutableStateFlow(initial)
    override val settings: StateFlow<AppSettings> = state
    override suspend fun update(transform: (AppSettings) -> AppSettings): AppResult<AppSettings> = AppResult.Ok(transform(state.value).also { state.value = it })
    override suspend fun resetToDefaults(): AppResult<AppSettings> = AppResult.Ok(AppSettings().also { state.value = it })
}

private class MemoryPlaces(list: List<SavedLocation>) : SavedLocationRepository {
    val all = MutableStateFlow(list)
    override fun observeAll(): Flow<List<SavedLocation>> = all
    override fun observe(id: String): Flow<SavedLocation?> = all.map { l -> l.firstOrNull { it.id == id } }
    override suspend fun get(id: String) = all.value.firstOrNull { it.id == id }?.let { AppResult.Ok(it) } ?: AppResult.Err(AppError.NotFound(id))
    override suspend fun create(input: NewSavedLocation): AppResult<SavedLocation> = error("unused")
    override suspend fun update(location: SavedLocation): AppResult<SavedLocation> = error("unused")
    override suspend fun delete(id: String): AppResult<Unit> = error("unused")
    override fun observeGroups(): Flow<List<LocationGroup>> = MutableStateFlow(emptyList())
    override suspend fun createGroup(name: String): AppResult<LocationGroup> = error("unused")
    override suspend fun renameGroup(id: String, name: String): AppResult<Unit> = error("unused")
    override suspend fun deleteGroup(id: String): AppResult<Unit> = error("unused")
}

private class MemoryVisits : VisitRepository {
    val visits = MutableStateFlow<List<LocationVisit>>(emptyList())
    private var n = 0
    override fun observeAll(limit: Long) = visits
    override fun observeForLocation(locationId: String) = visits.map { v -> v.filter { it.locationId == locationId } }
    override fun observeSummaries(): Flow<Map<String, VisitSummary>> = visits.map { v -> v.groupBy { it.locationId }.mapValues { (k, l) -> VisitSummary(k, l.size.toLong(), l.maxOf { it.arrivedAt }) } }
    override suspend fun openVisits() = visits.value.filter { it.isOpen }
    override suspend fun open(locationId: String, at: Instant): AppResult<LocationVisit> = LocationVisit("v${++n}", locationId, at, at, null).let { visits.value += it; AppResult.Ok(it) }
    override suspend fun touch(visitId: String, at: Instant): AppResult<Unit> { visits.value = visits.value.map { if (it.id == visitId) it.copy(lastSeenAt = at) else it }; return AppResult.Ok(Unit) }
    override suspend fun close(visitId: String, leftAt: Instant): AppResult<Unit> { visits.value = visits.value.map { if (it.id == visitId) it.copy(leftAt = leftAt) else it }; return AppResult.Ok(Unit) }
    override suspend fun clearAll(): AppResult<Unit> { visits.value = emptyList(); return AppResult.Ok(Unit) }
}

class VisitTrackerTest {
    private var now = 1_700_000_000_000L
    private val stall = place("stall", dhaka, 30.0, label = "Tea stall")
    private val places = MemoryPlaces(listOf(stall))
    private val visits = MemoryVisits()
    private val settings = MemorySettings()
    private val tracker = VisitTracker(places, visits, settings) { Instant.fromEpochMilliseconds(now) }
    private fun at(distanceM: Double, accuracy: Double = 5.0) = GeoFix(GeoMath.destination(dhaka, 45.0, distanceM), accuracy, timestampMillis = now)

    @Test fun arriveStayAndLeaveWithHysteresis() = runTest {
        val events = ArrayList<VisitEvent>()
        val job = backgroundScope.launchCollect(tracker, events)
        tracker.onFix(at(200.0))
        assertTrue(visits.visits.value.isEmpty())
        tracker.onFix(at(20.0))
        assertEquals(1, visits.visits.value.size)
        assertTrue(visits.visits.value.single().isOpen)
        now += 90_000
        tracker.onFix(at(25.0))
        assertEquals(now, visits.visits.value.single().lastSeenAt.toEpochMilliseconds(), "seen again")
        now += 30_000
        // Just outside the radius but inside the exit margin: still there (GPS jitter).
        tracker.onFix(at(50.0))
        assertTrue(visits.visits.value.single().isOpen)
        now += 30_000
        tracker.onFix(at(120.0))
        val v = visits.visits.value.single()
        assertFalse(v.isOpen)
        assertEquals(now, v.leftAt!!.toEpochMilliseconds())
        // Second visit.
        now += 3_600_000
        tracker.onFix(at(5.0))
        assertEquals(2, visits.visits.value.size)
        delay(10)
        assertEquals(listOf(1L, 2L), events.filterIsInstance<VisitEvent.Arrived>().map { it.visitNumber })
        assertEquals(1, events.count { it is VisitEvent.Left })
        job.cancel()
    }

    @Test fun staleVisitsEndWhereTheyWereLastSeen() = runTest {
        tracker.onFix(at(10.0))
        val seen = now
        now += 45 * 60_000 // the app was closed
        tracker.onFix(at(10.0))
        val list = visits.visits.value
        assertEquals(2, list.size, "the old visit ended, a new one started")
        assertEquals(seen, list.first().leftAt!!.toEpochMilliseconds())
        assertTrue(list.last().isOpen)
    }

    @Test fun poorFixesAndTheSettingAreRespected() = runTest {
        tracker.onFix(at(10.0, accuracy = 400.0))
        assertTrue(visits.visits.value.isEmpty(), "a 400 m fix cannot tell")
        settings.update { it.copy(recordVisits = false) }
        tracker.onFix(at(10.0))
        assertTrue(visits.visits.value.isEmpty())
    }
}

private fun kotlinx.coroutines.CoroutineScope.launchCollect(t: VisitTracker, into: MutableList<VisitEvent>) =
    launch(Dispatchers.Unconfined) { t.events.collect { into += it } }

class MapSettingsTest {
    @Test fun mapSettingsRoundTrip() {
        val s = AppSettings(
            mapOnlineTiles = true, mapTilesDecided = true, mapLayers = setOf(MapLayer.GHOSTS, MapLayer.VISITS),
            mapLastLatitude = 23.78, mapLastLongitude = 90.27, mapLastZoom = 15.5, recordVisits = false,
        )
        assertEquals(s, AppSettingsCodec.decode(AppSettingsCodec.encode(s)))
        val d = AppSettingsCodec.decode(emptyMap())
        assertFalse(d.mapOnlineTiles, "the street map is off until the user turns it on")
        assertNull(d.mapLastLatitude)
        assertEquals(MapLayer.DEFAULT, d.mapLayers)
        assertEquals(setOf(MapLayer.STREETS), AppSettingsCodec.decode(mapOf(AppSettingsCodec.KEY_MAP_LAYERS to "streets,from_the_future")).mapLayers)
        assertNull(AppSettingsCodec.decode(mapOf(AppSettingsCodec.KEY_MAP_LAST_LAT to "123")).mapLastLatitude)
    }
}

/* ------------------------------------------------------------------------------------------------
 * Tile service (memory store, scripted server)
 * --------------------------------------------------------------------------------------------- */

internal object Unconfined : DispatcherProvider {
    override val io: CoroutineDispatcher = Dispatchers.Unconfined
    override val default: CoroutineDispatcher = Dispatchers.Unconfined
    override val main: CoroutineDispatcher = Dispatchers.Unconfined
}

internal class MemoryTileStore : MapTileStore {
    val tiles = HashMap<TileKey, ByteArray>()
    var template: SourceTemplate? = null
    override suspend fun read(source: String, key: TileKey) = tiles[key]?.let { StoredTile(it, kotlin.time.Clock.System.now().toEpochMilliseconds()) }
    override suspend fun write(source: String, key: TileKey, bytes: ByteArray) { tiles[key] = bytes }
    override suspend fun delete(source: String, key: TileKey) { tiles.remove(key) }
    override suspend fun storedSizes(source: String, keys: Collection<TileKey>) = keys.mapNotNull { k -> tiles[k]?.let { k to it.size.toLong() } }.toMap()
    override suspend fun usage() = TileStorageUsage(tiles.size.toLong(), tiles.values.sumOf { it.size.toLong() }, 0, 0)
    override suspend fun trim(maxUnpinnedBytes: Long) = 0
    override suspend fun clearUnpinned() = 0
    override fun observeRegions(): Flow<List<OfflineRegion>> = MutableStateFlow(emptyList())
    override suspend fun region(id: String): OfflineRegion? = null
    override suspend fun createRegion(region: OfflineRegion, tiles: Collection<TileKey>) = Unit
    override suspend fun updateRegion(id: String, downloaded: Int, bytes: Long, status: RegionStatus, message: String?, completedAt: Instant?) = Unit
    override suspend fun regionTiles(id: String) = emptyList<TileKey>()
    override suspend fun deleteRegion(id: String) = Unit
    override suspend fun sourceTemplate(source: String) = template
    override suspend fun saveSourceTemplate(source: String, template: SourceTemplate) { this.template = template }
}

internal class NoNames : PlaceNameIndex {
    val added = ArrayList<PlaceName>()
    override suspend fun add(names: List<PlaceName>) { added += names }
    override suspend fun search(query: String, limit: Int) = emptyList<PlaceName>()
    override suspend fun count() = added.size.toLong()
    override suspend fun clear() = added.clear()
}

/** A scripted OpenFreeMap: TileJSON plus tiles; counts requests and the most at once. */
internal class ScriptedServer(var online: Boolean = true, val tile: ByteArray = sampleTile(), val delayMs: Long = 0) : HttpClient {
    var requests = 0
    var inFlight = 0
    var maxInFlight = 0
    val userAgents = HashSet<String>()
    override suspend fun get(url: String, headers: Map<String, String>, timeoutMillis: Long): AppResult<HttpResponse> {
        requests++
        headers["User-Agent"]?.let { userAgents += it }
        if (!online) return AppResult.Err(AppError.Network("offline"))
        inFlight++; maxInFlight = maxOf(maxInFlight, inFlight)
        try {
            if (delayMs > 0) delay(delayMs)
            return AppResult.Ok(
                when {
                    url == MapTileService.TILEJSON_URL -> HttpResponse(200, """{"tilejson":"3.0.0","tiles":["https://tiles.example/planet/v1/{z}/{x}/{y}.pbf"]}""".encodeToByteArray())
                    url.endsWith("/14/0/0.pbf") -> HttpResponse(404, ByteArray(0))
                    url.startsWith("https://tiles.example/planet/v1/") -> HttpResponse(200, tile)
                    else -> HttpResponse(500, ByteArray(0))
                },
            )
        } finally { inFlight-- }
    }
}

internal val testInfo = AppInfo("Ghost Notes", "0.5.0", 5, true, Platform.ANDROID, "JVM", "host")

class MapTileServiceTest {
    private fun service(store: MapTileStore, http: HttpClient, settings: SettingsRepository, names: PlaceNameIndex = NoNames(), scope: kotlinx.coroutines.CoroutineScope) =
        MapTileService(store, http, settings, names, testInfo, Unconfined, scope)

    @Test fun streetMapOffNeverTouchesTheNetwork() = runTest {
        val http = ScriptedServer()
        val store = MemoryTileStore()
        val s = service(store, http, MemorySettings(AppSettings(mapOnlineTiles = false)), scope = backgroundScope)
        val r = s.styled(TileKey(14, 12300, 7076))
        assertEquals(TileOutcome.Unavailable.Reason.NOT_STORED_MAP_OFF, (r as TileOutcome.Unavailable).reason)
        assertEquals(0, http.requests)
        assertEquals(NetworkHealth.DISABLED, s.network.value)
        // A stored tile is shown anyway: offline use needs no network.
        store.tiles[TileKey(14, 12300, 7076)] = sampleTile()
        val ok = assertIs<TileOutcome.Ready>(s.styled(TileKey(14, 12300, 7076)))
        assertFalse(ok.fromNetwork)
        assertEquals(0, http.requests)
    }

    @Test fun fetchesStoresAndIndexesNames() = runTest {
        val http = ScriptedServer()
        val store = MemoryTileStore()
        val names = NoNames()
        val s = service(store, http, MemorySettings(AppSettings(mapOnlineTiles = true)), names, backgroundScope)
        val r = assertIs<TileOutcome.Ready>(s.styled(TileKey(14, 12300, 7076)))
        assertTrue(r.fromNetwork)
        assertEquals(2, http.requests, "TileJSON once, then the tile")
        assertTrue(TileKey(14, 12300, 7076) in store.tiles)
        assertEquals("https://tiles.example/planet/v1/{z}/{x}/{y}.pbf", store.template?.template)
        assertTrue(names.added.any { it.name == "Gabtoli" } && names.added.any { it.name == "Mirpur Road" })
        assertTrue(http.userAgents.single().startsWith("GhostNotes/0.5.0"), "a User-Agent that names the app")
        // Second time: from the device.
        assertFalse(assertIs<TileOutcome.Ready>(s.styled(TileKey(14, 12300, 7076))).fromNetwork)
        assertEquals(2, http.requests)
        // 404 = nothing there: stored as an empty tile.
        assertIs<TileOutcome.Ready>(s.styled(TileKey(14, 0, 0)))
        assertEquals(0, store.tiles[TileKey(14, 0, 0)]!!.size)
    }

    @Test fun offlineIsReportedAndBacksOff() = runTest {
        val http = ScriptedServer(online = false)
        val s = service(MemoryTileStore(), http, MemorySettings(AppSettings(mapOnlineTiles = true)), scope = backgroundScope)
        val r = assertIs<TileOutcome.Unavailable>(s.styled(TileKey(14, 1, 1)))
        assertEquals(TileOutcome.Unavailable.Reason.NOT_STORED_OFFLINE, r.reason)
        assertEquals(NetworkHealth.OFFLINE, s.network.value)
        val before = http.requests
        s.styled(TileKey(14, 1, 2))
        assertEquals(before, http.requests, "no request while backing off")
    }

    @Test fun neverMoreThanFourRequestsAtOnce() = runTest {
        val http = ScriptedServer(delayMs = 50)
        val store = MemoryTileStore()
        store.template = SourceTemplate("https://tiles.example/planet/v1/{z}/{x}/{y}.pbf", Long.MAX_VALUE / 2)
        val s = MapTileService(store, http, MemorySettings(AppSettings(mapOnlineTiles = true)), NoNames(), testInfo, Unconfined, backgroundScope) { Instant.fromEpochMilliseconds(0) }
        (0 until 20).map { i -> async { s.styled(TileKey(14, 100 + i, 200)) } }.awaitAll()
        assertEquals(20, http.requests)
        assertEquals(MapTileService.MAX_PARALLEL, http.maxInFlight)
    }

    @Test fun damagedStoredTileIsDroppedAndNotShown() = runTest {
        val store = MemoryTileStore()
        store.tiles[TileKey(14, 5, 5)] = byteArrayOf(0x1a, 0x7f, 0x02)
        val s = service(store, ScriptedServer(), MemorySettings(AppSettings(mapOnlineTiles = false)), scope = backgroundScope)
        assertIs<TileOutcome.Unavailable>(s.styled(TileKey(14, 5, 5)))
        assertFalse(TileKey(14, 5, 5) in store.tiles)
    }

    @Test fun tileJsonParsing() {
        assertEquals("https://a/{z}/{x}/{y}.pbf", MapTileService.parseTemplate("""{"tiles":["https://a/{z}/{x}/{y}.pbf"]}"""))
        assertNull(MapTileService.parseTemplate("""{"tiles":["http://insecure/{z}/{x}/{y}"]}"""))
        assertNull(MapTileService.parseTemplate("not json"))
    }
}
