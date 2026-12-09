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
import kotlin.coroutines.resume

/** Точка водителя без Google Play Services: последняя известная или разовый запрос. */
object Loc {
    fun hasPermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    suspend fun current(ctx: Context, timeoutMs: Long = 8000, fresh: Boolean = false): Pair<Double, Double>? {
        if (!hasPermission(ctx)) return null
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        if (providers.isEmpty()) return null

        val last = providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time <= 10 * 60 * 1000 }
            .maxByOrNull { it.time }
        // фону хватает последней точки; по кнопке ждём свежий фикс, last — только запасной вариант
        if (last != null && !fresh) return last.latitude to last.longitude

        return suspendCancellableCoroutine { cont ->
            val listener = object : LocationListener {
                override fun onLocationChanged(l: Location) {
                    lm.removeUpdates(this)
                    if (cont.isActive) cont.resume(l.latitude to l.longitude)
                }
                override fun onProviderEnabled(p: String) {}
                override fun onProviderDisabled(p: String) {}
                @Deprecated("deprecated in API 29")
                override fun onStatusChanged(p: String?, status: Int, extras: Bundle?) {}
            }
            cont.invokeOnCancellation { lm.removeUpdates(listener) }
            runCatching { lm.requestLocationUpdates(providers.first(), 0L, 0f, listener, Looper.getMainLooper()) }
                .onFailure {
                    if (cont.isActive) cont.resume(last?.let { l -> l.latitude to l.longitude })
                    return@suspendCancellableCoroutine
                }
            Handler(Looper.getMainLooper()).postDelayed({
                lm.removeUpdates(listener)
                if (cont.isActive) cont.resume(last?.let { l -> l.latitude to l.longitude })
            }, timeoutMs)
        }
    }
}
