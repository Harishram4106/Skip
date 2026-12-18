package com.example.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.math.round
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

data class Coordinates(val latitude: Double, val longitude: Double) {
    /** Rounded to about 100 metres: all the server needs to know, as the privacy policy says. */
    fun approximate() = Coordinates(round(latitude * 1000) / 1000, round(longitude * 1000) / 1000)

    fun distanceKmTo(latitude: Double, longitude: Double): Double {
        val meters = FloatArray(1)
        Location.distanceBetween(this.latitude, this.longitude, latitude, longitude, meters)
        return meters[0] / 1000.0
    }
}

/**
 * Device location for distance ranking.
 *
 * Every call returns null rather than throwing when permission is missing or
 * location is unavailable, because the app is fully usable without it - places
 * simply show no distance.
 */
object LocationProvider {

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Best available position: a cached fix if there is one, otherwise a fresh
     * request.
     *
     * Tries lastLocation first because it's instant and usually good enough for
     * ranking places by distance; falls back to an active request when there's
     * no cache (cold start, or a device that hasn't located itself recently).
     */
    @SuppressLint("MissingPermission") // guarded by hasPermission above
    suspend fun current(context: Context): Coordinates? {
        if (!hasPermission(context)) return null
        val client = LocationServices.getFusedLocationProviderClient(context)
        return lastKnown(client)
            ?: freshFix(client, Priority.PRIORITY_BALANCED_POWER_ACCURACY)
            // Balanced relies on nearby Wi-Fi and cell towers. Where there are none, try GPS.
            ?: freshFix(client, Priority.PRIORITY_HIGH_ACCURACY)
    }

    /** Looks up a city, neighbourhood or address. Null if nothing matches or the lookup fails. */
    suspend fun find(context: Context, query: String): Coordinates? = withContext(Dispatchers.IO) {
        try {
            @Suppress("DEPRECATION") // the replacement needs Android 13
            Geocoder(context).getFromLocationName(query, 1)?.firstOrNull()
                ?.let { Coordinates(it.latitude, it.longitude) }
        } catch (e: IOException) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun lastKnown(client: FusedLocationProviderClient): Coordinates? =
        suspendCancellableCoroutine { continuation ->
            try {
                client.lastLocation
                    .addOnSuccessListener { location ->
                        continuation.resume(location?.let { Coordinates(it.latitude, it.longitude) })
                    }
                    .addOnFailureListener { continuation.resume(null) }
            } catch (e: SecurityException) {
                continuation.resume(null)
            }
        }

    @SuppressLint("MissingPermission")
    private suspend fun freshFix(client: FusedLocationProviderClient, priority: Int): Coordinates? {
        val cancellation = CancellationTokenSource()
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancellation.cancel() }
            try {
                client.getCurrentLocation(priority, cancellation.token)
                    .addOnSuccessListener { location ->
                        continuation.resume(location?.let { Coordinates(it.latitude, it.longitude) })
                    }
                    .addOnFailureListener { continuation.resume(null) }
            } catch (e: SecurityException) {
                continuation.resume(null)
            }
        }
    }
}
