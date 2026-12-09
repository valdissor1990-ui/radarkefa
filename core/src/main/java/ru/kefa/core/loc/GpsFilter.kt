package ru.kefa.core.loc

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class Fix(
    val lat: Double,
    val lon: Double,
    val accuracyM: Double,
    val atMs: Long,
)

/** Отбраковка GPS-телепортов и грубых замеров. Чистая математика, без Android. */
object GpsFilter {
    const val MAX_SPEED_MPS = 55.6   // 200 км/ч
    const val MAX_ACCURACY_M = 100.0
    const val MAX_GAP_MS = 10 * 60_000L

    fun accept(prev: Fix?, next: Fix): Boolean {
        if (!next.lat.isFinite() || !next.lon.isFinite()) return false
        if (!next.accuracyM.isFinite() || next.accuracyM < 0) return false
        if (next.accuracyM > MAX_ACCURACY_M) return false
        if (prev == null) return true
        val dtMs = next.atMs - prev.atMs
        if (dtMs <= 0L) return false
        if (dtMs > MAX_GAP_MS) return true
        val meters = distanceM(prev.lat, prev.lon, next.lat, next.lon)
        return meters / (dtMs / 1000.0) <= MAX_SPEED_MPS
    }

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }
}

/**
 * Хранит последнюю прошедшую проверку точку. Отвергнутый телепорт её не сдвигает,
 * иначе следующий нормальный замер считался бы телепортом обратно.
 */
class GpsGate {
    private var last: Fix? = null

    fun accept(fix: Fix): Boolean {
        if (!GpsFilter.accept(last, fix)) return false
        last = fix
        return true
    }

    fun reset() {
        last = null
    }
}
