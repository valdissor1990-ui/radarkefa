package ru.kefa.app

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

    /**
     * Сеть идёт здесь: вызывать только из Dispatchers.IO.
     * Любой сбой локального источника оставляет данные диспетчера как есть.
     */
    fun augment(n: Nearby, lat: Double, lon: Double): Nearby {
        if (!Store.localReady) return n
        val m = runCatching { source.measure(Store.cookie, Store.userId, lat, lon) }.getOrNull() ?: return n
        return LocalMerge.apply(n, m, System.currentTimeMillis())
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
