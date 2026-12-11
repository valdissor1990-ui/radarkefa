package ru.kefa.app

import ru.kefa.core.Config
import ru.kefa.core.merge.MergeStatus
import ru.kefa.core.merge.Merger
import ru.kefa.core.model.Observation
import ru.kefa.core.model.ObservationStatus
import ru.kefa.core.model.Source

/** Итог по сектору и тарифу для карты: одна цифра или диапазон при расхождении. */
data class SectorValue(
    val kef: Double?,
    val rub: Int?,
    val lowRub: Int?,
    val highRub: Int?,
    val note: String,
    val ageSec: Long,
)

/** Сливает dispatch и drivers на клиенте существующим [Merger], без усреднения. */
object SectorMerge {
    fun value(s: SectorCell, now: Long): SectorValue? {
        val local = s.drivers?.toObservation(s, Source.LOCAL)
        val dispatch = s.dispatch?.toObservation(s, Source.DISPATCH)
        val r = Merger.merge(local, dispatch, now, Config.REPORT_TTL_MS, Config.DISPATCH_TTL_MS)
        if (r.status == MergeStatus.NO_DATA) return null
        val shownAt = when (r.status) {
            // Диапазон включает старый источник — возраст честнее считать по нему.
            MergeStatus.DIVERGENT -> listOfNotNull(local?.observedAtMs, dispatch?.observedAtMs).minOrNull() ?: 0L
            else -> if (r.source == Source.LOCAL) local?.observedAtMs ?: 0L else dispatch?.observedAtMs ?: 0L
        }
        return SectorValue(
            kef = r.highK,
            rub = r.highRub,
            lowRub = r.lowRub,
            highRub = r.highRub,
            note = when (r.status) {
                MergeStatus.DIVERGENT -> "расхождение"
                MergeStatus.LOCAL_ONLY -> "водители"
                MergeStatus.DISPATCH_ONLY -> "диспетчер"
                else -> if (r.source == Source.LOCAL) "водители" else "диспетчер"
            },
            ageSec = ((now - shownAt).coerceAtLeast(0L) / 1000L),
        )
    }

    private fun Reading.toObservation(s: SectorCell, source: Source) = Observation(
        cellId = "${s.id}:${s.tariff}",
        source = source,
        perKm = null,
        perMin = null,
        min = null,
        k = kef,
        kMin = null,
        extraRub = extraRub,
        observedAtMs = atMs,
        status = if (baseDrift) ObservationStatus.OUTLIER else ObservationStatus.OK,
    )
}
