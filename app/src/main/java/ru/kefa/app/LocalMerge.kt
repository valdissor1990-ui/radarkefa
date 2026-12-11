package ru.kefa.app

import ru.kefa.core.Config
import ru.kefa.core.Sectors
import ru.kefa.core.local.LocalMeasure
import ru.kefa.core.local.LocalSource
import ru.kefa.core.merge.MergeStatus
import ru.kefa.core.merge.Merger
import ru.kefa.core.model.Observation
import ru.kefa.core.model.ObservationStatus
import ru.kefa.core.model.Source
import java.util.Locale
import kotlinx.coroutines.CancellationException

/** Подмешивает личный замер водителя к ответу диспетчера. */
object LocalHub {
    private val source = LocalSource()

    /** Сеть идёт здесь: вызывать только из Dispatchers.IO. */
    private fun measure(lat: Double, lon: Double): LocalMeasure? {
        if (!Store.localReady) return null
        return try {
            var m = source.measure(Store.cookie, Store.userId, lat, lon)
            // Мёртвая сессия или лимит: пробуем следующий аккаунт, если он есть.
            if (m.error == "сессия истекла" || m.error == "пауза после лимита" || m.error == "429") {
                if (Store.nextAccount()) m = source.measure(Store.cookie, Store.userId, lat, lon)
            }
            Store.sessionAt = System.currentTimeMillis()
            Store.sessionState = when {
                m.error == null -> "ok"
                m.error == "сессия истекла" -> "auth"
                m.error == "пауза после лимита" || m.error == "429" -> "limit"
                else -> "error"
            }
            if (!m.cached) report(m, lat, lon)
            m
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** Свежий замер уходит на сервер: только успешные тарифы, координаты — 3 знака. */
    private fun report(m: LocalMeasure, lat: Double, lon: Double) {
        // Вне сетки сервер всё равно ответит 400 — не тратим запросы.
        if (!Sectors.contains(lat, lon)) return
        for (o in m.here) {
            val k = o.k ?: continue
            if (o.status != ObservationStatus.OK) continue
            runCatching {
                Api.report(lat, lon, o.cellId.substringAfterLast(':'), k, o.extraRub, o.observedAtMs)
            }.onFailure { Log.warn("report", "не принят: ${it.message}") }
        }
    }

    /**
     * Любой сбой локального источника оставляет данные диспетчера как есть.
     * Сеть идёт здесь: вызывать только из Dispatchers.IO.
     */
    fun augment(n: Nearby, lat: Double, lon: Double): Nearby {
        val m = measure(lat, lon) ?: return n
        return LocalMerge.apply(n, m, lat, lon, Config.RADIUS_KM, System.currentTimeMillis())
    }

    /** Единственный замер точки для карты: свежий, с отправкой report. */
    fun measureHere(lat: Double, lon: Double): LocalMeasure? = measure(lat, lon)

    /** Диспетчер недоступен: показываем хотя бы личный замер. */
    fun localOnly(lat: Double, lon: Double, radiusKm: Double): Nearby? {
        val m = measure(lat, lon) ?: return null
        return LocalMerge.localNearby(m, lat, lon, radiusKm, System.currentTimeMillis())
    }
}

object LocalMerge {
    fun apply(n: Nearby, m: LocalMeasure, lat: Double, lon: Double, radiusKm: Double, now: Long): Nearby {
        if (m.here.isEmpty() && m.ring.isEmpty()) return n
        val local = (m.here + m.ring).associateBy { it.cellId }
        val here = n.here.map { mergeCell(it, local[it.cellId], now) }.toMutableList()
        // Пустая точка диспетчера не должна скрывать уже полученный личный замер.
        for (l in m.here) {
            if (l.status != ObservationStatus.OK && l.status != ObservationStatus.OUTLIER) continue
            if (here.none { it.cellId == l.cellId }) here += l.toLocalCell(now)
        }
        val ring = if (n.ring.isEmpty()) {
            localRing(m, lat, lon, radiusKm, now)
        } else n.ring.map { s ->
            val (dLat, dLon) = Config.destPoint(lat, lon, s.bearing.toDouble(), s.distanceKm)
            val pointId = Config.pointId(dLat, dLon)
            val mine = m.ring.filter { it.cellId.substringBeforeLast(':') == pointId }
            val merged = s.cells.map { mergeCell(it, local[it.cellId], now) }.toMutableList()
            // Луч, поставленный диспетчером в очередь, дополняем личными цифрами (все тарифы).
            for (l in mine) if (merged.none { it.cellId == l.cellId }) merged += l.toLocalCell(now)
            s.copy(cells = merged)
        }
        return n.copy(here = here, ring = ring)
    }

    /** Ответ без диспетчера: только точка и лучи личного замера. */
    fun localNearby(m: LocalMeasure, lat: Double, lon: Double, radiusKm: Double, now: Long): Nearby? {
        if (m.here.isEmpty() && m.ring.isEmpty()) return null
        return Nearby(
            probe = null,
            radiusKm = radiusKm,
            here = m.here.map { it.toLocalCell(now) },
            ring = localRing(m, lat, lon, radiusKm, now),
            pending = 0,
            degraded = true,
        )
    }

    private fun localRing(m: LocalMeasure, lat: Double, lon: Double, radiusKm: Double, now: Long): List<Sector> {
        val byPoint = m.ring.groupBy { it.cellId.substringBeforeLast(':') }
        return Config.dirs(4).mapNotNull { (dir, bearing) ->
            val (dLat, dLon) = Config.destPoint(lat, lon, bearing, radiusKm)
            val cells = byPoint[Config.pointId(dLat, dLon)].orEmpty().map { it.toLocalCell(now) }
            if (cells.isEmpty()) null else Sector(dir, bearing.toInt(), radiusKm, cells)
        }
    }

    private fun Observation.toLocalCell(now: Long): Cell = Cell(
        id = cellId.substringBeforeLast(':'),
        name = "Точка",
        tariff = cellId.substringAfterLast(':'),
        tariffName = Config.tariffs.firstOrNull { it.id == cellId.substringAfterLast(':') }?.name
            ?: cellId.substringAfterLast(':'),
        cellId = cellId,
        status = when (status) {
            ObservationStatus.OK -> "ok"
            ObservationStatus.NO_TARIFF -> "not_offered"
            else -> "bad_data"
        },
        kef = k,
        extraRub = extraRub,
        baseDrift = status == ObservationStatus.OUTLIER,
        perKm = perKm,
        perMin = perMin,
        ageSec = ((now - observedAtMs).coerceAtLeast(0L) / 1000).toLong(),
        baseVersion = null,
        lastError = null,
        source = Source.LOCAL,
        observedAtMs = observedAtMs,
        mergeNote = "локально",
    )

    private fun mergeCell(c: Cell, l: Observation?, now: Long): Cell {
        if (l == null) return c
        val d = c.toObservation()
        val r = Merger.merge(l, d, now)
        if (r.status == MergeStatus.NO_DATA) return c.copy(mergeNote = "локально устарело")
        // Возраст — по тому источнику, чьи цифры показаны; при расхождении консервативно старейший.
        val shownAt = when (r.source) {
            Source.LOCAL -> l.observedAtMs
            Source.DISPATCH -> d.observedAtMs
            null -> minOf(l.observedAtMs, d.observedAtMs)
        }
        val age = ((now - shownAt).coerceAtLeast(0L) / 1000).toInt()
        val note = when (r.status) {
            MergeStatus.DIVERGENT -> "расхождение"
            MergeStatus.LOCAL_ONLY -> "локально"
            MergeStatus.DISPATCH_ONLY -> "диспетчер"
            else -> if (r.source == Source.LOCAL) "локально" else "диспетчер"
        }
        // Диапазон только когда рубли есть у обоих; иначе показываем известную цифру.
        val rub = if (r.status == MergeStatus.DIVERGENT) r.highRub ?: l.extraRub ?: c.extraRub
        else r.highRub ?: c.extraRub
        // При расхождении ставки берём у источника с показанным (большим) кэфом.
        val pickLocal = when {
            r.status == MergeStatus.DIVERGENT -> (l.k ?: 0.0) >= (d.k ?: 0.0)
            else -> r.source == Source.LOCAL
        }
        return c.copy(
            status = if (rub == null) c.status else "ok",
            kef = r.highK ?: c.kef,
            extraRub = rub,
            lowRub = if (r.status == MergeStatus.DIVERGENT) r.lowRub else null,
            highRub = if (r.status == MergeStatus.DIVERGENT) r.highRub else null,
            perKm = if (pickLocal) l.perKm ?: d.perKm else d.perKm ?: l.perKm,
            perMin = if (pickLocal) l.perMin ?: d.perMin else d.perMin ?: l.perMin,
            source = r.source ?: c.source,
            observedAtMs = shownAt.takeIf { it > 0 },
            ageSec = if (shownAt > 0) age.toLong() else c.ageSec,
            mergeNote = note,
        )
    }

    private fun Cell.toObservation(): Observation = Observation(
        cellId = cellId,
        source = Source.DISPATCH,
        perKm = perKm,
        perMin = perMin,
        min = null,
        k = kef,
        kMin = null,
        extraRub = extraRub,
        observedAtMs = observedAtMs ?: 0L,
        status = when {
            status == "ok" && !baseDrift -> ObservationStatus.OK
            status == "ok" -> ObservationStatus.OUTLIER
            status == "not_offered" -> ObservationStatus.NO_TARIFF
            else -> ObservationStatus.ERROR
        },
    )
}

/** Диапазон рублей крупно: одна цифра или «13–15 ₽». */
fun rubCell(c: Cell): String {
    val lo = c.lowRub
    val hi = c.highRub
    if (lo != null && hi != null && lo != hi) return String.format(Locale.US, "%d–%d ₽", lo, hi)
    return rubText(c.extraRub)
}

fun srcNote(c: Cell): String = c.mergeNote?.let { " · $it" } ?: ""
