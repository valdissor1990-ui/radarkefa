package ru.kefa.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** Точка водителя без Google Play Services: самый свежий и точный фикс из доступных. */
object Loc {
    /** Свежий фикс отдаём сразу, не дожидаясь GPS. Для едущего водителя старый фикс бесполезен. */
    private const val FRESH_MS = 2 * 60_000L
    private const val LAST_ACCURACY_M = 100f
    /** Точность, ради которой не стоит ждать остаток таймаута. */
    private const val GOOD_ACCURACY_M = 30f
    /** Крайний случай: точка до двух часов, если живого фикса так и не было. */
    private const val STALE_MS = 2 * 60 * 60_000L

    fun hasPermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    suspend fun current(ctx: Context, timeoutMs: Long = 12_000): Pair<Double, Double>? {
        if (!hasPermission(ctx)) return null
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        if (providers.isEmpty()) return null

        fun lastKnown(): List<Location> = providers.mapNotNull {
            runCatching { lm.getLastKnownLocation(it) }.getOrNull()
        }

        // Свежий и точный последний фикс лучше, чем ожидание: обычно это тот же GPS.
        val fresh = lastKnown()
            .filter { System.currentTimeMillis() - it.time <= FRESH_MS && it.accuracy <= LAST_ACCURACY_M }
            .minByOrNull { it.accuracy }
        if (fresh != null) return fresh.latitude to fresh.longitude

        return suspendCancellableCoroutine { cont ->
            val done = AtomicBoolean(false)
            var best: Location? = null
            var listener: LocationListener? = null

            fun finish(l: Location?) {
                if (!done.compareAndSet(false, true)) return
                listener?.let { runCatching { lm.removeUpdates(it) } }
                if (cont.isActive) cont.resume(l?.let { it.latitude to it.longitude })
            }

            listener = object : LocationListener {
                override fun onLocationChanged(l: Location) {
                    if (best == null || l.accuracy < best!!.accuracy) best = l
                    // Ждём лучший фикс, но не тратим таймаут, если он уже достаточно точный.
                    if (l.accuracy <= GOOD_ACCURACY_M) finish(best)
                }
                override fun onProviderEnabled(p: String) {}
                override fun onProviderDisabled(p: String) {}
                @Deprecated("deprecated in API 29")
                override fun onStatusChanged(p: String?, status: Int, extras: Bundle?) {}
            }

            cont.invokeOnCancellation { listener?.let { runCatching { lm.removeUpdates(it) } } }
            for (p in providers) runCatching { lm.requestLocationUpdates(p, 0L, 0f, listener, Looper.getMainLooper()) }
            Handler(Looper.getMainLooper()).postDelayed({
                val stale = lastKnown()
                    .filter { System.currentTimeMillis() - it.time <= STALE_MS }
                    .maxByOrNull { it.time }
                finish(best ?: stale)
            }, timeoutMs)
        }
    }
}
