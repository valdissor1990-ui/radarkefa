package ru.kefa.core.local

import org.json.JSONException
import ru.kefa.core.ApiError
import ru.kefa.core.Config
import ru.kefa.core.Rates
import ru.kefa.core.RatesMath
import ru.kefa.core.Yandex
import ru.kefa.core.model.Observation
import ru.kefa.core.model.ObservationStatus
import ru.kefa.core.model.Source
import ru.kefa.core.net.Backoff
import java.io.IOException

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
 * Кэш — по точке (~100 м) и аккаунту, TTL 90 с.
 * Backoff включают только 429, капча и 5xx; 401/403 дают статус «сессия истекла».
 * Неожиданные RuntimeException пробрасываются: вызывающий обязан ловить их сам.
 *
 * shortcut: monitor держится на время сети; вызывать только из IO-потока.
 */
class LocalSource(
    private val provider: RatesProvider = RatesProvider(Yandex::routestats),
    private val now: () -> Long = System::currentTimeMillis,
    private val backoff: Backoff = Backoff(),
    private val ttlMs: Long = 90_000L,
    private val staleMs: Long = 10 * 60_000L,
) {
    private var cached: LocalMeasure? = null
    private var cachedPointId: String? = null
    private var measuredAt = 0L
    private var accountKey: String? = null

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

        // Смена аккаунта: чужой кэш и чужая пауза не должны влиять на новый.
        val account = userId + "\u0000" + cookie
        if (account != accountKey) {
            accountKey = account
            cached = null
            cachedPointId = null
            backoff.reset()
        }

        // Вне района Яндекс отдаёт 404: не жжём бюджет и не врём пустым кэшем.
        if (!Config.inArea(lat, lon)) {
            return LocalMeasure(emptyList(), emptyList(), false, "вне района замера")
        }
        if (!backoff.canRequest(at)) {
            return stale(pointId, at) ?: LocalMeasure(emptyList(), emptyList(), false, "пауза после лимита")
        }
        if (cached != null && cachedPointId == pointId) {
            val age = at - measuredAt
            if (age in 0 until ttlMs) return cached!!.copy(cached = true)
        }

        return try {
            val here = cells(cookie, userId, lat, lon, at)
            val ring = mutableListOf<Observation>()
            var note: String? = null
            var limited = false
            for ((_, bearing) in Config.dirs(4)) {
                val (dLat, dLon) = Config.destPoint(lat, lon, bearing, radiusKm)
                // Луч за границей района Яндекс встретит 404: пропускаем молча.
                if (!Config.inArea(dLat, dLon)) continue
                try {
                    ring += cells(cookie, userId, dLat, dLon, at)
                } catch (e: Exception) {
                    transient(e)
                    // 404 внутри бокса — просто нет данных по лучу; круг продолжаем.
                    if (e is ApiError && e.code == 404) continue
                    note = noteOf(e)
                    if (rateLimited(e)) {
                        limited = true
                        break
                    }
                    // 401/403 и обрыв сети: остальные лучи дадут то же самое.
                    if (!e.isClientMiss()) break
                }
            }
            // Пустой круг без единой ошибки — тоже повод сказать, что лучей нет.
            if (ring.isEmpty()) note = note ?: "нет данных по лучам"
            val result = LocalMeasure(here, ring, cached = false, error = note)
            if (limited) backoff.onFailure(at) else backoff.onSuccess()
            cached = result
            cachedPointId = pointId
            measuredAt = at
            result
        } catch (e: Exception) {
            transient(e)
            if (rateLimited(e)) backoff.onFailure(at)
            val msg = noteOf(e)
            // Старый кэш отдаём с пометкой ошибки: цифры есть, но они не свежие.
            stale(pointId, at)?.copy(error = msg) ?: LocalMeasure(emptyList(), emptyList(), false, msg)
        }
    }

    // Кэш чужой точки или старше 10 минут не отдаём: цифры ввели бы в заблуждение.
    private fun stale(pointId: String, at: Long): LocalMeasure? {
        val m = cached?.takeIf { cachedPointId == pointId } ?: return null
        val age = at - measuredAt
        if (age !in 0..staleMs) return null
        return m.copy(cached = true)
    }

    private fun transient(e: Exception) {
        if (e is ApiError || e is IOException || e is JSONException) return
        throw e
    }

    private fun rateLimited(e: Exception): Boolean =
        e is ApiError && (e.code == 429 || e.code >= 500 || e.message == "captcha")

    private fun Exception.isClientMiss(): Boolean =
        this is ApiError && (code == 401 || code == 403)

    private fun noteOf(e: Exception): String = when {
        e is ApiError && (e.code == 401 || e.code == 403) -> "сессия истекла"
        e is ApiError && e.code == 404 -> "нет данных"
        e is IOException -> "нет связи"
        e is JSONException -> "битый ответ"
        else -> e.message ?: "ошибка"
    }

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
