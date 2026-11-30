package com.ghostnotes.ui.common

import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.LocationAvailability
import com.ghostnotes.shared.platform.LocationProvider
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.shared.platform.PermissionStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

data class LocationUiState(
    val permission: PermissionStatus,
    val availability: LocationAvailability,
    val fix: GeoFix? = null,
    /** True while the fix comes from the cached last-known location, not a live update. */
    val isStale: Boolean = false,
    val error: String? = null,
) {
    companion object {
        val Initial = LocationUiState(PermissionStatus.NOT_DETERMINED, LocationAvailability.PERMISSION_MISSING)
    }
}

/**
 * Live location state that responds to permission changes. Collect it through `stateIn(WhileSubscribed)`
 * from a lifecycle-aware collector. GPS updates then stop when the screen leaves the foreground.
 */
fun observeLocation(
    permissions: PermissionController,
    provider: LocationProvider,
    intervalMillis: Long = 5_000,
    /** Sees every live fix (the visit tracker uses this; it starts no GPS of its own). */
    onFix: suspend (GeoFix) -> Unit = {},
): Flow<LocationUiState> =
    permissions.changes
        .onStart { emit(Unit) }
        .map { permissions.status(AppPermission.LOCATION) to provider.availability() }
        .flatMapLatest { (permission, availability) ->
            if (availability != LocationAvailability.AVAILABLE) {
                flow { emit(LocationUiState(permission, availability)) }
            } else {
                provider.updates(intervalMillis)
                    .map { onFix(it); LocationUiState(permission, availability, fix = it) }
                    .onStart {
                        val last = provider.lastKnown()
                        emit(LocationUiState(permission, availability, fix = last, isStale = last != null))
                    }
                    .catch { emit(LocationUiState(permission, availability, error = it.message ?: "Location error")) }
            }
        }
