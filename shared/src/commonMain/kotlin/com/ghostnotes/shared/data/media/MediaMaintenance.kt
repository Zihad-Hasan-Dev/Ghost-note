package com.ghostnotes.shared.data.media

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.model.MediaKind
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

/**
 * Startup cleanup for saves that were interrupted (for example the app was killed mid-save):
 *  - rows for files that were stored but never attached to an object, older than [graceAge];
 *  - files in the media folders that no row refers to.
 *
 * It runs during startup, before any screen can save, so it never races with a save in progress.
 */
class MediaMaintenance(
    private val database: GhostDatabase,
    private val files: MediaFileStore,
    private val clock: AppClock = AppClock.System,
    private val graceAge: Duration = 24.hours,
) {
    private val log = Logger.withTag("MediaMaintenance")

    data class Report(val unattachedRowsRemoved: Int, val orphanFilesRemoved: Int)

    fun sweep(): Report {
        val q = database.mediaAssetQueries
        val cutoff = (clock.now() - graceAge).toEpochMilliseconds()
        val stale = q.selectUnattachedBefore(cutoff).executeAsList()
        stale.forEach { row ->
            q.deleteById(row.id)
            files.delete(row.relative_path)
        }

        val known = q.selectAllPaths().executeAsList().toHashSet()
        var orphans = 0
        for (kind in MediaKind.entries) {
            val dir = Path(files.root, kind.directoryName)
            if (!SystemFileSystem.exists(dir)) continue
            for (file in SystemFileSystem.list(dir)) {
                val relative = "${kind.directoryName}/${file.name}"
                if (relative !in known && SystemFileSystem.metadataOrNull(file)?.isRegularFile == true) {
                    if (files.delete(relative)) orphans++
                }
            }
        }
        if (stale.isNotEmpty() || orphans > 0) log.i { "Removed ${stale.size} unattached media row(s) and $orphans orphan file(s)" }
        return Report(stale.size, orphans)
    }
}
