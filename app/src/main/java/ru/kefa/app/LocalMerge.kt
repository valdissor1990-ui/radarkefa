package ru.kefa.app

import ru.kefa.core.Config
import ru.kefa.core.local.LocalMeasure
import ru.kefa.core.local.LocalSource
import ru.kefa.core.merge.MergeStatus
import ru.kefa.core.merge.Merger
import ru.kefa.core.model.Observation
import ru.kefa.core.model.ObservationStatus
import ru.kefa.core.model.Source
import java.util.Locale

/** Подмешивает личный замер водителя к ответу диспетчера. */
object LocalHub {
    private val source = LocalSource()

    /** Сеть идёт здесь: вызывать только из Dispatchers.IO. */
    private fun measure(lat: Double, lon: Double): LocalMeasure? {
        if (!Store.localReady) return null
        return runCatching { source.measure(Store.cookie, Store.userId, lat, lon) }.getOrNull()
    }

    /**
     * Любой сбой локального источника оставляет данные диспетчера как есть.
     * Сеть идёт здесь: вызывать только из Dispatchers.IO.
     */
    fun augment(n: Nearby, lat: Double, lon: Double): Nearby {
        val m = measure(lat, lon) ?: return n
        return LocalMerge.apply(n, m, System.currentTimeMillis())
    }

    /** Диспетчер недоступен: показываем хотя бы личный замер. */
    fun localOnly(lat: Double, lon: Double, radiusKm: Double): Nearby? {
        val m = measure(lat, lon) ?: return null
        return LocalMerge.localNearby(m, lat, lon, radiusKm, System.currentTimeMillis())
    }
}

object LocalMerge {
    fun apply(n: Nearby, m: LocalMeasure, now: Long): Nearby {
        if (m.here.isEmpty() && m.ring.isEmpty()) return n
        val local = (m.here + m.ring).associateBy { it.cellId }
        return n.copy(
            here = n.here.map { mergeCell(it, local[it.cellId], now) },
            ring = n.ring.map { s -> s.copy(cells = s.cells.map { mergeCell(it, local[it.cellId], now) }) },
        )
    }

    /** Ответ без диспетчера: только точка и лучи личного замера. */
    fun localNearby(m: LocalMeasure, lat: Double, lon: Double, radiusKm: Double, now: Long): Nearby? {
        if (m.here.isEmpty() && m.ring.isEmpty()) return null
        val byPoint = m.ring.groupBy { it.cellId.substringBeforeLast(':') }
        val ring = Config.dirs(4).mapNotNull { (dir, bearing) ->
            val (dLat, dLon) = Config.destPoint(lat, lon, bearing, radiusKm)
            val cells = byPoint[Config.pointId(dLat, dLon)].orEmpty().map { it.toLocalCell(now) }
            if (cells.isEmpty()) null else Sector(dir, bearing.toInt(), radiusKm, cells)
        }
        return Nearby(
            probe = null,
            radiusKm = radiusKm,
            here = m.here.map { it.toLocalCell(now) },
            ring = ring,
            pending = 0,
            degraded = true,
        )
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
        if (r.status == MergeStatus.NO_DATA) return c.copy(mergeNote = "локально без данных")
        val fresh = maxOf(l.observedAtMs, d.observedAtMs.takeIf { it > 0 } ?: 0L)
        val age = ((now - fresh).coerceAtLeast(0L) / 1000).toInt()
        val note = when (r.status) {
            MergeStatus.DIVERGENT -> "расхождение"
            MergeStatus.LOCAL_ONLY -> "локально"
            MergeStatus.DISPATCH_ONLY -> "диспетчер"
            else -> if (r.source == Source.LOCAL) "локально" else "диспетчер"
        }
        // При расхождении без рублей крупную цифру не выдумываем: остаётся база диспетчера.
        val rub = r.highRub ?: c.extraRub
        return c.copy(
            status = if (rub == null) c.status else "ok",
            kef = r.highK ?: c.kef,
            extraRub = rub,
            lowRub = if (r.status == MergeStatus.DIVERGENT) r.lowRub else null,
            highRub = if (r.status == MergeStatus.DIVERGENT) r.highRub else null,
            source = r.source ?: c.source,
            observedAtMs = fresh.takeIf { it > 0 },
            ageSec = if (fresh > 0) age.toLong() else c.ageSec,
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
