package ru.kefa.core.net

import kotlin.random.Random

/**
 * Ступенчатая пауза после 429/капчи: 5 → 15 → 60 минут.
 * Успех понижает уровень на одну ступень; состояние сериализует вызывающий.
 */
class Backoff(
    private val stepsMs: LongArray = longArrayOf(5 * 60_000L, 15 * 60_000L, 60 * 60_000L),
    private val jitterMs: (Long) -> Long = { base ->
        val delta = base / 5
        base + if (delta > 0) Random.nextLong(-delta, delta + 1) else 0L
    },
) {
    var level: Int = 0
        private set

    var untilMs: Long = 0L
        private set

    fun canRequest(nowMs: Long): Boolean = nowMs >= untilMs

    fun onFailure(nowMs: Long): Long {
        if (level < stepsMs.size) level++
        val base = stepsMs[level - 1]
        untilMs = nowMs + jitterMs(base).coerceAtLeast(0L)
        return untilMs
    }

    fun onSuccess() {
        if (level > 0) level--
    }

    fun restore(level: Int, untilMs: Long) {
        this.level = level.coerceIn(0, stepsMs.size)
        this.untilMs = untilMs
    }

    fun reset() {
        level = 0
        untilMs = 0L
    }
}
