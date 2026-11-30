package com.ghostnotes.shared.core

import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import co.touchlab.kermit.platformLogWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.io.writeString
import kotlin.time.Instant

data class LogEntry(
    val timestampMillis: Long,
    val severity: Severity,
    val tag: String,
    val message: String,
    val throwableSummary: String?,
) {
    fun format(): String {
        val time = Instant.fromEpochMilliseconds(timestampMillis).toString()
        val level = severity.name.first()
        return buildString {
            append(time).append(' ').append(level).append('/').append(tag).append(": ").append(message)
            if (throwableSummary != null) append(" | ").append(throwableSummary)
        }
    }
}

/**
 * Keeps the most recent log lines in memory for the Diagnostics screen.
 * This buffer is the only place in-app logs are shown, and nothing ever leaves the device.
 */
class DiagnosticsLogBuffer(
    private val capacity: Int = 500,
    private val clock: AppClock = AppClock.System,
) : LogWriter() {
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
        val entry = LogEntry(clock.now().toEpochMilliseconds(), severity, tag, message, throwable?.summary())
        _entries.update { current ->
            if (current.size >= capacity) current.drop(current.size - capacity + 1) + entry else current + entry
        }
    }

    fun clear() = _entries.update { emptyList() }
}

/**
 * Writes log lines to a rotating file in the app's private logs folder.
 * Writes happen on a background coroutine, so logging never blocks the caller.
 */
class FileLogWriter(
    private val directory: Path,
    scope: CoroutineScope,
    private val maxBytes: Long = 512 * 1024,
    private val minSeverity: Severity = Severity.Info,
    private val clock: AppClock = AppClock.System,
) : LogWriter() {
    private val channel = Channel<String>(capacity = 1024)
    val currentFile: Path = Path(directory, "ghostnotes.log")
    private val rotatedFile: Path = Path(directory, "ghostnotes.1.log")

    init {
        scope.launch {
            for (line in channel) {
                runCatching { append(line) }
            }
        }
    }

    override fun isLoggable(tag: String, severity: Severity): Boolean = severity >= minSeverity

    override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
        val line = LogEntry(clock.now().toEpochMilliseconds(), severity, tag, message, throwable?.summary()).format()
        channel.trySend(line)
    }

    private fun append(line: String) {
        if (!SystemFileSystem.exists(directory)) SystemFileSystem.createDirectories(directory)
        val size = SystemFileSystem.metadataOrNull(currentFile)?.size ?: 0L
        if (size > maxBytes) {
            if (SystemFileSystem.exists(rotatedFile)) SystemFileSystem.delete(rotatedFile)
            SystemFileSystem.atomicMove(currentFile, rotatedFile)
        }
        SystemFileSystem.sink(currentFile, append = true).buffered().use { it.writeString(line + "\n") }
    }
}

/** Records an uncaught crash to disk synchronously, because the process is about to die. */
class CrashRecorder(private val directory: Path, private val clock: AppClock = AppClock.System) {
    val crashFile: Path = Path(directory, "last_crash.txt")

    fun record(threadName: String, throwable: Throwable) {
        runCatching {
            if (!SystemFileSystem.exists(directory)) SystemFileSystem.createDirectories(directory)
            SystemFileSystem.sink(crashFile, append = false).buffered().use {
                it.writeString("time=${clock.now()}\nthread=$threadName\n${throwable.stackTraceToString()}")
            }
        }
    }

    fun readLastCrash(): String? = runCatching {
        if (!SystemFileSystem.exists(crashFile)) return null
        SystemFileSystem.source(crashFile).buffered().use { it.readString() }
    }.getOrNull()

    fun clear() {
        runCatching { if (SystemFileSystem.exists(crashFile)) SystemFileSystem.delete(crashFile) }
    }
}

internal fun Throwable.summary(): String = "${this::class.simpleName}: ${message ?: "(no message)"}"

/** Sets up the global Kermit logger. Call once during app start. */
object GhostLogging {
    fun install(buffer: DiagnosticsLogBuffer, fileWriter: FileLogWriter?, verbose: Boolean) {
        val writers = buildList {
            add(platformLogWriter())
            add(buffer)
            if (fileWriter != null) add(fileWriter)
        }
        Logger.setLogWriters(writers)
        Logger.setMinSeverity(if (verbose) Severity.Debug else Severity.Info)
        Logger.setTag("GhostNotes")
    }
}
