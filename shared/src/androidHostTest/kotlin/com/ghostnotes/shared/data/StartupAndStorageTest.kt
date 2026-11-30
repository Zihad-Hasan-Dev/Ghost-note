package com.ghostnotes.shared.data

import co.touchlab.kermit.Severity
import com.ghostnotes.shared.app.AppInitializer
import com.ghostnotes.shared.app.StartupState
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppInfo
import com.ghostnotes.shared.core.CrashRecorder
import com.ghostnotes.shared.core.FileLogWriter
import com.ghostnotes.shared.core.Platform
import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.data.db.SqlDriverFactory
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.data.repository.SqlSettingsRepository
import com.ghostnotes.shared.domain.spatial.SpatialCapability
import com.ghostnotes.shared.domain.spatial.SpatialCapabilityChecker
import com.ghostnotes.shared.domain.spatial.SpatialPlatform
import com.ghostnotes.shared.platform.Hashing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakeCapability : SpatialCapabilityChecker {
    override val capability: StateFlow<SpatialCapability> = MutableStateFlow(SpatialCapability.Checking)
    override suspend fun refresh() = SpatialCapability(SpatialPlatform.NONE, SpatialCapability.Availability.UNSUPPORTED)
}

private val testAppInfo = AppInfo("Ghost Notes", "0.1.0", 1, true, Platform.ANDROID, "JVM", "host")

class StartupAndStorageTest {
    private lateinit var dirs: TempDirectories
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @BeforeTest fun setUp() { dirs = TempDirectories() }

    @AfterTest fun tearDown() {
        scope.cancel()
        dirs.delete()
    }

    private fun initializer(provider: DatabaseProvider) = AppInitializer(
        directories = dirs,
        databaseProvider = provider,
        settings = SqlSettingsRepository(provider, ImmediateDispatchers),
        mediaFiles = MediaFileStore(dirs.media),
        crashRecorder = CrashRecorder(dirs.logs),
        capabilityChecker = FakeCapability(),
        appInfo = testAppInfo,
        dispatchers = ImmediateDispatchers,
        appScope = scope,
    )

    @Test
    fun startupCreatesFoldersAndOpensDatabase() = runTest {
        val provider = newProvider(dirs)
        val state = initializer(provider).initialize()
        assertIs<StartupState.Ready>(state)
        assertNull(state.previousCrash)
        listOf(dirs.root, dirs.media, dirs.logs).forEach { assertTrue(File(it.toString()).isDirectory, "$it missing") }
        provider.close()
    }

    @Test
    fun databaseFailureIsReportedAndRetrySucceeds() = runTest {
        var failNext = true
        val real = jdbcDriverFactory(File(dirs.databaseFile.toString()))
        val flaky = SqlDriverFactory { schema, name ->
            if (failNext) { failNext = false; error("disk I/O error") }
            real.create(schema, name)
        }
        val provider = DatabaseProvider(flaky, dirs.databaseFile, Path(dirs.root, "backups"))
        val init = initializer(provider)

        val first = init.initialize()
        assertIs<StartupState.Failed>(first)
        assertIs<AppError.Database>(first.error)

        // Retry, as the startup screen's Retry button does: the failed open was not cached.
        assertIs<StartupState.Ready>(init.initialize())
        provider.close()
    }

    @Test
    fun previousCrashIsReportedOnNextStartup() = runTest {
        CrashRecorder(dirs.logs).record("main", IllegalStateException("kaboom"))
        val provider = newProvider(dirs)
        val state = initializer(provider).initialize()
        assertIs<StartupState.Ready>(state)
        assertTrue(state.previousCrash!!.contains("kaboom"))
        provider.close()
    }

    @Test
    fun userVersionIsReadFromFileHeaderWithoutOpening() {
        assertNull(DatabaseProvider.readUserVersion(Path(dirs.base.absolutePath, "missing.db")))
        val notSqlite = File(dirs.base, "junk.db").apply { writeText("x".repeat(200)) }
        assertNull(DatabaseProvider.readUserVersion(Path(notSqlite.absolutePath)))

        val provider = newProvider(dirs)
        provider.database.appSettingQueries.countAll().executeAsOne()
        provider.close()
        assertEquals(com.ghostnotes.shared.db.GhostDatabase.Schema.version, DatabaseProvider.readUserVersion(dirs.databaseFile))
    }

    @Test
    fun fileLogWriterWritesAndRotates() = runBlocking {
        val writer = FileLogWriter(dirs.logs, scope, maxBytes = 200, minSeverity = Severity.Info)
        assertTrue(!writer.isLoggable("T", Severity.Debug))
        repeat(20) { writer.log(Severity.Info, "line $it with some padding text", "Test", null) }
        val current = File(writer.currentFile.toString())
        var waited = 0
        while (waited < 3_000 && !(current.exists() && current.readText().contains("line 19"))) { delay(25); waited += 25 }
        assertTrue(current.readText().contains("line 19"))
        assertTrue(File(dirs.logs.toString(), "ghostnotes.1.log").exists(), "log should have rotated")
    }

    @Test
    fun crashRecorderRoundTrip() {
        val r = CrashRecorder(dirs.logs)
        assertNull(r.readLastCrash())
        r.record("worker-1", RuntimeException("oops"))
        val text = assertNotNull(r.readLastCrash())
        assertTrue(text.contains("thread=worker-1") && text.contains("oops"))
        r.clear()
        assertNull(r.readLastCrash())
    }

    @Test
    fun sha256MatchesKnownVectors() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Hashing.sha256Hex(ByteArray(0)))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Hashing.sha256Hex("abc".encodeToByteArray()))
    }
}
