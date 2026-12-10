package ru.kefa.core

import java.util.Locale

data class Tariff(
    val id: String,
    val name: String,
    val cls: String,
    val basePerKm: Double,
    val basePerMin: Double,
    val minRub: Int,
)

data class Zone(val id: String, val name: String, val lat: Double, val lon: Double)

/** Фиксированные якоря Иваново и база. Меняется здесь, не в UI. */
object Config {
    val tariffs = listOf(
        Tariff("econom", "Эконом", "econom", 13.0, 6.0, 85),
        Tariff("comfort", "Комфорт", "business", 14.95, 6.9, 98),
    )

    val zones = listOf(
        Zone("center", "Центр", 56.9999, 40.9739),
        Zone("station", "Вокзал", 56.9997, 40.9578),
        Zone("south", "Юг", 56.97, 40.97),
        Zone("west", "Запад", 57.0, 40.93),
        Zone("northwest", "Северо-Запад", 57.03, 40.93),
        Zone("east", "Восток", 56.99, 41.02),
    )

    const val API = "https://ya-authproxy.taxi.yandex.ru"
    const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/152.0.7977.167 Safari/537.36"

    const val PROBE_DISTANCE_KM = 2.2
    const val PROBE_BEARING_DEG = 0.0
    const val PROBE_VERSION = "p1"
    const val RADIUS_KM = 1.0

    const val POINT_TTL_MS = 180_000L
    const val POINT_EVICT_MS = 720_000L
    const val POINT_MAX = 200
    const val QUEUE_PER_PASS = 2
    const val POINT_MIN_INTERVAL_MS = 20_000L
    // Точки за пределами района не замеряем: Яндекс отдаёт на них 404 и жжёт бюджет.
    const val POINT_QUEUE_MAX = 16
    const val POINT_MAX_OFFSET_DEG = 0.15

    // Секторная карта и краудсорсинг: единые границы с RatesMath.baseDrift.
    const val MIN_KEF = 0.9
    const val MAX_KEF = 5.0
    const val REPORT_TTL_MS = 4 * 60_000L
    const val REPORT_ACCEPT_MS = 10 * 60_000L
    const val DISPATCH_TTL_MS = 5 * 60_000L
    const val LOCAL_TTL_MS = 60_000L
    const val LOCAL_FALLBACK_MS = 4 * 60_000L
    const val SECTORS_PER_PASS = 5

    private val DIRS = listOf("С" to 0.0, "В" to 90.0, "Ю" to 180.0, "З" to 270.0)

    fun dirs(count: Int): List<Pair<String, Double>> = if (count >= 8) {
        listOf("С" to 0.0, "СВ" to 45.0, "В" to 90.0, "ЮВ" to 135.0, "Ю" to 180.0, "ЮЗ" to 225.0, "З" to 270.0, "СЗ" to 315.0)
    } else {
        DIRS
    }

    fun destPoint(lat: Double, lon: Double, bearingDeg: Double = PROBE_BEARING_DEG, distanceKm: Double = PROBE_DISTANCE_KM): Pair<Double, Double> {
        val r = 6371.0
        val d = distanceKm / r
        val br = Math.toRadians(bearingDeg)
        val lat1 = Math.toRadians(lat)
        val lon1 = Math.toRadians(lon)
        val lat2 = Math.asin(Math.sin(lat1) * Math.cos(d) + Math.cos(lat1) * Math.sin(d) * Math.cos(br))
        val lon2 = lon1 + Math.atan2(
            Math.sin(br) * Math.sin(d) * Math.cos(lat1),
            Math.cos(d) - Math.sin(lat1) * Math.sin(lat2)
        )
        return round5(Math.toDegrees(lat2)) to round5(Math.toDegrees(lon2))
    }

    fun pointId(lat: Double, lon: Double): String =
        String.format(Locale.US, "p%.3f_%.3f", lat, lon)

    /** Район замера: точка дальше от всех якорей не имеет смысла (Яндекс отдаёт 404). */
    fun inArea(lat: Double, lon: Double): Boolean = zones.any {
        Math.abs(lat - it.lat) <= POINT_MAX_OFFSET_DEG && Math.abs(lon - it.lon) <= POINT_MAX_OFFSET_DEG
    }

    private fun round5(v: Double): Double = Math.round(v * 100_000.0) / 100_000.0

    fun round2(v: Double): Double = Math.round(v * 100.0) / 100.0
}
