package com.ghostnotes.ui.feature.map

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ghostnotes.shared.domain.map.ArStatusFilter
import com.ghostnotes.shared.domain.map.MapFilter
import com.ghostnotes.shared.domain.map.MapLayer
import com.ghostnotes.shared.domain.map.MapSearchResult
import com.ghostnotes.shared.domain.map.NetworkHealth
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.places.GhostCollection
import com.ghostnotes.shared.domain.places.LocationCategory
import com.ghostnotes.shared.domain.places.LocationGroup
import com.ghostnotes.shared.domain.places.SavedLocation
import com.ghostnotes.shared.domain.places.VisitSummary
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.shared.domain.settings.DistanceUnit
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.PlacementResolution
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostPalette
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.StatusPill
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.designsystem.Tone
import com.ghostnotes.ui.feature.places.PlacePresentation

/** A floating card on the map. */
@Composable
fun MapCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = GhostPalette.BackgroundSecondary.copy(alpha = 0.97f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
fun MapAction(label: String, icon: ImageVector, onClick: () -> Unit, enabled: Boolean = true) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun PanelHeader(icon: ImageVector, title: String, subtitle: String?, onClose: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onClose) { Icon(GhostIcons.Close, contentDescription = "Close panel") }
    }
}

private fun distanceLine(distanceM: Double?, bearingDeg: Double?, unit: DistanceUnit): String? =
    if (distanceM == null) null else DistanceFormatter.format(distanceM, unit) + (bearingDeg?.let { " " + DistanceFormatter.compassDirection(it) } ?: "") + " from you"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GhostPanel(
    d: GhostDetails,
    unit: DistanceUnit,
    onClose: () -> Unit,
    onDetails: () -> Unit,
    onGuide: () -> Unit,
    onFindInAr: () -> Unit,
    onPlaceInAr: () -> Unit,
    onFixPosition: () -> Unit,
    onSaveAsPlace: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val g = d.ghost
    MapCard(modifier) {
        PanelHeader(Presentation.typeIcon(g.type), g.title, Presentation.typeLabel(g.type) + (d.place?.let { " · at ${it.label}" } ?: ""), onClose)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (g.placedInAr) StatusPill("Placed in AR", Tone.POSITIVE) else StatusPill("GPS position only", Tone.INFO)
            d.resolution?.let { r -> val (l, t) = Presentation.resolution(r); StatusPill(l, t) }
            if (g.isFavorite) StatusPill("Favourite", Tone.NEUTRAL)
        }
        Text(
            Presentation.coordinate(g.coordinate) + "  ± " + DistanceFormatter.format(g.accuracyM, unit),
            style = GhostTheme.text.mono, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        distanceLine(d.distanceM, d.bearingDeg, unit)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        Text(
            when {
                d.resolution is PlacementResolution.NeedsUserAssist ->
                    "Its exact spot could not be matched automatically. Open AR there and put it back by hand; it is never shown at a guessed position."
                g.placedInAr -> "The exact spot was saved in AR. Near it, “Find in AR” looks for the saved surface again; if it is not recognised you can put it back by hand."
                else -> "Only GPS knows where this is (± a few metres). Place it in AR to save its exact spot."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MapAction("Details", GhostIcons.Info, onDetails)
            MapAction("Guide me", GhostIcons.Navigate, onGuide)
            // AR exploration: exact if it was placed in AR (relocalization runs there), otherwise a direction marker.
            MapAction("Find in AR", GhostIcons.Camera, onFindInAr)
            MapAction(if (g.placedInAr) "Re-place in AR" else "Place in AR", GhostIcons.Cube, onPlaceInAr)
            MapAction("Fix map position", GhostIcons.Move, onFixPosition)
            if (d.place == null) MapAction("Save spot as place", GhostIcons.Pin, onSaveAsPlace)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlacePanel(
    place: SavedLocation,
    group: LocationGroup?,
    ghostsInside: Int,
    visits: VisitSummary?,
    distanceM: Double?,
    unit: DistanceUnit,
    onClose: () -> Unit,
    onDetails: () -> Unit,
    onGuide: () -> Unit,
    onOpenAr: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MapCard(modifier) {
        PanelHeader(PlacePresentation.categoryIcon(place.category), place.label, PlacePresentation.categoryLabel(place.category) + (group?.let { " · ${it.name}" } ?: ""), onClose)
        if (place.description.isNotBlank()) Text(place.description, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusPill(if (ghostsInside == 1) "1 ghost here" else "$ghostsInside ghosts here", if (ghostsInside > 0) Tone.POSITIVE else Tone.NEUTRAL)
            StatusPill(
                when (val n = visits?.count ?: 0) { 0L -> "No visits yet"; 1L -> "Visited once"; else -> "Visited $n times" },
                Tone.INFO,
            )
            StatusPill("Radius " + DistanceFormatter.format(place.radiusM, unit), Tone.NEUTRAL)
        }
        distanceLine(distanceM, null, unit)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MapAction("Details", GhostIcons.Info, onDetails)
            MapAction("Guide me", GhostIcons.Navigate, onGuide)
            MapAction("Open AR", GhostIcons.Camera, onOpenAr)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PinPanel(
    coordinate: GeoCoordinate,
    distanceM: Double?,
    unit: DistanceUnit,
    onClose: () -> Unit,
    onSavePlace: () -> Unit,
    onGuide: () -> Unit,
    onSearchHere: () -> Unit,
    onDirections: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MapCard(modifier) {
        PanelHeader(GhostIcons.Pin, "Dropped pin", Presentation.coordinate(coordinate), onClose)
        distanceLine(distanceM, null, unit)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MapAction("Save as place", GhostIcons.Plus, onSavePlace)
            MapAction("Guide me here", GhostIcons.Navigate, onGuide)
            MapAction("Ghosts near here", GhostIcons.Search, onSearchHere)
            MapAction("Directions in maps app", GhostIcons.Map, onDirections)
        }
    }
}

@Composable
fun DiscoverPanel(
    items: List<NearbyItem>?,
    center: DiscoverCenter,
    radius: Double?,
    hasSelection: Boolean,
    unit: DistanceUnit,
    onCenter: (DiscoverCenter) -> Unit,
    onRadius: (Double?) -> Unit,
    onPick: (NearbyItem) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MapCard(modifier) {
        PanelHeader(GhostIcons.Explore, "Nearby ghosts", "Measured in a straight line, within your filters", onClose)
        ChipRow {
            listOf(DiscoverCenter.ME to "Near me", DiscoverCenter.MAP_CENTER to "Near map centre", DiscoverCenter.SELECTION to "Near selection").forEach { (c, l) ->
                if (c != DiscoverCenter.SELECTION || hasSelection) Chip(l, center == c) { onCenter(c) }
            }
        }
        ChipRow {
            listOf(100.0, 250.0, 500.0, 1_000.0, 5_000.0).forEach { r -> Chip(DistanceFormatter.format(r, unit), radius == r) { onRadius(r) } }
            Chip("Any distance", radius == null) { onRadius(null) }
        }
        when {
            items == null -> Text(
                when (center) {
                    DiscoverCenter.ME -> "Waiting for your location…"
                    DiscoverCenter.MAP_CENTER -> "Move the map to search around its centre."
                    DiscoverCenter.SELECTION -> "Select something on the map first."
                },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            items.isEmpty() -> Text("No ghosts within this distance.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                items.take(100).forEach { item ->
                    Row(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(item) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Presentation.typeIcon(item.ghost.type), contentDescription = null, tint = if (item.ghost.placedInAr) MaterialTheme.colorScheme.primary else GhostTheme.colors.info, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(item.ghost.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                Presentation.typeLabel(item.ghost.type) + (item.place?.let { " · ${it.label}" } ?: ""),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                            )
                        }
                        Text(DistanceFormatter.format(item.distanceM, unit) + " " + DistanceFormatter.compassDirection(item.bearingDeg), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipRow(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

@Composable
fun Chip(label: String, selected: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, maxLines = 1) },
        leadingIcon = icon?.let { { Icon(it, contentDescription = null, modifier = Modifier.size(16.dp)) } },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = GhostTheme.colors.glowDeep,
            selectedLabelColor = MaterialTheme.colorScheme.primary,
            selectedLeadingIconColor = MaterialTheme.colorScheme.primary,
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
    )
}

@Composable
fun LayersSheet(
    settings: AppSettings,
    network: NetworkHealth,
    onToggle: (MapLayer) -> Unit,
    onOnlineTiles: (Boolean) -> Unit,
    onOfflineMaps: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MapCard(modifier) {
        PanelHeader(GhostIcons.Layers, "Map layers", null, onClose)
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            ToggleRow(
                "Download street map tiles",
                "From OpenFreeMap, only while this is on. The tile server sees which map areas you look at, never your ghosts or places. " +
                    when (network) {
                        NetworkHealth.DISABLED -> "Off: only tiles already on this device are shown."
                        NetworkHealth.OFFLINE -> "No connection right now: showing tiles stored on this device."
                        NetworkHealth.ONLINE -> "Connected."
                        NetworkHealth.UNKNOWN -> ""
                    },
                settings.mapOnlineTiles, onOnlineTiles,
            )
            layerRow(MapLayer.STREETS, "Street map", "Roads, water, parks (from tiles on this device or downloaded)", settings, onToggle)
            layerRow(MapLayer.BUILDINGS, "Buildings", null, settings, onToggle)
            layerRow(MapLayer.LABELS, "Map labels", "Place and street names", settings, onToggle)
            layerRow(MapLayer.GHOSTS, "Ghosts", "Your ghosts, grouped when they are close together", settings, onToggle)
            layerRow(MapLayer.PLACES, "Saved places", "Your named places and their radius", settings, onToggle)
            layerRow(MapLayer.ACCURACY, "GPS accuracy", "How far off each ghost's recorded position may be", settings, onToggle)
            layerRow(MapLayer.VISITS, "Visit history", "Places shaded by how often you have been there", settings, onToggle)
            layerRow(MapLayer.OFFLINE_AREAS, "Offline areas", "Outlines of the areas you downloaded", settings, onToggle)
        }
        MapAction("Offline maps", GhostIcons.Download, onOfflineMaps)
    }
}

@Composable
private fun layerRow(layer: MapLayer, title: String, description: String?, settings: AppSettings, onToggle: (MapLayer) -> Unit) =
    ToggleRow(title, description, layer in settings.mapLayers) { onToggle(layer) }

@Composable
fun FiltersSheet(
    filter: MapFilter,
    collections: List<GhostCollection>,
    groups: List<LocationGroup>,
    unit: DistanceUnit,
    hasFix: Boolean,
    onChange: (MapFilter) -> Unit,
    onDistanceFromMe: (Double?) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MapCard(modifier) {
        PanelHeader(GhostIcons.Filter, "Filters", if (filter.isEmpty) "Showing everything" else "${filter.activeCount} active", onClose)
        Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SectionLabel("Object type")
            ChipRow {
                GhostObjectType.entries.filter { it != GhostObjectType.UNKNOWN }.forEach { t ->
                    Chip(Presentation.typeLabel(t), t in filter.types, Presentation.typeIcon(t)) { onChange(filter.copy(types = filter.types.toggled(t))) }
                }
            }
            SectionLabel("Place category")
            ChipRow {
                LocationCategory.entries.forEach { c ->
                    Chip(PlacePresentation.categoryLabel(c), c in filter.categories, PlacePresentation.categoryIcon(c)) { onChange(filter.copy(categories = filter.categories.toggled(c))) }
                }
            }
            SectionLabel("Collection")
            if (collections.isEmpty()) Text("No collections yet. Add ghosts to collections from their details.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else ChipRow { collections.forEach { c -> Chip(c.name, c.id in filter.collections, GhostIcons.Collection) { onChange(filter.copy(collections = filter.collections.toggled(c.id))) } } }
            SectionLabel("Place group")
            if (groups.isEmpty()) Text("No groups yet. Make one in Places.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else ChipRow { groups.forEach { g -> Chip(g.name, g.id in filter.groups) { onChange(filter.copy(groups = filter.groups.toggled(g.id))) } } }
            SectionLabel("AR placement")
            ChipRow {
                Chip("Placed in AR", ArStatusFilter.PLACED_IN_AR in filter.arStatus) { onChange(filter.copy(arStatus = filter.arStatus.toggled(ArStatusFilter.PLACED_IN_AR))) }
                Chip("GPS only", ArStatusFilter.GPS_ONLY in filter.arStatus) { onChange(filter.copy(arStatus = filter.arStatus.toggled(ArStatusFilter.GPS_ONLY))) }
                Chip("Favourites", filter.favoritesOnly, GhostIcons.Star) { onChange(filter.copy(favoritesOnly = !filter.favoritesOnly)) }
                Chip("Include archived", filter.includeArchived) { onChange(filter.copy(includeArchived = !filter.includeArchived)) }
            }
            SectionLabel("Distance from you")
            if (!hasFix) Text("Needs your location.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ChipRow {
                listOf(100.0, 500.0, 1_000.0, 5_000.0, 25_000.0).forEach { r ->
                    Chip("Within " + DistanceFormatter.format(r, unit), filter.radiusM == r && filter.center != null) { if (hasFix) onDistanceFromMe(r) }
                }
                Chip("Any distance", filter.radiusM == null) { onDistanceFromMe(null) }
            }
        }
        if (!filter.isEmpty) MapAction("Clear all filters", GhostIcons.Close, { onChange(MapFilter()) })
    }
}

private fun <T> Set<T>.toggled(v: T): Set<T> = if (v in this) this - v else this + v

@Composable
fun SearchResults(results: List<MapSearchResult>, query: String, unit: DistanceUnit, from: GeoCoordinate?, onPick: (MapSearchResult) -> Unit, modifier: Modifier = Modifier) {
    MapCard(modifier) {
        if (results.isEmpty()) {
            Text(
                "Nothing matches “$query”. Search looks through your ghosts, places, groups, collections and the names in map tiles stored on this device. You can also type coordinates like 23.78, 90.41.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@MapCard
        }
        Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
            results.forEach { r ->
                val (icon, kind) = when (r) {
                    is MapSearchResult.Ghost -> Presentation.typeIcon(r.ghost.type) to "Ghost · " + Presentation.typeLabel(r.ghost.type)
                    is MapSearchResult.Place -> PlacePresentation.categoryIcon(r.place.category) to "Your place · " + PlacePresentation.categoryLabel(r.place.category)
                    is MapSearchResult.Group -> GhostIcons.Layers to "Group · ${r.places.size} places"
                    is MapSearchResult.Collection -> GhostIcons.Collection to "Collection · ${r.ghosts.size} on the map"
                    is MapSearchResult.MapName -> GhostIcons.Map to "Map · " + r.name.kind.name.lowercase().replaceFirstChar { it.uppercase() }
                    is MapSearchResult.Coordinate -> GhostIcons.Pin to Presentation.coordinate(r.coordinate)
                }
                val dist = if (from != null && r.coordinate != null) " · " + DistanceFormatter.format(com.ghostnotes.shared.domain.spatial.GeoMath.distanceMeters(from, r.coordinate!!), unit) else ""
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(r) }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(r.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(kind + dist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
        }
    }
}

/** A small pill on the map (status and notices). */
@Composable
fun MapPill(text: String, tone: Tone = Tone.NEUTRAL, icon: ImageVector? = null, onClick: (() -> Unit)? = null) {
    val c = GhostTheme.colors
    val color = when (tone) {
        Tone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
        Tone.POSITIVE -> c.positive
        Tone.WARNING -> c.warning
        Tone.NEGATIVE -> c.danger
        Tone.INFO -> c.info
    }
    Row(
        Modifier
            .background(GhostPalette.Background.copy(alpha = 0.9f), RoundedCornerShape(50))
            .let { if (onClick != null) it.clickable(role = Role.Button, onClick = onClick) else it }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
    }
}
