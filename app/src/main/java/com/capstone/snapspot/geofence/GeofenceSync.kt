package com.capstone.snapspot.geofence

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.capstone.snapspot.core.BranchCache
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.KakaoApi
import com.capstone.snapspot.core.Plan
import com.capstone.snapspot.core.brandKey
import com.capstone.snapspot.core.withoutMuted
import com.capstone.snapspot.data.Repository
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofenceStatusCodes
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.Trace
import com.google.android.gms.common.api.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

fun hasFineLocation(ctx: Context) =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

fun hasBackgroundLocation(ctx: Context) = Build.VERSION.SDK_INT < 29 ||
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

/** Re-plans the window around `here` and registers it with the OS (replacing the previous one). */
class GeofenceSync(
    private val ctx: Context,
    private val repo: Repository,
    private val api: KakaoApi,
    private val cache: BranchCache,
    val registration: RegistrationStore,
    private val history: EventHistory = EventHistory(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** Muted places and brands take no region: they would only fill slots and the 알림 N곳 count. */
    private val mutedPlaceIds: () -> Set<String> = { emptySet() },
    private val mutedBrandKeys: () -> Set<String> = { emptySet() },
) {
    private val client by lazy { LocationServices.getGeofencingClient(ctx) }

    private val pendingIntent: PendingIntent by lazy {
        val intent = Intent(ctx, GeofenceReceiver::class.java).setAction(GeofenceReceiver.ACTION)
        // Geofencing fills in the event extras, so the intent must be mutable.
        PendingIntent.getBroadcast(ctx, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
    }

    private suspend fun platformCall(block: suspend () -> Unit) {
        try { block() }
        catch (e: CancellationException) { throw e }
        catch (_: SecurityException) { throw RegistrationFailure("location_permission", false) }
        catch (e: ApiException) {
            throw when (e.statusCode) {
                GeofenceStatusCodes.GEOFENCE_NOT_AVAILABLE -> RegistrationFailure("location_unavailable", true, e.statusCode)
                GeofenceStatusCodes.GEOFENCE_TOO_MANY_GEOFENCES -> RegistrationFailure("too_many_geofences", false, e.statusCode)
                GeofenceStatusCodes.GEOFENCE_TOO_MANY_PENDING_INTENTS -> RegistrationFailure("too_many_pending_intents", false, e.statusCode)
                GeofenceStatusCodes.GEOFENCE_INSUFFICIENT_LOCATION_PERMISSION -> RegistrationFailure("location_permission", false, e.statusCode)
                else -> RegistrationFailure("platform_temporary", true, e.statusCode)
            }
        }
    }

    private val coordinator = RegistrationCoordinator(registration, object : GeofenceGateway {
        override fun permissionFailure() = if (!hasFineLocation(ctx) || !hasBackgroundLocation(ctx))
            RegistrationFailure("location_permission", false) else null

        override suspend fun remove() = platformCall { client.removeGeofences(pendingIntent).await(); Unit }

        @SuppressLint("MissingPermission")
        override suspend fun add(plan: Plan, attemptId: String) = platformCall {
            val fences = plan.regions.map {
                Geofence.Builder()
                    .setRequestId(osRequestId(attemptId, it.identifier))
                    .setCircularRegion(it.latitude, it.longitude, it.radius.toFloat())
                    .setExpirationDuration(Geofence.NEVER_EXPIRE)
                    .setTransitionTypes(
                        (if (it.notifyOnEnter) Geofence.GEOFENCE_TRANSITION_ENTER else 0) or
                            (if (it.notifyOnExit) Geofence.GEOFENCE_TRANSITION_EXIT else 0),
                    ).build()
            }
            val request = GeofencingRequest.Builder()
                .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER)
                .addGeofences(fences).build()
            client.addGeofences(request, pendingIntent).await()
            Unit
        }
    }, repo::saveWindow, history, clock)

    /** No fix: plan at the previous center. Each retry is a fresh, explicitly recorded replacement. */
    suspend fun sync(here: Coords?, trace: Trace = Trace(reason = "ui_change")): SyncResult =
        coordinator.sync(trace) { attemptTrace ->
            val at = here ?: repo.window.value?.here
            val brands = mutedBrandKeys()
            buildWindow(at, withoutMuted(repo.places.value, mutedPlaceIds()), repo.coupons.value.filterNot { brandKey(it.brand) in brands },
                api, cache, clock(), history, attemptTrace)
        }
}
