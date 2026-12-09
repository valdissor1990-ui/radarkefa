package ru.kefa.core.local

import ru.kefa.core.ApiError
import ru.kefa.core.Config
import ru.kefa.core.Rates
import ru.kefa.core.RatesMath
import ru.kefa.core.Yandex
import ru.kefa.core.model.Observation
import ru.kefa.core.model.ObservationStatus
import ru.kefa.core.model.Source
import ru.kefa.core.net.Backoff

fun interface RatesProvider {
    fun rates(cookie: String, userId: String, lat: Double, lon: Double): Map<String, Rates>
}

data class LocalMeasure(
    val here: List<Observation>,
    val ring: List<Observation>,
    val cached: Boolean,
    val error: String? = null,
)

/**
 * Локальный источник кэфа: точка водителя и 4 луча за один круг.
 * Кэш — по округлённой точке (~100 м), TTL 90 с; 429/капча включают backoff.
 */
class LocalSource(
    private val provider: RatesProvider = RatesProvider(Yandex::routestats),
    private val now: () -> Long = System::currentTimeMillis,
    private val backoff: Backoff = Backoff(),
    private val ttlMs: Long = 90_000L,
) {
    private var cached: LocalMeasure? = null
    private var cachedPointId: String? = null
    private var measuredAt = 0L

    @Synchronized
    fun measure(
        cookie: String,
        userId: String,
        lat: Double,
        lon: Double,
        radiusKm: Double = Config.RADIUS_KM,
    ): LocalMeasure {
        val at = now()
        val pointId = Config.pointId(lat, lon)

        // Вне района Яндекс отдаёт 404: не жжём бюджет и не врём пустым кэшем.
        if (!Config.inArea(lat, lon)) {
            return LocalMeasure(emptyList(), emptyList(), false, "вне района замера")
        }
        if (!backoff.canRequest(at)) return cached(pointId)?.copy(cached = true) ?: LocalMeasure(emptyList(), emptyList(), true, "backoff")
        if (cached != null && cachedPointId == pointId && at - measuredAt < ttlMs) {
            return cached!!.copy(cached = true)
        }

        return try {
            val here = cells(cookie, userId, lat, lon, at)
            val ring = mutableListOf<Observation>()
            var rayError: String? = null
            for ((_, bearing) in Config.dirs(4)) {
                val (dLat, dLon) = Config.destPoint(lat, lon, bearing, radiusKm)
                // Сбой одного луча не должен обнулять уже полученную точку.
                try {
                    ring += cells(cookie, userId, dLat, dLon, at)
                } catch (e: ApiError) {
                    rayError = e.message
                    break
                }
            }
            val result = LocalMeasure(here, ring, cached = false, error = rayError)
            if (rayError == null) backoff.onSuccess() else backoff.onFailure(at)
            cached = result
            cachedPointId = pointId
            measuredAt = at
            result
        } catch (e: ApiError) {
            backoff.onFailure(at)
            cached(pointId) ?: LocalMeasure(emptyList(), emptyList(), true, e.message)
        }
    }

    // Кэш чужой точки не отдаём: водитель уже уехал, цифры ввели бы в заблуждение.
    private fun cached(pointId: String): LocalMeasure? =
        cached?.takeIf { cachedPointId == pointId }

    private fun cells(cookie: String, userId: String, lat: Double, lon: Double, at: Long): List<Observation> {
        val id = Config.pointId(lat, lon)
        val rates = provider.rates(cookie, userId, lat, lon)
        return Config.tariffs.map { tariff ->
            val r = rates[tariff.id]
            val cellId = "$id:${tariff.id}"
            if (r == null || r.perKm == null || r.perMin == null) {
                return@map Observation(
                    cellId = cellId,
                    source = Source.LOCAL,
                    perKm = null,
                    perMin = null,
                    min = r?.min,
                    k = null,
                    kMin = null,
                    extraRub = null,
                    observedAtMs = at,
                    status = ObservationStatus.NO_TARIFF,
                )
            }
            val k = RatesMath.kef(r.perKm, tariff.basePerKm)
            val kMin = RatesMath.kef(r.perMin, tariff.basePerMin)
            val drift = RatesMath.baseDrift(k, kMin)
            Observation(
                cellId = cellId,
                source = Source.LOCAL,
                perKm = r.perKm,
                perMin = r.perMin,
                min = r.min,
                k = if (drift) null else k,
                kMin = if (drift) null else kMin,
                extraRub = if (drift) null else RatesMath.extraRub(
                    r.perKm, r.perMin, tariff.basePerKm, tariff.basePerMin,
                    r.min, k, r.distanceKm, r.timeMin,
                ),
                observedAtMs = at,
                status = if (drift) ObservationStatus.OUTLIER else ObservationStatus.OK,
            )
        }
    }
}
