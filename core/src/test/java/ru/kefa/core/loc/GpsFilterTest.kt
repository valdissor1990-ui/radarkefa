package ru.kefa.core.loc

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpsFilterTest {
    private val base = Fix(56.9999, 40.9739, 10.0, 0L)

    @Test
    fun `первый замер принимается`() {
        assertTrue(GpsFilter.accept(null, base))
    }

    @Test
    fun `грубая точность отбрасывается`() {
        assertFalse(GpsFilter.accept(null, base.copy(accuracyM = 800.0)))
        assertTrue(GpsFilter.accept(null, base.copy(accuracyM = 100.0)))
        assertFalse(GpsFilter.accept(null, base.copy(accuracyM = 101.0)))
    }

    @Test
    fun `телепорт на градус за 10 секунд отбрасывается`() {
        val jump = Fix(57.9999, 40.9739, 10.0, 10_000L)
        assertFalse(GpsFilter.accept(base, jump))
    }

    @Test
    fun `нормальная скорость принимается`() {
        val next = Fix(57.0008, 40.9739, 10.0, 10_000L) // ~100 м за 10 с
        assertTrue(GpsFilter.accept(base, next))
    }

    @Test
    fun `пауза дольше 10 минут не проверяется на скорость`() {
        val jump = Fix(57.9999, 40.9739, 10.0, GpsFilter.MAX_GAP_MS + 1_000L)
        assertTrue(GpsFilter.accept(base, jump))
    }

    @Test
    fun `обратное время отбрасывается`() {
        assertFalse(GpsFilter.accept(base.copy(atMs = 10_000L), base.copy(atMs = 5_000L)))
    }

    @Test
    fun `NaN и отрицательная точность отбрасываются`() {
        assertFalse(GpsFilter.accept(null, base.copy(accuracyM = Double.NaN)))
        assertFalse(GpsFilter.accept(null, base.copy(accuracyM = -1.0)))
        assertFalse(GpsFilter.accept(null, base.copy(lat = Double.NaN)))
        assertFalse(GpsFilter.accept(null, base.copy(lon = Double.POSITIVE_INFINITY)))
    }

    @Test
    fun `шлюз не сдвигает опору после телепорта`() {
        val gate = GpsGate()
        assertTrue(gate.accept(base))
        assertFalse(gate.accept(Fix(57.9999, 40.9739, 10.0, 10_000L)))
        assertTrue(gate.accept(Fix(57.0008, 40.9739, 10.0, 20_000L)))
    }
}
