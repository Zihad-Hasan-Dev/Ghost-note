package com.ghostnotes.shared.domain.map

import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.places.GhostCollection
import com.ghostnotes.shared.domain.places.LocationCategory
import com.ghostnotes.shared.domain.places.LocationGroup
import com.ghostnotes.shared.domain.places.SavedLocation
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoMath
import kotlin.math.abs

/** A geotagged ghost as the map sees it: everything the filters and search need, nothing heavy. */
data class MapGhost(
    val objectId: GhostId,
    val placementId: String,
    val title: String,
    val description: String,
    val type: GhostObjectType,
    val coordinate: GeoCoordinate,
    val accuracyM: Double,
    val placedInAr: Boolean,
    val isFavorite: Boolean,
    val isArchived: Boolean,
    val collectionIds: Set<String>,
    val createdAtMillis: Long,
)

enum class ArStatusFilter { PLACED_IN_AR, GPS_ONLY }

/**
 * The map's filters. Empty sets mean "any". [radiusM] with a [center] limits by straight-line
 * distance (the "Distance" filter). [categories] and [groups] select ghosts that lie inside saved
 * places of those categories / groups.
 */
data class MapFilter(
    val types: Set<GhostObjectType> = emptySet(),
    val categories: Set<LocationCategory> = emptySet(),
    val collections: Set<String> = emptySet(),
    val groups: Set<String> = emptySet(),
    val arStatus: Set<ArStatusFilter> = emptySet(),
    val favoritesOnly: Boolean = false,
    val includeArchived: Boolean = false,
    val center: GeoCoordinate? = null,
    val radiusM: Double? = null,
) {
    val activeCount: Int
        get() = listOf(types.isNotEmpty(), categories.isNotEmpty(), collections.isNotEmpty(), groups.isNotEmpty(), arStatus.isNotEmpty(), favoritesOnly, radiusM != null && center != null, includeArchived).count { it }

    val isEmpty: Boolean get() = activeCount == 0
}

object MapQuery {
    /** The smallest saved place that contains [c], if any. */
    fun placeAt(c: GeoCoordinate, places: List<SavedLocation>): SavedLocation? =
        places.filter { it.contains(c) }.minByOrNull { it.radiusM }

    fun filterGhosts(ghosts: List<MapGhost>, places: List<SavedLocation>, filter: MapFilter): List<MapGhost> {
        val scopedPlaces = if (filter.categories.isEmpty() && filter.groups.isEmpty()) null else places.filter { p ->
            (filter.categories.isEmpty() || p.category in filter.categories) && (filter.groups.isEmpty() || p.groupId in filter.groups)
        }
        return ghosts.filter { g ->
            (filter.includeArchived || !g.isArchived) &&
                (filter.types.isEmpty() || g.type in filter.types) &&
                (filter.collections.isEmpty() || g.collectionIds.any { it in filter.collections }) &&
                (!filter.favoritesOnly || g.isFavorite) &&
                (filter.arStatus.isEmpty() || (if (g.placedInAr) ArStatusFilter.PLACED_IN_AR else ArStatusFilter.GPS_ONLY) in filter.arStatus) &&
                (scopedPlaces == null || scopedPlaces.any { it.contains(g.coordinate) }) &&
                withinDistance(g.coordinate, filter)
        }
    }

    fun filterPlaces(places: List<SavedLocation>, filter: MapFilter): List<SavedLocation> = places.filter { p ->
        (filter.categories.isEmpty() || p.category in filter.categories) &&
            (filter.groups.isEmpty() || p.groupId in filter.groups) &&
            withinDistance(p.coordinate, filter, p.radiusM)
    }

    private fun withinDistance(c: GeoCoordinate, f: MapFilter, extraM: Double = 0.0): Boolean {
        val center = f.center ?: return true
        val r = f.radiusM ?: return true
        return GeoMath.distanceMeters(center, c) <= r + extraM
    }

    /** Ghosts inside a saved place. */
    fun ghostsIn(place: SavedLocation, ghosts: List<MapGhost>): List<MapGhost> = ghosts.filter { place.contains(it.coordinate) }
}

/** A name read from map tiles stored on this device (offline place search). */
data class PlaceName(val name: String, val kind: LabelKind, val coordinate: GeoCoordinate)

sealed interface MapSearchResult {
    val title: String
    val coordinate: GeoCoordinate?

    data class Ghost(val ghost: MapGhost) : MapSearchResult {
        override val title get() = ghost.title
        override val coordinate get() = ghost.coordinate
    }
    data class Place(val place: SavedLocation) : MapSearchResult {
        override val title get() = place.label
        override val coordinate get() = place.coordinate
    }
    data class Group(val group: LocationGroup, val places: List<SavedLocation>) : MapSearchResult {
        override val title get() = group.name
        override val coordinate: GeoCoordinate? get() = GeoBounds.around(places.map { it.coordinate })?.center
    }
    data class Collection(val collection: GhostCollection, val ghosts: List<MapGhost>) : MapSearchResult {
        override val title get() = collection.name
        override val coordinate: GeoCoordinate? get() = GeoBounds.around(ghosts.map { it.coordinate })?.center
    }
    data class MapName(val name: PlaceName) : MapSearchResult {
        override val title get() = name.name
        override val coordinate get() = name.coordinate
    }
    data class Coordinate(override val coordinate: GeoCoordinate) : MapSearchResult {
        override val title get() = "Go to coordinates"
    }
}

/**
 * Search across the user's own data and the names in map tiles stored on this device. Nothing is
 * sent anywhere: there is no online geocoder.
 */
object MapSearch {
    /** Lower is better: whole-word start beats a match in the middle. */
    internal fun score(text: String, q: String): Int? {
        val t = text.lowercase()
        if (t == q) return 0
        if (t.startsWith(q)) return 1
        val i = t.indexOf(q)
        if (i < 0) return null
        return if (!t[i - 1].isLetterOrDigit()) 2 else 3
    }

    fun search(
        query: String,
        ghosts: List<MapGhost>,
        places: List<SavedLocation>,
        groups: List<LocationGroup>,
        collections: List<GhostCollection>,
        mapNames: List<PlaceName>,
        from: GeoCoordinate?,
        limit: Int = 40,
    ): List<MapSearchResult> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        parseCoordinate(query)?.let { return listOf(MapSearchResult.Coordinate(it)) }
        data class Scored(val r: MapSearchResult, val tier: Int, val score: Int, val distance: Double)
        fun dist(c: GeoCoordinate?) = if (from == null || c == null) 0.0 else GeoMath.distanceMeters(from, c)
        val out = ArrayList<Scored>()
        for (p in places) {
            val s = listOfNotNull(score(p.label, q), score(p.description, q)?.plus(2)).minOrNull() ?: continue
            out += Scored(MapSearchResult.Place(p), 0, s, dist(p.coordinate))
        }
        for (g in ghosts) {
            val s = listOfNotNull(score(g.title, q), score(g.description, q)?.plus(2)).minOrNull() ?: continue
            out += Scored(MapSearchResult.Ghost(g), 1, s, dist(g.coordinate))
        }
        for (gr in groups) {
            val s = score(gr.name, q) ?: continue
            out += Scored(MapSearchResult.Group(gr, places.filter { it.groupId == gr.id }), 2, s, 0.0)
        }
        for (c in collections) {
            val s = score(c.name, q) ?: continue
            out += Scored(MapSearchResult.Collection(c, ghosts.filter { c.id in it.collectionIds }), 2, s, 0.0)
        }
        val seen = HashSet<String>()
        for (n in mapNames) {
            val s = score(n.name, q) ?: continue
            if (!seen.add(n.name.lowercase() + n.kind)) continue
            out += Scored(MapSearchResult.MapName(n), 3, s, dist(n.coordinate))
        }
        return out.sortedWith(compareBy<Scored> { it.tier }.thenBy { it.score }.thenBy { it.distance }).take(limit).map { it.r }
    }

    /**
     * Reads "23.78, 90.27", "23.78 90.27", "23.78N 90.27E", "N 23.78 E 90.27" and degrees-minutes-
     * seconds ("23°46'51\"N 90°16'45\"E"). Returns null for anything else or for out-of-range values.
     */
    fun parseCoordinate(input: String): GeoCoordinate? {
        val s = input.trim().uppercase().replace('′', '\'').replace('″', '"').replace("''", "\"")
        if (s.isEmpty()) return null
        dms.matchEntire(s)?.let { m ->
            val lat = dmsValue(m.groupValues[1], m.groupValues[2], m.groupValues[3]) * if (m.groupValues[4] == "S") -1 else 1
            val lon = dmsValue(m.groupValues[5], m.groupValues[6], m.groupValues[7]) * if (m.groupValues[8] == "W") -1 else 1
            return valid(lat, lon)
        }
        decimal.matchEntire(s)?.let { m ->
            var lat = m.groupValues[2].toDoubleOrNull() ?: return null
            var lon = m.groupValues[5].toDoubleOrNull() ?: return null
            // A letter between the numbers belongs to the first number ("23.7N 90.2E") unless the
            // numbers are written letter-first ("N 64.1 W 21.9"), then it belongs to the second.
            var h1 = m.groupValues[1]
            var h2 = m.groupValues[4].ifEmpty { m.groupValues[6] }
            if (h1.isNotEmpty()) { if (h2.isEmpty()) h2 = m.groupValues[3] } else h1 = m.groupValues[3]
            // Hemisphere letters may also put longitude first ("90.27E 23.78N").
            if ((h1 == "E" || h1 == "W") && (h2 == "N" || h2 == "S")) {
                val t = lat; lat = lon; lon = t
                if (h2 == "S") lat = -abs(lat)
                if (h1 == "W") lon = -abs(lon)
            } else {
                if (h1 == "S") lat = -abs(lat)
                if (h2 == "W") lon = -abs(lon)
                if (h1 == "E" || h1 == "W" || h2 == "N" || h2 == "S") return null
            }
            return valid(lat, lon)
        }
        return null
    }

    private val decimal = Regex("""^([NSEW])?\s*(-?\d{1,3}(?:\.\d+)?)\s*°?\s*([NSEW])?\s*[,;\s]\s*([NSEW])?\s*(-?\d{1,3}(?:\.\d+)?)\s*°?\s*([NSEW])?$""")
    private val dms = Regex("""^(\d{1,3})°\s*(\d{1,2})?'?\s*(\d{1,2}(?:\.\d+)?)?"?\s*([NS])[,;\s]*(\d{1,3})°\s*(\d{1,2})?'?\s*(\d{1,2}(?:\.\d+)?)?"?\s*([EW])$""")

    private fun dmsValue(d: String, m: String, s: String): Double =
        d.toDouble() + (m.toDoubleOrNull() ?: 0.0) / 60.0 + (s.toDoubleOrNull() ?: 0.0) / 3600.0

    private fun valid(lat: Double, lon: Double): GeoCoordinate? =
        if (lat in -90.0..90.0 && lon in -180.0..180.0) GeoCoordinate(lat, lon) else null
}

/** What the map draws. Stored in settings by [storageKey]. */
enum class MapLayer(val storageKey: String) {
    /** The street map from tiles (needs tiles on the device, or the network). */
    STREETS("streets"),
    BUILDINGS("buildings"),
    LABELS("labels"),
    GHOSTS("ghosts"),
    PLACES("places"),
    /** A circle of each ghost's recorded GPS error. */
    ACCURACY("accuracy"),
    /** Outlines of map areas downloaded for offline use. */
    OFFLINE_AREAS("offline_areas"),
    /** Places shaded by how often you have been there. */
    VISITS("visits");

    companion object {
        val DEFAULT: Set<MapLayer> = setOf(STREETS, BUILDINGS, LABELS, GHOSTS, PLACES, OFFLINE_AREAS)
        fun fromStorageKey(key: String): MapLayer? = entries.firstOrNull { it.storageKey == key }
    }
}
