package ru.kefa.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Точка водителя: Fused (GPS + Wi-Fi + соты по базе Google) с откатом на LocationManager
 * на устройствах без Google Play Services.
 */
object Loc {
    /** Цель по точности для замера сектора. */
    const val TARGET_M = 50f
    /** Жёсткий предел: хуже 150 м точка уже может попасть в чужой район. */
    const val MAX_M = 150f
    /** Кэш отдаём сразу только на ходу: 60 с при 60 км/ч — это километр ошибки. */
    private const val CACHE_FRESH_MS = 5_000L
    /** Годный кэш не ждём все 20 с: 4 с на попытку GPS, иначе отдаём его. */
    private const val QUICK_AGE_MS = 20_000L
    private const val QUICK_WAIT_MS = 4_000L
    private const val STALE_MS = 2 * 60 * 60_000L
    private const val TIMEOUT_MS = 20_000L

    fun hasPermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Без FINE система отдаёт только приблизительную точку — 50 м недостижимы. */
    fun hasFinePermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /**
     * Лучший фикс за отведённое время. Свежий кэш до 50 м отдаём сразу, иначе ждём GPS:
     * Fused и старый LocationManager работают параллельно, берём точнее.
     */
    @SuppressLint("MissingPermission")
    suspend fun best(ctx: Context, timeoutMs: Long = TIMEOUT_MS, allowUpdates: Boolean = true): LocFix? {
        if (!hasPermission(ctx)) return null
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        if (providers.isEmpty()) return null

        val client = runCatching { LocationServices.getFusedLocationProviderClient(ctx) }.getOrNull()
        val cached = runCatching {
            buildList {
                client?.lastLocation?.awaitOrNull()?.toFix()?.let(::add)
                addAll(lastKnown(lm, providers))
            }
        }.getOrDefault(emptyList())
        val now = System.currentTimeMillis()
        LocPick.accurate(cached, now, CACHE_FRESH_MS, TARGET_M)?.let { return it }
        val quick = LocPick.accurate(cached, now, QUICK_AGE_MS, MAX_M)
        // Без foreground-сервиса Android не даёт свежий GPS: отдаём, что есть, и не жжём батарею.
        if (!allowUpdates) return quick ?: LocPick.bestFresh(cached, now, STALE_MS)

        val waitMs = if (quick != null) minOf(timeoutMs, QUICK_WAIT_MS) else timeoutMs
        return coroutineScope {
            val legacy = async(Dispatchers.IO) { fromManager(lm, providers, waitMs) }
            val fused = withContext(Dispatchers.IO) { fromFused(client, waitMs) }
            if (fused != null && fused.accuracyM <= TARGET_M) {
                legacy.cancel()
                return@coroutineScope fused
            }
            val fallback = runCatching { legacy.await() }.getOrNull()
            LocPick.bestFresh(listOfNotNull(fused, fallback, quick), System.currentTimeMillis(), STALE_MS)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun fromFused(client: FusedLocationProviderClient?, timeoutMs: Long): LocFix? {
        client ?: return null
        return suspendCancellableCoroutine { cont ->
            val done = AtomicBoolean(false)
            var callback: LocationCallback? = null
            var best: LocFix? = null

            fun finish(fix: LocFix?) {
                if (!done.compareAndSet(false, true)) return
                callback?.let { runCatching { client.removeLocationUpdates(it) } }
                if (cont.isActive) cont.resume(fix)
            }

            // Ждём именно точный фикс: без этого Fused отдаёт первый попавшийся network-фикс.
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000L)
                .setMinUpdateIntervalMillis(0L)
                .setMaxUpdateAgeMillis(0L)
                .setWaitForAccurateLocation(true)
                .build()
            callback = object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    val fix = result.lastLocation?.toFix() ?: return
                    if (best == null || fix.accuracyM < best!!.accuracyM) best = fix
                    if (fix.accuracyM <= TARGET_M) finish(fix)
                }
            }
            val cb = callback
            cont.invokeOnCancellation { runCatching { client.removeLocationUpdates(cb) } }
            runCatching {
                client.requestLocationUpdates(request, cb, Looper.getMainLooper())
                    .addOnFailureListener { finish(best) }
            }.onFailure { finish(best) }
            Handler(Looper.getMainLooper()).postDelayed({ finish(best) }, timeoutMs)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun fromManager(
        lm: LocationManager,
        providers: List<String>,
        timeoutMs: Long,
    ): LocFix? = suspendCancellableCoroutine { cont ->
        val done = AtomicBoolean(false)
        var best: LocFix? = null
        var listener: LocationListener? = null

        fun finish(fix: LocFix?) {
            if (!done.compareAndSet(false, true)) return
            listener?.let { runCatching { lm.removeUpdates(it) } }
            if (cont.isActive) cont.resume(fix)
        }

        listener = object : LocationListener {
            override fun onLocationChanged(l: Location) {
                val fix = l.toFix() ?: return
                if (best == null || fix.accuracyM < best!!.accuracyM) best = fix
                if (fix.accuracyM <= TARGET_M) finish(best)
            }

            override fun onProviderEnabled(p: String) {}
            override fun onProviderDisabled(p: String) {}

            @Deprecated("deprecated in API 29")
            override fun onStatusChanged(p: String?, status: Int, extras: Bundle?) {}
        }

        cont.invokeOnCancellation { listener?.let { runCatching { lm.removeUpdates(it) } } }
        for (p in providers) {
            runCatching { lm.requestLocationUpdates(p, 1_000L, 0f, listener, Looper.getMainLooper()) }
        }
        Handler(Looper.getMainLooper()).postDelayed({
            finish(best ?: LocPick.bestFresh(lastKnown(lm, providers), System.currentTimeMillis(), STALE_MS))
        }, timeoutMs)
    }

    private fun lastKnown(lm: LocationManager, providers: List<String>): List<LocFix> = providers
        .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull()?.toFix() }

    private fun Location.toFix(): LocFix? {
        if (!latitude.isFinite() || !longitude.isFinite()) return null
        val mock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) isMock
        else @Suppress("DEPRECATION") isFromMockProvider
        // Фейковый GPS даёт «идеальные» 0–1 м и сбивает замеры.
        if (mock) return null
        // Без accuracy фикс нельзя считать точным: некоторые провайдеры отдают 0.
        val acc = if (hasAccuracy() && accuracy > 0f) accuracy else 999f
        return LocFix(latitude, longitude, acc, provider ?: "unknown", time)
    }

    private suspend fun <T> Task<T>.awaitOrNull(): T? = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { if (cont.isActive) cont.resume(it) }
        addOnFailureListener { if (cont.isActive) cont.resume(null) }
        addOnCanceledListener { if (cont.isActive) cont.resume(null) }
    }
}
