package ru.kefa.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ConfidenceTest {
    private fun obs(at: Long, status: ObservationStatus = ObservationStatus.OK) = Observation(
        cellId = "center:econom",
        source = Source.LOCAL,
        perKm = 14.0,
        perMin = 6.5,
        min = 100.0,
        k = 1.08,
        kMin = 1.08,
        extraRub = 5,
        observedAtMs = at,
        status = status
    )

    @Test
    fun `свежий замер имеет полную уверенность`() {
        assertEquals(1.0f, obs(1_000).confidence(nowMs = 1_000, ttlMs = 90_000), 0.0001f)
    }

    @Test
    fun `половина TTL даёт половину уверенности`() {
        assertEquals(0.5f, obs(1_000).confidence(nowMs = 46_000, ttlMs = 90_000), 0.0001f)
    }

    @Test
    fun `ровно TTL и просрочка дают ноль`() {
        assertEquals(0.0f, obs(1_000).confidence(nowMs = 91_000, ttlMs = 90_000), 0.0001f)
        assertEquals(0.0f, obs(1_000).confidence(nowMs = 500_000, ttlMs = 90_000), 0.0001f)
    }

    @Test
    fun `будущий замер не превышает единицу`() {
        assertEquals(1.0f, obs(10_000).confidence(nowMs = 1_000, ttlMs = 90_000), 0.0001f)
    }

    @Test
    fun `не-OK статус и нулевой TTL дают ноль`() {
        assertEquals(0.0f, obs(1_000, ObservationStatus.NO_TARIFF).confidence(1_000, 90_000), 0.0001f)
        assertEquals(0.0f, obs(1_000).confidence(1_000, 0), 0.0001f)
    }
}
