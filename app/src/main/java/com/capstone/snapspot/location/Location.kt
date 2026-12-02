package com.capstone.snapspot.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Geocoder
import android.location.Location
import android.os.Looper
import android.os.SystemClock
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.LiveFix
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.diagnostics.LocationEvidence
import kotlinx.coroutines.CancellationException
import com.capstone.snapspot.geofence.hasFineLocation
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * The user's position while the app is open. GPS about every second feeds [dot] (the map's blue dot and its
 * follow camera, which glide between fixes); [here] (distances, routes, the in-app watcher) moves in 25m steps
 * as before, so the heavier work does not re-run every second.
 */
class LocationTracker(private val ctx: Context) {
    private val fused = LocationServices.getFusedLocationProviderClient(ctx)
    private val _here = MutableStateFlow<Coords?>(null)
    val here: StateFlow<Coords?> = _here.asStateFlow()
    private val _dot = MutableStateFlow<Coords?>(null)
    /** Every usable fix while the app tracks: on a bus it moves every second or so instead of jumping 80m every 10s. */
    val dot: StateFlow<Coords?> = _dot.asStateFlow()
    /** The tracked fix while the app tracks one, with when it was taken; null once tracking stops (the widgets). */
    private val _live = MutableStateFlow<LiveFix?>(null)
    val live: StateFlow<LiveFix?> = _live.asStateFlow()
    @Volatile private var running = false

    private fun take(loc: Location) {
        val at = Coords(loc.latitude, loc.longitude)
        // A rough network fix between GPS ones would make the dot hop back and forth.
        if (_dot.value != null && loc.hasAccuracy() && loc.accuracy > ROUGH_FIX_M) return
        _dot.value = at
        val last = _here.value
        if (last != null && distanceMeters(last, at) < HERE_STEP_M) return
        _here.value = at
        if (running) _live.value = LiveFix(at, loc.time)
    }

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let(::take)
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (running || !hasFineLocation(ctx)) return
        running = true
        fused.lastLocation.addOnSuccessListener { loc -> if (loc != null && _live.value == null) take(loc) }
        // GPS only while the app is on screen (stopped in onStop): Wi-Fi/cell every 10s lagged and jumped on a bus.
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2_000)
            .setMinUpdateIntervalMillis(1_000).setMinUpdateDistanceMeters(2f).build()
        fused.requestLocationUpdates(req, callback, Looper.getMainLooper())
    }

    fun stop() {
        if (!running) return
        running = false
        _live.value = null
        fused.removeLocationUpdates(callback)
    }

    private companion object {
        /** [here] moves in steps this long, like the old 25m update distance. */
        const val HERE_STEP_M = 25.0
        /** A fix less sure than this is skipped once the dot has a position. */
        const val ROUGH_FIX_M = 60f
    }

    @SuppressLint("MissingPermission")
    suspend fun current(): Coords? {
        _here.value?.let { return it }
        if (!hasFineLocation(ctx)) return null
        // Balanced uses Wi-Fi/cell only; with neither (no Wi-Fi, emulator) fall back to GPS once.
        val loc = currentAt(Priority.PRIORITY_BALANCED_POWER_ACCURACY) ?: currentAt(Priority.PRIORITY_HIGH_ACCURACY)
        return loc?.let { Coords(it.latitude, it.longitude) }?.also { _here.value = it }
    }

    @SuppressLint("MissingPermission")
    private suspend fun currentAt(priority: Int) =
        locationOrNull { fused.getCurrentLocation(priority, null).await() }
}

/**
 * One position with its speed, for background work. A fix from the last minute is reused;
 * otherwise Wi-Fi/cell first, then GPS once (emulators and places without Wi-Fi have no network fix).
 * `needSpeed`: GPS first, since Wi-Fi/cell fixes carry no speed and "still on the bus" would read as walking.
 */
@SuppressLint("MissingPermission")
suspend fun currentFix(ctx: Context, needSpeed: Boolean = false): Fix? {
    if (!hasFineLocation(ctx)) return null
    val fused = LocationServices.getFusedLocationProviderClient(ctx)
    suspend fun at(priority: Int) = locationOrNull { fused.getCurrentLocation(priority, null).await() }
    val last = locationOrNull { fused.lastLocation.await() }
        ?.takeIf { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < 60_000_000_000L }
    val loc = (if (needSpeed) at(Priority.PRIORITY_HIGH_ACCURACY) ?: last ?: at(Priority.PRIORITY_BALANCED_POWER_ACCURACY)
    else last ?: at(Priority.PRIORITY_BALANCED_POWER_ACCURACY) ?: at(Priority.PRIORITY_HIGH_ACCURACY))
        ?: return null
    return Fix(Coords(loc.latitude, loc.longitude), loc.takeIf { it.hasSpeed() }?.speed,
        loc.time, loc.elapsedRealtimeNanos / 1_000_000, loc.takeIf { it.hasAccuracy() }?.accuracy)
}

/**
 * Extracted name/address → coordinates with the device geocoder, most specific query first.
 */
suspend fun geocodePlace(ctx: Context, name: String, address: String): Coords? = withContext(Dispatchers.IO) {
    if (!Geocoder.isPresent()) return@withContext null
    val geocoder = Geocoder(ctx, Locale.KOREA)
    val queries = listOf(listOf(address, name).filter { it.isNotBlank() }.joinToString(" "), address, name)
        .filter { it.isNotBlank() }.distinct()
    for (q in queries) {
        @Suppress("DEPRECATION")
        val hit = runCatching { geocoder.getFromLocationName(q, 1)?.firstOrNull() }.getOrNull()
        if (hit != null) return@withContext Coords(hit.latitude, hit.longitude)
    }
    null
}

/** Location failure is optional; cancellation still belongs to the caller/WorkManager. */
private suspend fun <T> locationOrNull(block: suspend () -> T): T? = try { block() }
catch (e: CancellationException) { throw e }
catch (_: Exception) { null }

fun Location.evidence() = LocationEvidence(latitude, longitude, time, elapsedRealtimeNanos / 1_000_000,
    takeIf { hasAccuracy() }?.accuracy, takeIf { hasSpeed() }?.speed)
fun Fix.evidence() = LocationEvidence(at.latitude, at.longitude, timeMs, elapsedMs, accuracyM, speed)
