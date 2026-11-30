package com.ghostnotes.ui.feature.places

import androidx.compose.ui.graphics.vector.ImageVector
import com.ghostnotes.shared.domain.places.LocationCategory
import com.ghostnotes.ui.designsystem.GhostIcons
import kotlinx.coroutines.flow.MutableStateFlow
import com.ghostnotes.shared.domain.spatial.GeoCoordinate

object PlacePresentation {
    fun categoryLabel(c: LocationCategory): String = when (c) {
        LocationCategory.HOME -> "Home"
        LocationCategory.WORK -> "Work & study"
        LocationCategory.FOOD -> "Food & drink"
        LocationCategory.NATURE -> "Park & nature"
        LocationCategory.CULTURE -> "Culture"
        LocationCategory.SHOP -> "Shopping"
        LocationCategory.SPORT -> "Sport"
        LocationCategory.TRANSPORT -> "Transport"
        LocationCategory.TRAVEL -> "Travel"
        LocationCategory.OTHER -> "Other"
    }

    fun categoryIcon(c: LocationCategory): ImageVector = when (c) {
        LocationCategory.HOME -> GhostIcons.Home
        LocationCategory.WORK -> GhostIcons.Briefcase
        LocationCategory.FOOD -> GhostIcons.Cup
        LocationCategory.NATURE -> GhostIcons.Leaf
        LocationCategory.CULTURE -> GhostIcons.Landmark
        LocationCategory.SHOP -> GhostIcons.Bag
        LocationCategory.SPORT -> GhostIcons.Ball
        LocationCategory.TRANSPORT -> GhostIcons.Bus
        LocationCategory.TRAVEL -> GhostIcons.Suitcase
        LocationCategory.OTHER -> GhostIcons.Pin
    }

    fun duration(millis: Long): String {
        val minutes = millis / 60_000
        return when {
            minutes < 1 -> "under a minute"
            minutes < 60 -> "$minutes min"
            else -> "${minutes / 60} h" + if (minutes % 60 != 0L) " ${minutes % 60} min" else ""
        }
    }

    fun ordinal(n: Long): String {
        val suffix = if (n % 100 in 11..13) "th" else when (n % 10) { 1L -> "st"; 2L -> "nd"; 3L -> "rd"; else -> "th" }
        return "$n$suffix"
    }
}

/** What the Map tab should show when it opens next (set by "Show on map" elsewhere in the app). */
sealed interface MapFocus {
    data class Ghost(val objectId: String) : MapFocus
    data class Place(val id: String) : MapFocus
    data class Coordinate(val coordinate: GeoCoordinate) : MapFocus
    data class Area(val bounds: com.ghostnotes.shared.domain.map.GeoBounds) : MapFocus
}

class MapFocusBus {
    val pending = MutableStateFlow<MapFocus?>(null)
    fun request(focus: MapFocus) { pending.value = focus }
}
