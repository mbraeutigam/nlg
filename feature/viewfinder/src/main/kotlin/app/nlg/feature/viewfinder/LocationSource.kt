package app.nlg.feature.viewfinder

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.nlg.core.media.Exif
import app.nlg.core.settings.AppFeatures
import app.nlg.core.settings.LocationMode
import java.util.concurrent.Executors
import kotlin.math.roundToLong

/**
 * Location for photos (docs/09 §3.5): without Google services via the LocationManager. When opening the viewfinder a
 * low-effort request ([warmUp]); at release the last position, at most 2 minutes old – the shutter
 * never waits for GPS. "Ungefähr" (approximate) rounds to two decimal places (≈ 1 km) and omits the altitude.
 */
class LocationSource(private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)

    fun permitted(): Boolean = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    /** Request of the running [warmUp]; only touched on the main thread. */
    private var warmUpSignal: CancellationSignal? = null

    /**
     * Single low-effort request when the camera starts, on the location thread; skipped if a fix younger than half of
     * [MAX_AGE_MS] exists (it then still serves the photos of the next minute). [cancelWarmUp] (camera stop) ends a request that is still running.
     */
    @SuppressLint("MissingPermission")
    fun warmUp(mode: LocationMode) {
        if (!AppFeatures.LOCATION || mode == LocationMode.OFF || Build.VERSION.SDK_INT < 30) return
        cancelWarmUp()
        val signal = CancellationSignal().also { warmUpSignal = it }
        executor.execute {
            if (signal.isCanceled || !permitted() || lastFix(MAX_AGE_MS / 2) != null || Build.VERSION.SDK_INT < 30) return@execute
            // Exact: GPS once; approximate: network – each a single request, no continuous positioning
            val order = if (mode == LocationMode.FINE) listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            else listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            val provider = order.firstOrNull { runCatching { manager?.isProviderEnabled(it) }.getOrNull() == true } ?: return@execute
            runCatching { manager?.getCurrentLocation(provider, signal, executor) { } }
        }
    }

    /** Ends a running [warmUp] request (camera stopped). */
    fun cancelWarmUp() {
        warmUpSignal?.cancel()
        warmUpSignal = null
    }

    /** Newest last known position of all providers, at most [maxAgeMs] old; null = none. */
    @SuppressLint("MissingPermission")
    private fun lastFix(maxAgeMs: Long = MAX_AGE_MS): Location? {
        val best = manager?.getProviders(true).orEmpty()
            .mapNotNull { runCatching { manager?.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.elapsedRealtimeNanos } ?: return null
        val ageMs = (SystemClock.elapsedRealtimeNanos() - best.elapsedRealtimeNanos) / 1_000_000
        return best.takeIf { ageMs <= maxAgeMs }
    }

    /** Position for a photo or null (off, no permission, too old). */
    @SuppressLint("MissingPermission")
    fun current(mode: LocationMode): Pair<Exif.Location, Location>? {
        if (!AppFeatures.LOCATION || mode == LocationMode.OFF || !permitted()) return null
        val best = lastFix() ?: return null
        return when (mode) {
            LocationMode.COARSE -> {
                val lat = coarse(best.latitude)
                val lon = coarse(best.longitude)
                Exif.Location(lat, lon, null, best.time) to Location(best).apply {
                    latitude = lat
                    longitude = lon
                    removeAltitude()
                }
            }
            else -> Exif.Location(best.latitude, best.longitude, best.altitude.takeIf { best.hasAltitude() }, best.time) to best
        }
    }

    companion object {
        const val MAX_AGE_MS = 2 * 60 * 1000L
        private val executor = Executors.newSingleThreadExecutor()
    }
}

/** "Ungefähr" (approximate): degrees rounded to two decimal places (≈ 1 km). */
internal fun coarse(v: Double): Double = (v * 100).roundToLong() / 100.0
