package ru.kefa.core.merge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.kefa.core.model.Observation
import ru.kefa.core.model.ObservationStatus
import ru.kefa.core.model.Source

class MergerTest {
    private val now = 1_000_000L

    private fun obs(
        source: Source,
        k: Double?,
        rub: Int?,
        at: Long = now,
        status: ObservationStatus = ObservationStatus.OK,
    ) = Observation(
        cellId = "center:econom",
        source = source,
        perKm = null,
        perMin = null,
        min = null,
        k = k,
        kMin = k,
        extraRub = rub,
        observedAtMs = at,
        status = status,
    )

    @Test
    fun `слепое пятно — остаётся диспетчер`() {
        val r = Merger.merge(
            local = obs(Source.LOCAL, 1.2, 10, status = ObservationStatus.ERROR),
            dispatch = obs(Source.DISPATCH, 1.3, 15),
            nowMs = now,
        )
        assertEquals(MergeStatus.DISPATCH_ONLY, r.status)
        assertEquals(Source.DISPATCH, r.source)
        assertEquals(15, r.lowRub)
        assertEquals(15, r.highRub)
    }

    @Test
    fun `пассажирская скидка не занижает — диапазон без усреднения`() {
        val r = Merger.merge(
            local = obs(Source.LOCAL, 1.6, 40),
            dispatch = obs(Source.DISPATCH, 1.1, 10),
            nowMs = now,
        )
        assertEquals(MergeStatus.DIVERGENT, r.status)
        assertNull(r.source)
        assertEquals(1.1, r.lowK!!, 0.0001)
        assertEquals(1.6, r.highK!!, 0.0001)
        assertEquals(10, r.lowRub)
        assertEquals(40, r.highRub)
        assertTrue(r.confidence > 0f)
    }

    @Test
    fun `гонка свежести — 46 секунд решают в пользу диспетчера`() {
        val fresh = Merger.merge(
            local = obs(Source.LOCAL, 1.2, 10, at = now),
            dispatch = obs(Source.DISPATCH, 1.25, 12, at = now - 46_000),
            nowMs = now,
        )
        assertEquals(MergeStatus.OK, fresh.status)
        assertEquals(Source.LOCAL, fresh.source)

        val stale = Merger.merge(
            local = obs(Source.LOCAL, 1.2, 10, at = now - 46_000),
            dispatch = obs(Source.DISPATCH, 1.25, 12, at = now),
            nowMs = now,
        )
        assertEquals(MergeStatus.OK, stale.status)
        assertEquals(Source.DISPATCH, stale.source)
    }

    @Test
    fun `выброс OUTLIER отбрасывается`() {
        val r = Merger.merge(
            local = obs(Source.LOCAL, 3.9, 90, status = ObservationStatus.OUTLIER),
            dispatch = obs(Source.DISPATCH, 1.2, 12),
            nowMs = now,
        )
        assertEquals(MergeStatus.DISPATCH_ONLY, r.status)
        assertEquals(Source.DISPATCH, r.source)
    }

    @Test
    fun `протухание — оба источника истекли, данных нет`() {
        val r = Merger.merge(
            local = obs(Source.LOCAL, 1.2, 10, at = now - 91_000),
            dispatch = obs(Source.DISPATCH, 1.3, 15, at = now - 181_000),
            nowMs = now,
        )
        assertEquals(MergeStatus.NO_DATA, r.status)
        assertNull(r.source)
        assertEquals(0f, r.confidence, 0.0001f)
        assertNull(r.lowRub)
    }

    @Test
    fun `разные TTL — локальный истёк, диспетчер ещё жив`() {
        val r = Merger.merge(
            local = obs(Source.LOCAL, 1.2, 10, at = now - 91_000),
            dispatch = obs(Source.DISPATCH, 1.3, 15, at = now - 100_000),
            nowMs = now,
        )
        assertEquals(MergeStatus.DISPATCH_ONLY, r.status)
        assertEquals(Source.DISPATCH, r.source)
    }

    @Test
    fun `граница расхождения 14,9 и 15,1 процента`() {
        val ok = Merger.merge(
            local = obs(Source.LOCAL, 1.149, 10),
            dispatch = obs(Source.DISPATCH, 1.0, 8),
            nowMs = now,
        )
        assertEquals(MergeStatus.OK, ok.status)

        val divergent = Merger.merge(
            local = obs(Source.LOCAL, 1.151, 10),
            dispatch = obs(Source.DISPATCH, 1.0, 8),
            nowMs = now,
        )
        assertEquals(MergeStatus.DIVERGENT, divergent.status)
    }

    @Test
    fun `нет рубля у одного — диапазон кэфов остаётся, рублей нет`() {
        val r = Merger.merge(
            local = obs(Source.LOCAL, 1.6, null),
            dispatch = obs(Source.DISPATCH, 1.1, 10),
            nowMs = now,
        )
        assertEquals(MergeStatus.DIVERGENT, r.status)
        assertEquals(1.1, r.lowK!!, 0.0001)
        assertEquals(1.6, r.highK!!, 0.0001)
        assertNull(r.lowRub)
        assertNull(r.highRub)
    }

    @Test
    fun `нулевая метка времени считается протухшей`() {
        val r = Merger.merge(
            local = obs(Source.LOCAL, 1.2, 10, at = 0),
            dispatch = obs(Source.DISPATCH, 1.3, 15),
            nowMs = now,
        )
        assertEquals(MergeStatus.DISPATCH_ONLY, r.status)
    }

    @Test
    fun `оба отсутствуют — нет данных`() {
        val r = Merger.merge(local = null, dispatch = null, nowMs = now)
        assertEquals(MergeStatus.NO_DATA, r.status)
        assertNull(r.lowK)
        assertNull(r.highK)
    }

    @Test
    fun `невалидный k не попадает в результат`() {
        for (bad in listOf(null, 0.0, -1.0, Double.POSITIVE_INFINITY, Double.NaN)) {
            val r = Merger.merge(local = obs(Source.LOCAL, bad, 10), dispatch = null, nowMs = now)
            assertEquals("k=$bad", MergeStatus.NO_DATA, r.status)
        }
    }

    @Test
    fun `жив только локальный — LOCAL_ONLY`() {
        val r = Merger.merge(local = obs(Source.LOCAL, 1.2, 10), dispatch = null, nowMs = now)
        assertEquals(MergeStatus.LOCAL_ONLY, r.status)
        assertEquals(Source.LOCAL, r.source)
        assertEquals(1.2, r.lowK!!, 0.0001)
        assertEquals(10, r.lowRub)
    }

    @Test
    fun `ровно 45 секунд — приоритет локального`() {
        val r = Merger.merge(
            local = obs(Source.LOCAL, 1.2, 10, at = now - Merger.FRESHNESS_GAP_MS),
            dispatch = obs(Source.DISPATCH, 1.2, 10),
            nowMs = now,
        )
        assertEquals(Source.LOCAL, r.source)
    }

    @Test
    fun `будущая метка в пределах минуты принимается, больше — нет`() {
        val ok = Merger.merge(
            local = null,
            dispatch = obs(Source.DISPATCH, 1.2, 10, at = now + 30_000),
            nowMs = now,
        )
        assertEquals(MergeStatus.DISPATCH_ONLY, ok.status)

        val bad = Merger.merge(
            local = null,
            dispatch = obs(Source.DISPATCH, 1.2, 10, at = now + Merger.CLOCK_SKEW_MS + 1_000),
            nowMs = now,
        )
        assertEquals(MergeStatus.NO_DATA, bad.status)
    }

    @Test
    fun `уверенность диапазона равна минимуму источников`() {
        val r = Merger.merge(
            local = obs(Source.LOCAL, 1.6, 40, at = now - 40_000),
            dispatch = obs(Source.DISPATCH, 1.1, 10),
            nowMs = now,
        )
        assertEquals(MergeStatus.DIVERGENT, r.status)
        assertEquals(50f / 90f, r.confidence, 0.0001f)
    }

    @Test
    fun `диапазон не зависит от порядка источников`() {
        val a = Merger.merge(obs(Source.LOCAL, 1.6, 40), obs(Source.DISPATCH, 1.1, 10), now)
        val b = Merger.merge(obs(Source.LOCAL, 1.1, 10), obs(Source.DISPATCH, 1.6, 40), now)
        assertEquals(a.lowK, b.lowK)
        assertEquals(a.highK, b.highK)
        assertEquals(a.lowRub, b.lowRub)
        assertEquals(a.highRub, b.highRub)
        assertEquals(a.confidence, b.confidence)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `разные ячейки не сливаются`() {
        Merger.merge(
            local = obs(Source.LOCAL, 1.2, 10).copy(cellId = "a:econom"),
            dispatch = obs(Source.DISPATCH, 1.2, 10).copy(cellId = "b:econom"),
            nowMs = now,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `перепутанный источник отвергается`() {
        Merger.merge(local = obs(Source.DISPATCH, 1.2, 10), dispatch = null, nowMs = now)
    }
}
