package com.ghostnotes.shared.platform

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.LocationSource
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreLocation.CLLocation
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLLocationAccuracyBest
import platform.Foundation.NSError
import platform.Foundation.timeIntervalSince1970
import platform.darwin.NSObject
import kotlin.time.Duration

/** iOS location through Core Location. Every CLLocationManager call runs on the main thread. */
class IosLocationProvider : LocationProvider {
    private val log = Logger.withTag("Location")
    private val statusManager = CLLocationManager()

    override fun availability(): LocationAvailability {
        if (!CLLocationManager.locationServicesEnabled()) return LocationAvailability.SERVICES_DISABLED
        return when (statusManager.authorizationStatus) {
            kCLAuthorizationStatusAuthorizedWhenInUse, kCLAuthorizationStatusAuthorizedAlways -> LocationAvailability.AVAILABLE
            else -> LocationAvailability.PERMISSION_MISSING
        }
    }

    override suspend fun lastKnown(): GeoFix? =
        if (availability() == LocationAvailability.AVAILABLE) statusManager.location?.toGeoFix() else null

    override suspend fun currentFix(timeout: Duration): AppResult<GeoFix> {
        when (availability()) {
            LocationAvailability.PERMISSION_MISSING -> return AppResult.Err(AppError.Permission("LOCATION", "Location permission not granted"))
            LocationAvailability.SERVICES_DISABLED -> return AppResult.Err(AppError.Location("Location Services are turned off"))
            LocationAvailability.UNSUPPORTED -> return AppResult.Err(AppError.Unsupported("Location not supported"))
            LocationAvailability.AVAILABLE -> Unit
        }
        val fix = withTimeoutOrNull(timeout) { updates(1_000).first() }
        return if (fix != null) AppResult.Ok(fix) else AppResult.Err(AppError.Location("No location fix within ${timeout.inWholeSeconds} s"))
    }

    override fun updates(intervalMillis: Long): Flow<GeoFix> = callbackFlow {
        val manager = CLLocationManager()
        val delegate = LocationDelegate(
            onLocation = { trySend(it.toGeoFix()) },
            onError = { log.w { "Core Location error: ${it.localizedDescription}" } },
        )
        manager.delegate = delegate
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.startUpdatingLocation()
        log.d { "Core Location updates started" }
        awaitClose {
            manager.stopUpdatingLocation()
            manager.delegate = null
            log.d { "Core Location updates stopped" }
        }
    }.flowOn(Dispatchers.Main)
}

@Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")
private class LocationDelegate(
    private val onLocation: (CLLocation) -> Unit,
    private val onError: (NSError) -> Unit,
) : NSObject(), CLLocationManagerDelegateProtocol {
    override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
        (didUpdateLocations.lastOrNull() as? CLLocation)?.let(onLocation)
    }

    override fun locationManager(manager: CLLocationManager, didFailWithError: NSError) {
        onError(didFailWithError)
    }
}

internal fun CLLocation.toGeoFix(): GeoFix {
    val (lat, lon) = coordinate.useContents { latitude to longitude }
    return GeoFix(
        coordinate = GeoCoordinate(lat, lon),
        horizontalAccuracyM = if (horizontalAccuracy >= 0) horizontalAccuracy else 9_999.0,
        altitudeM = if (verticalAccuracy >= 0) altitude else null,
        verticalAccuracyM = if (verticalAccuracy >= 0) verticalAccuracy else null,
        bearingDeg = if (course >= 0) course else null,
        speedMps = if (speed >= 0) speed else null,
        timestampMillis = (timestamp.timeIntervalSince1970 * 1000).toLong(),
        source = LocationSource.FUSED,
    )
}
