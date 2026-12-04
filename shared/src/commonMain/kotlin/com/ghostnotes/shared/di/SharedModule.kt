package com.ghostnotes.shared.di

import com.ghostnotes.shared.app.AppInitializer
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppLifecycleTracker
import com.ghostnotes.shared.core.CrashRecorder
import com.ghostnotes.shared.core.DefaultDispatcherProvider
import com.ghostnotes.shared.core.DiagnosticsLogBuffer
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.FileLogWriter
import com.ghostnotes.shared.core.GhostLogging
import com.ghostnotes.shared.core.IdGenerator
import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.data.db.SqlDatabaseInfo
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.data.media.MediaMaintenance
import com.ghostnotes.shared.data.repository.SqlGhostComposer
import com.ghostnotes.shared.data.repository.SqlStylePresetRepository
import com.ghostnotes.shared.domain.repository.GhostComposer
import com.ghostnotes.shared.domain.repository.StylePresetRepository
import com.ghostnotes.shared.data.repository.FileMediaRepository
import com.ghostnotes.shared.data.repository.SqlGhostObjectRepository
import com.ghostnotes.shared.data.repository.SqlPlacementRepository
import com.ghostnotes.shared.data.repository.SqlSettingsRepository
import com.ghostnotes.shared.domain.repository.DatabaseInfo
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.repository.MediaRepository
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.spatial.DiscoveryEngine
import com.ghostnotes.shared.domain.spatial.PlacementResolver
import com.ghostnotes.shared.domain.spatial.SpatialTrackingEngine
import com.ghostnotes.shared.domain.spatial.ar.ArSessionCoordinator
import com.ghostnotes.shared.domain.repository.SpatialPlacementService
import com.ghostnotes.shared.data.repository.SqlSpatialPlacementService
import com.ghostnotes.shared.platform.AppDirectories
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.io.files.Path
import com.ghostnotes.shared.data.repository.SqlCollectionRepository
import com.ghostnotes.shared.data.repository.SqlMapTileStore
import com.ghostnotes.shared.data.repository.SqlPlaceNameIndex
import com.ghostnotes.shared.data.repository.SqlSavedLocationRepository
import com.ghostnotes.shared.data.repository.SqlVisitRepository
import com.ghostnotes.shared.domain.map.MapTileService
import com.ghostnotes.shared.domain.map.MapTileStore
import com.ghostnotes.shared.domain.map.OfflineRegionManager
import com.ghostnotes.shared.domain.map.PlaceNameIndex
import com.ghostnotes.shared.domain.places.CollectionRepository
import com.ghostnotes.shared.domain.places.SavedLocationRepository
import com.ghostnotes.shared.domain.places.VisitRepository
import com.ghostnotes.shared.domain.places.VisitTracker
import org.koin.core.KoinApplication
import org.koin.core.context.startKoin
import org.koin.core.module.Module
import org.koin.dsl.KoinAppDeclaration
import org.koin.dsl.bind
import org.koin.dsl.module

/** A process-wide scope for work that outlives any screen (log writing, capability checks). */
class ApplicationScope(val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default))

val sharedModule: Module = module {
    single<DispatcherProvider> { DefaultDispatcherProvider }
    single { AppClock.System }
    single { IdGenerator.Uuid }
    single { ApplicationScope() }
    single { AppLifecycleTracker(get()) }
    // Phase 10: caches give memory back when the platform asks (onTrimMemory / memory warnings).
    single {
        com.ghostnotes.shared.core.MemoryPressure().also { p ->
            p.register("posed-meshes") { level -> com.ghostnotes.shared.domain.model3d.ModelMeshes.trim(level) }
        }
    }
    single { DiagnosticsLogBuffer(clock = get()) }
    single { CrashRecorder(get<AppDirectories>().logs, get()) }
    single { FileLogWriter(get<AppDirectories>().logs, get<ApplicationScope>().scope, clock = get()) }

    single {
        val dirs = get<AppDirectories>()
        DatabaseProvider(get(), dirs.databaseFile, Path(dirs.root, "backups"), get())
    }
    single { get<DatabaseProvider>().database }
    single { MediaFileStore(get<AppDirectories>().media) }

    single { SqlPlacementRepository(get(), get()) } bind PlacementRepository::class
    single<GhostObjectRepository> { SqlGhostObjectRepository(get(), get(), get(), get(), get(), get()) }
    single<MediaRepository> { FileMediaRepository(get(), get(), get(), get(), get(), get(), get<com.ghostnotes.shared.domain.special.VaultSession>()) }
    single { SqlSettingsRepository(get(), get(), get()) } bind SettingsRepository::class
    single<DatabaseInfo> { SqlDatabaseInfo(get(), get()) }

    single { DiscoveryEngine(get()) }
    single<SpatialPlacementService> { SqlSpatialPlacementService(get(), get(), get(), get(), get(), get()) }
    // The shared AR brain on top of the platform's native ArEngine. Everything that asks
    // "where exactly is this ghost?" goes through it.
    single { ArSessionCoordinator(get(), get(), get(), get<ApplicationScope>().scope) } bind SpatialTrackingEngine::class
    single { PlacementResolver() }
    single { MediaMaintenance(get(), get(), get()) }
    single<GhostComposer> { SqlGhostComposer(get(), get(), get(), get(), get(), get(), get()) }
    single<StylePresetRepository> { SqlStylePresetRepository(get(), get(), get(), get()) }
    // Phase 5: places, visits, collections, map tiles.
    single<SavedLocationRepository> { SqlSavedLocationRepository(get(), get(), get(), get()) }
    single<VisitRepository> { SqlVisitRepository(get(), get(), get()) }
    single<CollectionRepository> { SqlCollectionRepository(get(), get(), get(), get()) }
    // Phase 6: library organisation.
    single<com.ghostnotes.shared.domain.library.FolderRepository> { com.ghostnotes.shared.data.repository.SqlFolderRepository(get(), get(), get(), get()) }
    single<com.ghostnotes.shared.domain.library.TagRepository> { com.ghostnotes.shared.data.repository.SqlTagRepository(get(), get(), get()) }
    single<com.ghostnotes.shared.domain.library.LabelRepository> { com.ghostnotes.shared.data.repository.SqlLabelRepository(get(), get(), get(), get()) }
    single<com.ghostnotes.shared.domain.library.LibraryRepository> { com.ghostnotes.shared.data.repository.SqlLibraryRepository(get(), get(), get(), get()) }
    single { VisitTracker(get(), get(), get(), get()) }
    // Phase 7: time, visibility and special experiences.
    single { com.ghostnotes.shared.domain.special.VaultSession(get(), get(), get<ApplicationScope>().scope) }
    single<com.ghostnotes.shared.domain.special.SpecialRepository> { com.ghostnotes.shared.data.repository.SqlSpecialRepository(get(), get(), get()) }
    single<com.ghostnotes.shared.domain.special.MomentRepository> { com.ghostnotes.shared.data.repository.SqlMomentRepository(get(), get(), get(), get()) }
    single { com.ghostnotes.shared.domain.special.ProtectionService(get(), get(), get(), get(), get()) }
    single { com.ghostnotes.shared.domain.special.CollectionLockService(get(), get(), get()) }
    single { com.ghostnotes.shared.domain.special.ReminderScheduler(get(), get(), get(), get(), get(), get<ApplicationScope>().scope, get()) }
    single { com.ghostnotes.shared.platform.OpenRequestBus() }
    // Phase 8: trails, treasure hunts, custom brushes, the 3D model library.
    single<com.ghostnotes.shared.domain.trails.TrailRepository> { com.ghostnotes.shared.data.repository.SqlTrailRepository(get(), get(), get(), get(), get(), get()) }
    single {
        com.ghostnotes.shared.domain.trails.TrailPlayService(get(), get(), get(), get()).also { play ->
            // Trails see the same live fixes as visits: only while a location screen is open.
            get<VisitTracker>().addFixListener(play::onFix)
        }
    }
    single<com.ghostnotes.shared.domain.model3d.ModelAssetRepository> { com.ghostnotes.shared.data.repository.SqlModelAssetRepository(get(), get(), get(), get(), get(), get()) }
    single<com.ghostnotes.shared.data.repository.CustomBrushRepository> { com.ghostnotes.shared.data.repository.SqlCustomBrushRepository(get(), get(), get(), get()) }
    single<MapTileStore> { SqlMapTileStore(get(), MediaFileStore(Path(get<AppDirectories>().root, "maps")), get(), get()) }
    single<PlaceNameIndex> { SqlPlaceNameIndex(get(), get()) }
    // Phase 9: every network request goes through the network log (Settings → Privacy shows it).
    single { com.ghostnotes.shared.data.maintenance.NetworkLog(get()) }
    single {
        MapTileService(
            get(), com.ghostnotes.shared.data.maintenance.LoggingHttpClient(get(), get()), get(), get(), get(), get(), get<ApplicationScope>().scope,
            connectivity = getOrNull(), clock = get(),
        )
    }

    // Phase 9: security, backup and offline reliability.
    single { com.ghostnotes.shared.domain.security.SecurePreferences(get()) }
    single { com.ghostnotes.shared.domain.security.BiometricGate(getOrNull<com.ghostnotes.shared.platform.BiometricAuthenticator>() ?: com.ghostnotes.shared.platform.NoBiometrics) }
    single {
        com.ghostnotes.shared.domain.security.AppLockService(get(), get(), get(), get(), get<ApplicationScope>().scope, get())
    }
    single {
        com.ghostnotes.shared.domain.security.ProtectedBiometrics(
            getOrNull<com.ghostnotes.shared.platform.BiometricAuthenticator>() ?: com.ghostnotes.shared.platform.NoBiometrics, get(), get(), get(),
        )
    }
    single { com.ghostnotes.shared.data.backup.DataOperationGate() }
    single {
        val settingsRepo = get<SqlSettingsRepository>()
        val vault = get<com.ghostnotes.shared.domain.special.VaultSession>()
        com.ghostnotes.shared.data.backup.BackupService(
            get(), get(), get(), get(), get(), get(), get(), get(), get(),
            afterRestore = { settingsRepo.load(); vault.lockAll("restore") },
        )
    }
    single {
        com.ghostnotes.shared.data.drafts.DraftRecoveryStore(
            Path(get<AppDirectories>().root, "drafts"), get(), get(), get<com.ghostnotes.shared.domain.special.VaultSession>(),
        )
    }
    single { com.ghostnotes.shared.data.maintenance.IntegrityService(get(), get(), get(), get(), get(), get(), get(), get()) }
    single { com.ghostnotes.shared.data.maintenance.DatabaseRecovery(get(), get(), get(), get(), get()) }
    single { com.ghostnotes.shared.data.maintenance.StorageDashboard(get(), get(), get(), get(), get()) }
    single { com.ghostnotes.shared.data.maintenance.Housekeeping(get(), get(), get(), get()) }
    single {
        val settingsRepo = get<SqlSettingsRepository>()
        com.ghostnotes.shared.data.maintenance.DataEraser(
            get(), get(), get(), get(), get(), get(),
            getOrNull<com.ghostnotes.shared.platform.BiometricAuthenticator>() ?: com.ghostnotes.shared.platform.NoBiometrics,
            get(), get(), get(), get(), afterErase = { settingsRepo.load() },
        )
    }
    single { com.ghostnotes.shared.data.backup.SchedulerConfig() }
    single { com.ghostnotes.shared.data.backup.BackupScheduler(get(), get(), get(), get(), get(), get<ApplicationScope>().scope, get(), get(), get()) }
    single { OfflineRegionManager(get(), get(), get(), get<ApplicationScope>().scope, get(), get()) }

    single {
        AppInitializer(
            get(), get(), get(), get(), get(), get(), get(), get(), get<ApplicationScope>().scope,
            mediaMaintenance = { get<MediaMaintenance>() },
            damagedNotice = { get<com.ghostnotes.shared.data.maintenance.DatabaseRecovery>().damagedNotice() },
            mapMaintenance = {
                get<OfflineRegionManager>().markInterrupted()
                get<MapTileStore>().trim(MapTileService.CACHE_LIMIT_BYTES)
            },
            // Local notifications follow the user's capsules and memories from now on.
            onReady = {
                get<com.ghostnotes.shared.domain.special.ReminderScheduler>().start()
                // Created now so it hears the first location fix.
                get<com.ghostnotes.shared.domain.trails.TrailPlayService>()
                // Phase 9: automatic backups, retention, unsaved work from a crash.
                get<com.ghostnotes.shared.data.backup.BackupScheduler>().start()
            },
        )
    }
}

/**
 * Starts dependency injection and logging. Each platform calls this once at process start
 * (Android `Application.onCreate`, iOS app init), passing its native service module.
 */
fun initGhostNotes(platformModule: Module, extraModules: List<Module> = emptyList(), appDeclaration: KoinAppDeclaration = {}): KoinApplication {
    val app = startKoin {
        appDeclaration()
        modules(listOf(platformModule, sharedModule) + extraModules)
    }
    val koin = app.koin
    GhostLogging.install(
        buffer = koin.get<DiagnosticsLogBuffer>(),
        fileWriter = runCatching { koin.get<FileLogWriter>() }.getOrNull(),
        verbose = false,
    )
    return app
}
