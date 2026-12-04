package com.ghostnotes.shared.platform

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.LocationSource
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

/**
 * Android location. Uses the Fused Location Provider when Google Play services is present, and
 * falls back to the framework LocationManager on devices without it.
 */
class AndroidLocationProvider(
    private val context: Context,
    /** Phase 10: battery saver makes slow updates use balanced accuracy. */
    private val power: com.ghostnotes.shared.core.PowerMonitor? = null,
) : LocationProvider {
    private val log = Logger.withTag("Location")
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager?
    private val hasPlayServices: Boolean by lazy {
        runCatching {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
        }.getOrDefault(false)
    }
    private val fused by lazy { LocationServices.getFusedLocationProviderClient(context) }

    private fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun availability(): LocationAvailability {
        val lm = locationManager ?: return LocationAvailability.UNSUPPORTED
        if (!hasPermission()) return LocationAvailability.PERMISSION_MISSING
        if (!LocationManagerCompat.isLocationEnabled(lm)) return LocationAvailability.SERVICES_DISABLED
        return LocationAvailability.AVAILABLE
    }

    @SuppressLint("MissingPermission")
    override suspend fun lastKnown(): GeoFix? {
        if (!hasPermission()) return null
        return runCatching {
            if (hasPlayServices) fused.lastLocation.await()?.toGeoFix(LocationSource.FUSED)
            else bestFrameworkLastKnown()
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    override suspend fun currentFix(timeout: Duration): AppResult<GeoFix> {
        when (availability()) {
            LocationAvailability.PERMISSION_MISSING -> return AppResult.Err(AppError.Permission("LOCATION", "Location permission not granted"))
            LocationAvailability.SERVICES_DISABLED -> return AppResult.Err(AppError.Location("Location services are turned off"))
            LocationAvailability.UNSUPPORTED -> return AppResult.Err(AppError.Unsupported("This device has no location hardware"))
            LocationAvailability.AVAILABLE -> Unit
        }
        return try {
            val fix = if (hasPlayServices) {
                val cts = CancellationTokenSource()
                val request = CurrentLocationRequest.Builder()
                    .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                    .setMaxUpdateAgeMillis(15_000)
                    .setDurationMillis(timeout.inWholeMilliseconds)
                    .build()
                try {
                    fused.getCurrentLocation(request, cts.token).await(cts)?.toGeoFix(LocationSource.FUSED)
                } finally {
                    cts.cancel()
                }
            } else {
                withTimeoutOrNull(timeout) { updates(1_000).first() }
            }
            if (fix != null) AppResult.Ok(fix) else AppResult.Err(AppError.Location("No location fix within ${timeout.inWholeSeconds} s"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.w(e) { "currentFix failed" }
            AppResult.Err(AppError.Location("Could not get a location fix", e))
        }
    }

    @SuppressLint("MissingPermission")
    override fun updates(intervalMillis: Long): Flow<GeoFix> = callbackFlow {
        if (!hasPermission()) {
            close(SecurityException("Location permission not granted"))
            return@callbackFlow
        }
        if (hasPlayServices) {
            val callback = object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    result.lastLocation?.let { trySend(it.toGeoFix(LocationSource.FUSED)) }
                }
            }
            // Phase 10: in battery saver, slow updates (Map, Explore) use Wi-Fi/cell-assisted balanced accuracy; AR and
            // trails (faster updates) stay precise.
            val balanced = com.ghostnotes.shared.core.MotionPolicy.balancedLocation(intervalMillis, power?.powerSaving?.value == true)
            val priority = if (balanced) Priority.PRIORITY_BALANCED_POWER_ACCURACY else Priority.PRIORITY_HIGH_ACCURACY
            val request = LocationRequest.Builder(priority, intervalMillis)
                .setMinUpdateIntervalMillis(intervalMillis / 2)
                .build()
            fused.requestLocationUpdates(request, callback, Looper.getMainLooper())
            log.d { "Fused location updates started (${intervalMillis} ms${if (balanced) ", balanced for battery saver" else ""})" }
            awaitClose {
                fused.removeLocationUpdates(callback)
                log.d { "Fused location updates stopped" }
            }
        } else {
            val lm = locationManager ?: run { close(); return@callbackFlow }
            val listener = LocationListener { loc -> trySend(loc.toGeoFix(loc.sourceGuess())) }
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter {
                runCatching { lm.isProviderEnabled(it) }.getOrDefault(false)
            }
            providers.forEach { lm.requestLocationUpdates(it, intervalMillis, 0f, listener, Looper.getMainLooper()) }
            log.d { "Framework location updates started on $providers" }
            awaitClose { lm.removeUpdates(listener) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun bestFrameworkLastKnown(): GeoFix? {
        val lm = locationManager ?: return null
        return lm.getProviders(true)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
            ?.let { it.toGeoFix(it.sourceGuess()) }
    }

    private fun Location.sourceGuess(): LocationSource = when (provider) {
        LocationManager.GPS_PROVIDER -> LocationSource.GNSS
        LocationManager.NETWORK_PROVIDER -> LocationSource.NETWORK
        "fused" -> LocationSource.FUSED
        else -> LocationSource.UNKNOWN
    }

    private fun Location.toGeoFix(source: LocationSource) = GeoFix(
        coordinate = GeoCoordinate(latitude, longitude),
        horizontalAccuracyM = if (hasAccuracy()) accuracy.toDouble() else 9_999.0,
        altitudeM = if (hasAltitude()) altitude else null,
        verticalAccuracyM = if (Build.VERSION.SDK_INT >= 26 && hasVerticalAccuracy()) verticalAccuracyMeters.toDouble() else null,
        bearingDeg = if (hasBearing()) bearing.toDouble() else null,
        speedMps = if (hasSpeed()) speed.toDouble() else null,
        timestampMillis = time,
        source = source,
    )
}
