package com.ghostnotes.shared.data

import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.db.GhostDatabase
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Phase 10 on real SQLite: every foreign key is indexed (so deletes never scan a whole table), the hot queries use
 * their indexes, a v7 database migrates to v8 keeping its data, and the release version is the same on both platforms.
 */
class Phase10DataTest {
    private val dirs = TempDirectories()
    private val provider = newProvider(dirs)

    @AfterTest
    fun tearDown() { runCatching { provider.close() }; dirs.delete() }

    private fun <T> sql(block: (Connection) -> T): T {
        provider.database // creates/migrates the file
        return DriverManager.getConnection("jdbc:sqlite:${File(dirs.databaseFile.toString()).absolutePath}").use(block)
    }

    private fun rows(c: Connection, query: String, col: String): List<String> = c.createStatement().use { s ->
        s.executeQuery(query).use { r -> buildList { while (r.next()) add(r.getString(col)) } }
    }

    private fun plan(c: Connection, query: String): String = rows(c, "EXPLAIN QUERY PLAN $query", "detail").joinToString(" | ")

    @Test
    fun everyForeignKeyColumnLeadsAnIndex() {
        val unindexed = sql { c ->
            val tables = rows(c, "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'", "name")
            tables.flatMap { t ->
                val fkColumns = rows(c, "PRAGMA foreign_key_list('$t')", "from").distinct()
                // First column of every index (including the primary key's automatic index).
                val leading = rows(c, "PRAGMA index_list('$t')", "name").mapNotNull { idx ->
                    c.createStatement().use { s -> s.executeQuery("PRAGMA index_info('$idx')").use { r -> var first: String? = null; while (r.next()) if (r.getInt("seqno") == 0) first = r.getString("name"); first } }
                }.toSet()
                // A rowid table's INTEGER PRIMARY KEY has no index entry but is the table itself; TEXT keys are indexed.
                fkColumns.filter { it !in leading }.map { "$t.$it" }
            }
        }
        assertTrue(unindexed.isEmpty(), "foreign keys without an index (every parent delete scans the table): $unindexed")
    }

    @Test
    fun hotQueriesUseTheirIndexes() = sql { c ->
        val cases = mapOf(
            "SELECT * FROM trail_stop WHERE object_id = 'x'" to "trail_stop_object",
            "SELECT * FROM trail_stop WHERE place_id = 'x'" to "trail_stop_place",
            "SELECT * FROM trail_checkin WHERE stop_id = 'x'" to "trail_checkin_stop",
            "SELECT * FROM ghost_moment WHERE place_id = 'x'" to "ghost_moment_place",
            "SELECT * FROM location_visit WHERE left_at IS NULL" to "location_visit_open",
            "SELECT * FROM ghost_object WHERE trashed_at IS NULL ORDER BY updated_at DESC" to "ghost_object_listing",
            "SELECT * FROM placement WHERE geohash >= 'tun' AND geohash < 'tuo'" to "placement_geohash",
            "SELECT * FROM media_asset WHERE object_id = 'x' ORDER BY created_at ASC" to "media_asset_object",
        )
        for ((q, index) in cases) {
            val p = plan(c, q)
            assertTrue(p.contains(index), "“$q” should use $index, plan: $p")
        }
        // Memories: sorted by the index, no temporary sort.
        val memories = plan(c, "SELECT * FROM ghost_moment ORDER BY moment_date, time_minute")
        assertTrue(memories.contains("ghost_moment_date") && !memories.contains("TEMP B-TREE"), memories)
    }

    @Test
    fun aVersion7DatabaseMigratesToVersion8KeepingItsData() {
        provider.close()
        val dbFile = File(dirs.databaseFile.toString())
        dbFile.delete()
        File("src/commonMain/sqldelight/databases/7.db").copyTo(dbFile, overwrite = true)
        DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { c ->
            c.createStatement().use { s ->
                s.execute("PRAGMA user_version = 7")
                s.execute("INSERT INTO ghost_object(id, type, title, description, content_json, content_version, created_at, updated_at, is_favorite, is_archived, trashed_at, style_json, last_opened_at, special_json) VALUES ('old', 'text', 'From Phase 9', '', '{\"kind\":\"text\",\"text\":\"kept\"}', 1, 1, 1, 0, 0, NULL, '{}', NULL, '{}')")
                assertFalse(rows(c, "SELECT name FROM sqlite_master WHERE type = 'index'", "name").contains("trail_stop_object"))
            }
        }
        val migrated = newProvider(dirs)
        try {
            assertEquals("From Phase 9", migrated.database.ghostObjectQueries.selectById("old").executeAsOne().title)
            assertEquals(8L, GhostDatabase.Schema.version)
            assertEquals(GhostDatabase.Schema.version, DatabaseProvider.readUserVersion(dirs.databaseFile))
            val indexes = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { rows(it, "SELECT name FROM sqlite_master WHERE type = 'index'", "name") }
            for (i in listOf("trail_stop_object", "trail_stop_place", "trail_checkin_stop", "ghost_moment_place", "ghost_moment_date", "location_visit_open")) {
                assertTrue(i in indexes, "$i created by 7.sqm")
            }
        } finally {
            migrated.close()
        }
    }

    @Test
    fun theReleaseVersionIsTheSameOnAndroidAndIos() {
        val root = File("..").canonicalFile
        val props = java.util.Properties().apply { File(root, "gradle.properties").inputStream().use { load(it) } }
        val yml = File(root, "iosApp/project.yml").readText()
        val name = props.getProperty("ghostnotes.versionName")
        val code = props.getProperty("ghostnotes.versionCode")
        assertEquals("1.0.0", name, "Phase 10 is the 1.0.0 release")
        assertTrue(Regex("""MARKETING_VERSION:\s*"${Regex.escape(name)}"""").containsMatchIn(yml), "iOS MARKETING_VERSION matches $name")
        assertTrue(Regex("""CURRENT_PROJECT_VERSION:\s*"${Regex.escape(code)}"""").containsMatchIn(yml), "iOS CURRENT_PROJECT_VERSION matches $code")
        // A release needs its changelog entry and the iOS privacy manifest.
        assertTrue(File(root, "docs/CHANGELOG.md").readText().contains("## $name"), "CHANGELOG has $name")
        assertTrue(File(root, "iosApp/iosApp/PrivacyInfo.xcprivacy").readText().contains("NSPrivacyTracking"))
    }
}
