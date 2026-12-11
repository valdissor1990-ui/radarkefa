package ru.kefa.core.report

import ru.kefa.core.Config
import ru.kefa.core.RatesMath
import ru.kefa.core.Sectors

/** Одно наблюдение водителя. Точка уже преобразована в сектор на сервере. */
data class DriverReport(
    val sectorId: String,
    val tariff: String,
    val kef: Double,
    val extraRub: Int?,
    val observedAtMs: Long,
    val deviceId: String,
)

/** Агрегат по сектору и тарифу: медиана, а не среднее — выброс не тянет карту. */
data class DriverSummary(
    val kef: Double,
    val extraRub: Int?,
    val observedAtMs: Long,
    val count: Int,
)

/**
 * Хранит последнее наблюдение каждого устройства на пару «сектор + тариф».
 * TTL — 4 минуты; более старые report не влияют на карту, но остаются в памяти
 * до [acceptMs] (10 минут) и вычищаются [prune].
 */
class ReportAggregator(
    private val ttlMs: Long = Config.REPORT_TTL_MS,
    private val acceptMs: Long = Config.REPORT_ACCEPT_MS,
    private val maxPerCell: Int = MAX_PER_CELL,
) {
    private val cells = HashMap<String, LinkedHashMap<String, DriverReport>>()

    @Synchronized
    fun add(report: DriverReport, nowMs: Long): Boolean {
        if (!valid(report, nowMs)) return false
        val key = key(report.sectorId, report.tariff)
        val cell = cells.getOrPut(key) { LinkedHashMap() }
        cell[report.deviceId] = report
        if (cell.size > maxPerCell) {
            val oldest = cell.entries.minByOrNull { it.value.observedAtMs } ?: return true
            cell.remove(oldest.key)
        }
        return true
    }

    @Synchronized
    fun summary(sectorId: String, tariff: String, nowMs: Long): DriverSummary? {
        val cell = cells[key(sectorId, tariff)] ?: return null
        // Допускаем небольшой сдвиг часов устройства вперёд: иначе принятый report
        // не виден до наступления его observedAtMs.
        val fresh = cell.values.filter {
            it.observedAtMs >= nowMs - ttlMs && it.observedAtMs <= nowMs + CLOCK_SKEW_MS
        }
        if (fresh.isEmpty()) return null
        val kef = median(fresh.map { it.kef }) ?: return null
        val rubs = fresh.mapNotNull { it.extraRub }
        return DriverSummary(
            kef = RatesMath.round2(kef),
            extraRub = if (rubs.isEmpty()) null else medianInt(rubs),
            observedAtMs = fresh.maxOf { it.observedAtMs },
            count = fresh.size,
        )
    }

    @Synchronized
    fun prune(nowMs: Long) {
        for (key in cells.keys.toList()) {
            val cell = cells[key] ?: continue
            cell.entries.removeIf { nowMs - it.value.observedAtMs > acceptMs }
            if (cell.isEmpty()) cells.remove(key)
        }
    }

    @Synchronized
    fun cellCount(): Int = cells.size

    private fun valid(r: DriverReport, nowMs: Long): Boolean {
        if (r.deviceId.isBlank() || r.tariff.isBlank() || !Sectors.isValidId(r.sectorId)) return false
        if (!r.kef.isFinite() || r.kef < Config.MIN_KEF || r.kef > Config.MAX_KEF) return false
        if (r.extraRub != null && r.extraRub !in MIN_RUB..MAX_RUB) return false
        if (r.observedAtMs <= 0L) return false
        if (r.observedAtMs > nowMs + CLOCK_SKEW_MS) return false
        if (nowMs - r.observedAtMs > acceptMs) return false
        return true
    }

    private fun key(sectorId: String, tariff: String): String = "$sectorId:$tariff"

    private fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    private fun medianInt(values: List<Int>): Int {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid]
        else ((sorted[mid - 1].toLong() + sorted[mid]) / 2L).toInt()
    }

    companion object {
        const val MAX_PER_CELL = 50
        const val MIN_RUB = -100
        const val MAX_RUB = 2000
        const val CLOCK_SKEW_MS = 60_000L
    }
}
