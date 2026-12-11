package ru.kefa.app

/** Фикс с точностью: Pair её терял, и точка с ошибкой 500 м могла уйти в замер сектора. */
data class LocFix(
    val lat: Double,
    val lon: Double,
    val accuracyM: Float,
    val provider: String,
    val timeMs: Long,
)

/** Выбор фикса без Android-классов, чтобы проверялся обычным JVM-тестом. */
object LocPick {
    /** Самый точный свежий фикс не хуже maxAccuracyM. */
    fun accurate(
        fixes: List<LocFix>,
        nowMs: Long,
        maxAgeMs: Long,
        maxAccuracyM: Float,
    ): LocFix? = fixes
        .asSequence()
        .filter { nowMs - it.timeMs <= maxAgeMs && it.accuracyM <= maxAccuracyM }
        .minWithOrNull(compareBy<LocFix> { it.accuracyM }.thenByDescending { it.timeMs })

    /** Лучший свежий фикс без порога: нужен для карты, когда точного нет. */
    fun bestFresh(fixes: List<LocFix>, nowMs: Long, maxAgeMs: Long): LocFix? = fixes
        .asSequence()
        .filter { nowMs - it.timeMs <= maxAgeMs }
        .minWithOrNull(compareBy<LocFix> { it.accuracyM }.thenByDescending { it.timeMs })
}
