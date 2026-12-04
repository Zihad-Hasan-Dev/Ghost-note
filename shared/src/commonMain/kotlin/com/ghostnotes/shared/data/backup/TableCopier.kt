package com.ghostnotes.shared.data.backup

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.db.SqlSchema
import kotlinx.io.files.Path

/**
 * Opens a SQLite file at an explicit path (backup snapshots, staged imports, salvage). Opening with [schema] creates
 * the tables in a new file and migrates an older one, exactly like the app's own database. Foreign keys stay off on
 * these connections: rows are copied in bulk and checked where they land.
 */
fun interface DatabaseFileOpener {
    fun open(file: Path, schema: SqlSchema<QueryResult.Value<Unit>>): SqlDriver
}

data class TableColumn(val name: String, val type: String) {
    val kind: Kind = type.uppercase().let {
        when {
            "INT" in it -> Kind.LONG
            "REAL" in it || "FLOA" in it || "DOUB" in it -> Kind.DOUBLE
            "BLOB" in it || it.isBlank() -> Kind.BYTES
            else -> Kind.STRING
        }
    }
    enum class Kind { LONG, DOUBLE, STRING, BYTES }
}

data class ForeignKey(val parentTable: String, val column: String, val parentColumn: String)

/** Generic, schema-driven access to SQLite tables, used to copy every table without knowing them in advance. */
object SqlTables {
    /** Tables never copied: platform bookkeeping and the map tile cache (it can be downloaded again). */
    val NOT_BACKED_UP = setOf(
        "android_metadata", "sqlite_sequence", "sqlite_stat1", "sqlite_stat4",
        "map_tile", "offline_region", "offline_region_tile", "map_source", "map_place_name",
    )

    fun quote(identifier: String): String = "\"" + identifier.replace("\"", "\"\"") + "\""

    fun <T> query(driver: SqlDriver, sql: String, read: (SqlCursor) -> T): List<T> =
        driver.executeQuery(null, sql, { c ->
            val out = mutableListOf<T>()
            while (c.next().value) out += read(c)
            QueryResult.Value(out)
        }, 0).value

    fun tables(driver: SqlDriver): List<String> =
        query(driver, "SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name") { it.getString(0)!! }
            .filter { !it.startsWith("sqlite_") && it !in NOT_BACKED_UP }

    fun columns(driver: SqlDriver, table: String): List<TableColumn> =
        query(driver, "PRAGMA table_info(${quote(table)})") { TableColumn(it.getString(1)!!, it.getString(2).orEmpty()) }

    fun foreignKeys(driver: SqlDriver, table: String): List<ForeignKey> =
        query(driver, "PRAGMA foreign_key_list(${quote(table)})") { ForeignKey(it.getString(2)!!, it.getString(3)!!, it.getString(4) ?: "id") }

    fun count(driver: SqlDriver, table: String): Long = query(driver, "SELECT COUNT(*) FROM ${quote(table)}") { it.getLong(0) ?: 0L }.first()

    fun userVersion(driver: SqlDriver): Long = query(driver, "PRAGMA user_version") { it.getLong(0) ?: 0L }.first()

    /** Parents before children (self-references ignored). Tables in a cycle keep their name order at the end. */
    fun dependencyOrder(driver: SqlDriver, tables: List<String>): List<String> {
        val set = tables.toSet()
        val parents = tables.associateWith { t -> foreignKeys(driver, t).map { it.parentTable }.filter { it != t && it in set }.toSet() }
        val done = LinkedHashSet<String>()
        var progress = true
        while (done.size < tables.size && progress) {
            progress = false
            for (t in tables.sorted()) if (t !in done && parents.getValue(t).all { it in done }) { done += t; progress = true }
        }
        tables.sorted().forEach { done += it }
        return done.toList()
    }

    /** Problems `PRAGMA foreign_key_check` finds, as "child → parent" strings. Empty when consistent. */
    fun foreignKeyProblems(driver: SqlDriver, limit: Int = 20): List<String> =
        query(driver, "PRAGMA foreign_key_check") { "${it.getString(0)} row ${it.getLong(1)} → ${it.getString(2)}" }.take(limit)
}

/** A row read by [TableCopier]: values in column order, plus lookup by column name. */
class Row(private val columns: List<TableColumn>, val values: Array<Any?>) {
    operator fun get(column: String): Any? = columns.indexOfFirst { it.name == column }.takeIf { it >= 0 }?.let { values[it] }
    fun string(column: String): String? = get(column) as? String
}

object TableCopier {
    private fun read(c: SqlCursor, columns: List<TableColumn>): Array<Any?> = Array(columns.size) { i ->
        when (columns[i].kind) {
            TableColumn.Kind.LONG -> c.getLong(i)
            TableColumn.Kind.DOUBLE -> c.getDouble(i)
            TableColumn.Kind.STRING -> c.getString(i)
            TableColumn.Kind.BYTES -> c.getBytes(i)
        }
    }

    private fun SqlPreparedStatement.bind(i: Int, value: Any?) {
        when (value) {
            null -> bindString(i, null)
            is Long -> bindLong(i, value)
            is Double -> bindDouble(i, value)
            is String -> bindString(i, value)
            is ByteArray -> bindBytes(i, value)
            else -> bindString(i, value.toString())
        }
    }

    /**
     * Streams [table] from [from] into [to] (columns present in both; a column only in [to] gets its default).
     * [orIgnore] keeps rows already in [to] (same primary key). [accept] can skip rows. Returns rows written.
     */
    fun copy(from: SqlDriver, to: SqlDriver, table: String, orIgnore: Boolean = false, accept: ((Row) -> Boolean)? = null, onRow: ((Row) -> Unit)? = null): Int {
        val targetNames = SqlTables.columns(to, table).map { it.name }.toSet()
        val columns = SqlTables.columns(from, table).filter { it.name in targetNames }
        if (columns.isEmpty()) return 0
        val names = columns.joinToString(", ") { SqlTables.quote(it.name) }
        val insert = "INSERT ${if (orIgnore) "OR IGNORE " else ""}INTO ${SqlTables.quote(table)}($names) VALUES (${columns.joinToString(", ") { "?" }})"
        var written = 0
        from.executeQuery(null, "SELECT $names FROM ${SqlTables.quote(table)}", { c ->
            while (c.next().value) {
                val row = Row(columns, read(c, columns))
                if (accept != null && !accept(row)) continue
                val changed = to.execute(null, insert, columns.size) { row.values.forEachIndexed { i, v -> bind(i, v) } }.value
                if (changed > 0) { written++; onRow?.invoke(row) }
            }
            QueryResult.Unit
        }, 0)
        return written
    }

    fun ids(driver: SqlDriver, table: String, column: String = "id"): Set<String> =
        SqlTables.query(driver, "SELECT ${SqlTables.quote(column)} FROM ${SqlTables.quote(table)}") { it.getString(0) }.filterNotNull().toSet()
}
