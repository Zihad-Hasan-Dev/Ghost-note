package com.ghostnotes.ui.di

import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.ui.StartupViewModel
import com.ghostnotes.ui.feature.studio.StudioSaver
import com.ghostnotes.ui.feature.studio.audio.AudioStudioViewModel
import com.ghostnotes.ui.feature.studio.canvas.CanvasStudioViewModel
import com.ghostnotes.ui.feature.studio.model.ModelStudioViewModel
import com.ghostnotes.ui.feature.studio.photo.PhotoStudioViewModel
import com.ghostnotes.ui.feature.studio.sticker.StickerStudioViewModel
import com.ghostnotes.ui.feature.studio.text.TextStudioViewModel
import com.ghostnotes.ui.media.MediaLoader
import com.ghostnotes.ui.feature.explore.ExploreViewModel
import com.ghostnotes.ui.feature.ar.ArViewModel
import com.ghostnotes.ui.feature.library.LibraryViewModel
import com.ghostnotes.ui.feature.library.FoldersViewModel
import com.ghostnotes.ui.feature.library.TagsViewModel
import com.ghostnotes.ui.feature.library.LabelsViewModel
import com.ghostnotes.ui.feature.library.DuplicatesViewModel
import com.ghostnotes.ui.feature.library.ObjectDetailViewModel
import com.ghostnotes.ui.feature.map.MapViewModel
import com.ghostnotes.ui.feature.map.OfflineMapsViewModel
import com.ghostnotes.ui.feature.guide.GuideViewModel
import com.ghostnotes.ui.feature.places.CollectionsViewModel
import com.ghostnotes.ui.feature.places.LocationDetailViewModel
import com.ghostnotes.ui.feature.places.LocationHistoryViewModel
import com.ghostnotes.ui.feature.places.MapFocusBus
import com.ghostnotes.ui.feature.places.PlaceEditorViewModel
import com.ghostnotes.ui.feature.places.PlacesViewModel
import com.ghostnotes.ui.feature.settings.DiagnosticsViewModel
import com.ghostnotes.ui.feature.settings.PermissionsViewModel
import com.ghostnotes.ui.feature.settings.SettingsViewModel
import org.koin.core.module.dsl.viewModel
import com.ghostnotes.ui.feature.special.MemoriesViewModel
import com.ghostnotes.ui.feature.settings.RemindersViewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.module

val uiModule = module {
    viewModel { StartupViewModel(get(), get(), get(), get()) }
    viewModelOf(::ExploreViewModel)
    single { MapFocusBus() }
    viewModel {
        MapViewModel(get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get())
    }
    viewModel { (objectId: String, placeId: String, lat: Double, lon: Double, label: String) ->
        GuideViewModel(objectId, placeId, lat, lon, label, get(), get(), get(), get(), get(), get(), get(), get(), get())
    }
    viewModel { (placeId: String, lat: Double, lon: Double) -> PlaceEditorViewModel(placeId, lat, lon, get(), get(), get()) }
    viewModel { (id: String) -> LocationDetailViewModel(id, get(), get(), get(), get(), get(), get()) }
    viewModelOf(::PlacesViewModel)
    viewModelOf(::LocationHistoryViewModel)
    viewModel { CollectionsViewModel(get(), get(), getOrNull()) }
    viewModelOf(::OfflineMapsViewModel)
    viewModel { (kind: String, id: String) -> LibraryViewModel(kind, id, get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), getOrNull()) }
    viewModelOf(::FoldersViewModel)
    viewModelOf(::TagsViewModel)
    viewModelOf(::LabelsViewModel)
    viewModelOf(::DuplicatesViewModel)
    viewModelOf(::SettingsViewModel)
    viewModelOf(::PermissionsViewModel)
    viewModelOf(::DiagnosticsViewModel)
    // Phase 9: security, backup and offline reliability.
    viewModel { com.ghostnotes.ui.feature.security.LockViewModel(get()) }
    viewModel { com.ghostnotes.ui.feature.security.SecurityViewModel(get(), get(), get(), get(), get(), get()) }
    viewModel { com.ghostnotes.ui.feature.data.BackupViewModel(get(), get(), get(), get(), get(), get()) }
    viewModel { com.ghostnotes.ui.feature.data.StorageViewModel(get(), get(), get(), get(), get(), get()) }
    viewModel { com.ghostnotes.ui.feature.data.IntegrityViewModel(get()) }
    viewModel { com.ghostnotes.ui.feature.data.RecoveryViewModel(get(), get(), get(), get()) }
    viewModel { com.ghostnotes.ui.feature.data.PrivacyViewModel(get(), get(), get(), get(), get(), get(), get()) }
    viewModel { (placeObjectId: String, focusObjectId: String) ->
        ArViewModel(placeObjectId, focusObjectId, get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), getOrNull())
    }
    // The object id is passed as a plain String parameter (GhostId is a value class, which is
    // unboxed on the JVM, so it is wrapped here explicitly).
    viewModel { (objectId: String) -> ObjectDetailViewModel(GhostId(objectId), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), getOrNull()) }

    // Phase 7: time, visibility and special experiences.
    viewModel { (objectId: String) -> com.ghostnotes.ui.feature.special.SpecialViewModel(objectId, get(), get(), get(), get(), get(), getOrNull()) }
    viewModelOf(::MemoriesViewModel)
    viewModel { (objectId: String, momentId: String) -> com.ghostnotes.ui.feature.special.MomentEditorViewModel(objectId, momentId, get(), get(), get()) }
    viewModelOf(::RemindersViewModel)

    // Phase 8: sounds, trails and treasure hunts.
    viewModel { com.ghostnotes.ui.feature.sounds.SoundsViewModel(get(), get(), get()) }
    viewModel { com.ghostnotes.ui.feature.trails.TrailsViewModel(get()) }
    viewModel { (trailId: String, kind: String) -> com.ghostnotes.ui.feature.trails.TrailEditorViewModel(trailId, kind, get(), get(), get(), get(), get()) }
    viewModel { (trailId: String, stopId: String) -> com.ghostnotes.ui.feature.trails.StopEditorViewModel(trailId, stopId, get(), get(), get(), get(), get(), get(), get()) }
    viewModel { (trailId: String) -> com.ghostnotes.ui.feature.trails.TrailPlayViewModel(trailId, get(), get(), get(), get(), get(), get(), get(), get(), get(), get()) }

    // Creation studio. An empty objectId means "create new".
    single { MediaLoader(get(), get(), get<com.ghostnotes.shared.core.DeviceProfile>().budget.imageCacheBytes, get()) }
    single { StudioSaver(get(), get(), get(), get(), get(), get(), get(), get(), drafts = getOrNull(), lifecycle = getOrNull()) }
    viewModel { (objectId: String) -> TextStudioViewModel(objectId, get()) }
    viewModel { (objectId: String, handwriting: Boolean) -> CanvasStudioViewModel(objectId, handwriting, get(), get(), get(), get(), get(), get()) }
    viewModel { (objectId: String) -> PhotoStudioViewModel(objectId, get(), get(), get(), get(), get()) }
    viewModel { (objectId: String) -> AudioStudioViewModel(objectId, get(), get(), get(), get(), get()) }
    viewModel { (objectId: String) -> StickerStudioViewModel(objectId, get()) }
    viewModel { (objectId: String, modelId: String) -> ModelStudioViewModel(objectId, modelId, get(), get(), get()) }
    single { com.ghostnotes.ui.media.ModelLoader(get(), get(), get<com.ghostnotes.shared.core.DeviceProfile>().budget, get()) }
    viewModel { com.ghostnotes.ui.feature.models.ModelLibraryViewModel(get(), get(), get()) }
}
