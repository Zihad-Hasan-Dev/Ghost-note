package com.ghostnotes.shared.data.db

import app.cash.sqldelight.db.QueryResult
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.data.repository.db
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.repository.DatabaseInfo

class SqlDatabaseInfo(
    private val provider: DatabaseProvider,
    private val dispatchers: DispatcherProvider,
) : DatabaseInfo {
    override val schemaVersion: Long get() = GhostDatabase.Schema.version

    /** Runs SQLite's `PRAGMA quick_check`. The result is "ok" for a healthy database. */
    override suspend fun integrityCheck(): AppResult<String> = dispatchers.db("check database integrity") {
        provider.driver.executeQuery(
            identifier = null,
            sql = "PRAGMA quick_check",
            mapper = { cursor ->
                val lines = mutableListOf<String>()
                while (cursor.next().value) lines += cursor.getString(0).orEmpty()
                QueryResult.Value(lines.joinToString("; "))
            },
            parameters = 0,
        ).value
    }

    override suspend fun tableCounts(): Map<String, Long> = when (
        val r = dispatchers.db("count rows") {
            val db = provider.database
            mapOf(
                "ghost_object" to db.ghostObjectQueries.countAll().executeAsOne(),
                "placement" to db.placementQueries.countAll().executeAsOne(),
                "media_asset" to db.mediaAssetQueries.totals().executeAsOne().files,
                "app_setting" to db.appSettingQueries.countAll().executeAsOne(),
                "style_preset" to db.stylePresetQueries.countAll().executeAsOne(),
                "saved_location" to db.placesQueries.countLocations().executeAsOne(),
                "location_group" to db.placesQueries.countGroups().executeAsOne(),
                "location_visit" to db.placesQueries.countVisits().executeAsOne(),
                "ghost_collection" to db.collectionsQueries.countCollections().executeAsOne(),
                "ghost_folder" to db.libraryQueries.countFolders().executeAsOne(),
                "ghost_label" to db.libraryQueries.countLabels().executeAsOne(),
                "tags in use" to db.libraryQueries.countDistinctTags().executeAsOne(),
                "map_tile" to db.mapTilesQueries.tileUsage().executeAsOne().tiles,
                "offline_region" to db.mapTilesQueries.countRegions().executeAsOne(),
                "map_place_name" to db.mapTilesQueries.countNames().executeAsOne(),
                "ghost_moment" to db.momentsQueries.countMoments().executeAsOne(),
                "ghost_trail" to db.trailsQueries.countTrails().executeAsOne(),
                "trail_run" to db.trailsQueries.countRuns().executeAsOne(),
                "custom_brush" to db.customBrushQueries.countBrushes().executeAsOne(),
                "model_asset" to db.modelAssetQueries.countModels().executeAsOne(),
            )
        }
    ) {
        is AppResult.Ok -> r.value
        is AppResult.Err -> emptyMap()
    }
}
