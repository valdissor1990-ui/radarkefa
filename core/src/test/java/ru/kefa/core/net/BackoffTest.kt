package ru.kefa.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackoffTest {
    private val now = 1_000_000L
    private fun plain() = Backoff(jitterMs = { it })

    @Test
    fun `в начале запросы разрешены`() {
        assertTrue(plain().canRequest(now))
    }

    @Test
    fun `ступени растут 5-15-60 и упираются в час`() {
        val b = plain()
        assertEquals(now + 5 * 60_000, b.onFailure(now))
        assertEquals(1, b.level)
        assertFalse(b.canRequest(now + 5 * 60_000 - 1))
        assertEquals(now + 15 * 60_000, b.onFailure(now))
        assertEquals(2, b.level)
        assertEquals(now + 60 * 60_000, b.onFailure(now))
        assertEquals(3, b.level)
        assertEquals(now + 60 * 60_000, b.onFailure(now))
        assertEquals(3, b.level)
    }

    @Test
    fun `успех понижает ровно на одну ступень`() {
        val b = plain()
        repeat(3) { b.onFailure(now) }
        assertEquals(3, b.level)
        b.onSuccess()
        assertEquals(2, b.level)
        b.onSuccess()
        assertEquals(1, b.level)
        b.onSuccess()
        assertEquals(0, b.level)
        b.onSuccess()
        assertEquals(0, b.level)
    }

    @Test
    fun `успех-ошибка-успех не сбрасывает в ноль и не поднимает выше первой`() {
        val b = plain()
        b.onFailure(now)
        b.onSuccess()
        assertEquals(0, b.level)
        b.onFailure(now)
        assertEquals(1, b.level)
        assertEquals(now + 5 * 60_000, b.untilMs)
    }

    @Test
    fun `jitter применяется к паузе`() {
        val b = Backoff(jitterMs = { it / 2 }, stepsMs = longArrayOf(10 * 60_000L))
        assertEquals(now + 5 * 60_000, b.onFailure(now))
    }

    @Test
    fun `восстановление состояния переживает перезапуск`() {
        val b = plain()
        b.restore(2, now + 1_000)
        assertFalse(b.canRequest(now))
        assertTrue(b.canRequest(now + 1_000))
        assertEquals(2, b.level)
    }

    @Test
    fun `reset обнуляет паузу`() {
        val b = plain()
        b.onFailure(now)
        b.reset()
        assertEquals(0, b.level)
        assertTrue(b.canRequest(now))
    }
}
