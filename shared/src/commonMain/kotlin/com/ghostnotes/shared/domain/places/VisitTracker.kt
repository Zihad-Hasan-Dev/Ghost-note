package com.ghostnotes.shared.domain.places

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.GeoMath
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

sealed interface VisitEvent {
    val location: SavedLocation
    data class Arrived(override val location: SavedLocation, val visitNumber: Long) : VisitEvent
    data class Left(override val location: SavedLocation) : VisitEvent
}

/**
 * Remembers visits to the user's saved places from the GPS fixes the app already receives while a
 * location screen (Explore, Map, AR, Guide) is open. It starts no location updates of its own and
 * runs nothing in the background: a visit made while Ghost Notes is closed is not recorded. (Android
 * and iOS both stop or heavily limit background location for apps without a background-location
 * permission, which Ghost Notes does not ask for.)
 *
 * Arrival needs the fix within the place's radius (plus half the GPS error, at most 25 m); leaving
 * needs it 30 m beyond (plus the GPS error, at most 50 m), so GPS jitter at the edge does not create
 * a stream of short visits. A visit not seen for 30 minutes (the app was closed) ends at the last
 * moment it was seen.
 */
class VisitTracker(
    private val locations: SavedLocationRepository,
    private val visits: VisitRepository,
    private val settings: SettingsRepository,
    private val clock: AppClock = AppClock.System,
) {
    private val log = Logger.withTag("Visits")
    private val mutex = Mutex()
    private val _events = MutableSharedFlow<VisitEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<VisitEvent> = _events.asSharedFlow()
    private val listeners = ArrayList<suspend (GeoFix) -> Unit>()

    /**
     * Others that want the same live fixes (Phase 8: trails unlock their stops). They see every fix the location
     * screens receive, whether or not visits are recorded, and must not throw.
     */
    fun addFixListener(listener: suspend (GeoFix) -> Unit) { listeners += listener }

    /** Never throws: a failure to record a visit must not disturb the screen that got the fix. */
    suspend fun onFix(fix: GeoFix) {
        try {
            record(fix)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.w(e) { "Could not update visits" }
        }
        for (l in listeners.toList()) {
            try {
                l(fix)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                log.w(e) { "A fix listener failed" }
            }
        }
    }

    private suspend fun record(fix: GeoFix) {
        if (!settings.settings.value.recordVisits) return
        if (fix.horizontalAccuracyM > MAX_ACCURACY_M) return
        mutex.withLock {
            val now = clock.now()
            val places = locations.observeAll().first()
            if (places.isEmpty()) return
            val open = visits.openVisits().associateBy { it.locationId }.toMutableMap()
            for (place in places) {
                var visit = open[place.id]
                if (visit != null && now - visit.lastSeenAt > STALE_AFTER) {
                    visits.close(visit.id, visit.lastSeenAt)
                    visit = null
                }
                val d = GeoMath.distanceMeters(place.coordinate, fix.coordinate)
                val enter = place.radiusM + minOf(fix.horizontalAccuracyM * 0.5, 25.0)
                val exit = place.radiusM + EXIT_MARGIN_M + minOf(fix.horizontalAccuracyM, 50.0)
                when {
                    d <= enter && visit == null -> {
                        val r = visits.open(place.id, now)
                        if (r is AppResult.Ok) {
                            val n = visits.observeSummaries().first()[place.id]?.count ?: 1
                            log.i { "Arrived at '${place.label}' (visit $n)" }
                            _events.tryEmit(VisitEvent.Arrived(place, n))
                        }
                    }
                    d <= exit && visit != null -> if (now - visit.lastSeenAt >= TOUCH_EVERY) visits.touch(visit.id, now)
                    d > exit && visit != null -> {
                        val leftAt = if (now - visit.lastSeenAt < 5.minutes) now else visit.lastSeenAt
                        visits.close(visit.id, leftAt)
                        log.i { "Left '${place.label}'" }
                        _events.tryEmit(VisitEvent.Left(place))
                    }
                }
            }
        }
    }

    companion object {
        const val MAX_ACCURACY_M = 150.0
        const val EXIT_MARGIN_M = 30.0
        val STALE_AFTER = 30.minutes
        val TOUCH_EVERY = 60.seconds
    }
}
