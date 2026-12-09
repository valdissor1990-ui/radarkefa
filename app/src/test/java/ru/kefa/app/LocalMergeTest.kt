package ru.kefa.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ru.kefa.core.Config
import ru.kefa.core.local.LocalMeasure
import ru.kefa.core.model.Observation
import ru.kefa.core.model.ObservationStatus
import ru.kefa.core.model.Source

class LocalMergeTest {
    private val now = 1_000_000L
    private val cellId = "p56.999_40.974:econom"

    private fun dispatch(k: Double, rub: Int, at: Long) = Cell(
        id = "p56.999_40.974",
        name = "Точка",
        tariff = "econom",
        tariffName = "Эконом",
        cellId = cellId,
        status = "ok",
        kef = k,
        extraRub = rub,
        baseDrift = false,
        perKm = 13.0,
        perMin = 6.0,
        ageSec = 10,
        baseVersion = null,
        lastError = null,
        source = Source.DISPATCH,
        observedAtMs = at,
    )

    private fun local(k: Double, rub: Int, at: Long) = Observation(
        cellId = cellId,
        source = Source.LOCAL,
        perKm = 13.0 * k,
        perMin = 6.0 * k,
        min = 85.0,
        k = k,
        kMin = k,
        extraRub = rub,
        observedAtMs = at,
        status = ObservationStatus.OK,
    )

    private fun nearby(c: Cell) = Nearby(null, 1.0, listOf(c), emptyList(), 0, false)

    @Test
    fun `без диспетчера строится точка и лучи`() {
        val lat = 56.9999
        val lon = 40.9739
        val (dLat, dLon) = Config.destPoint(lat, lon, 0.0, 1.0)
        val north = Config.pointId(dLat, dLon)
        val m = LocalMeasure(
            here = listOf(local(1.0, 0, now)),
            ring = listOf(local(1.0, 0, now).copy(cellId = "$north:econom")),
            cached = false,
        )
        val n = LocalMerge.localNearby(m, lat, lon, 1.0, now)!!
        assertEquals(1, n.here.size)
        assertEquals(1, n.ring.size)
        assertEquals("С", n.ring.single().dir)
        assertEquals(Source.LOCAL, n.ring.single().cells.single().source)
        assertEquals("локально", n.ring.single().cells.single().mergeNote)
    }

    @Test
    fun `пустой локальный замер не строит ответ`() {
        assertNull(LocalMerge.localNearby(LocalMeasure(emptyList(), emptyList(), false), 56.9999, 40.9739, 1.0, now))
    }

    @Test
    fun `без локального замера ответ не меняется`() {
        val n = nearby(dispatch(1.0, 0, now - 10_000))
        val out = LocalMerge.apply(n, LocalMeasure(emptyList(), emptyList(), false), now)
        assertEquals(n, out)
    }

    @Test
    fun `расхождение даёт диапазон рублей`() {
        val out = LocalMerge.apply(
            nearby(dispatch(1.0, 0, now - 10_000)),
            LocalMeasure(listOf(local(1.5, 100, now - 5_000)), emptyList(), false),
            now,
        )
        val c = out.here.single()
        assertEquals(0, c.lowRub)
        assertEquals(100, c.highRub)
        assertEquals("расхождение", c.mergeNote)
        assertEquals("0–100 ₽", rubCell(c))
    }

    @Test
    fun `совпадающий свежий локальный замер выбирается`() {
        val out = LocalMerge.apply(
            nearby(dispatch(1.0, 0, now - 10_000)),
            LocalMeasure(listOf(local(1.02, 10, now - 5_000)), emptyList(), false),
            now,
        )
        val c = out.here.single()
        assertEquals(Source.LOCAL, c.source)
        assertEquals("локально", c.mergeNote)
        assertEquals(10, c.extraRub)
        assertEquals(5L, c.ageSec)
    }

    @Test
    fun `просроченный локальный замер остаётся за диспетчером`() {
        val out = LocalMerge.apply(
            nearby(dispatch(1.0, 0, now - 10_000)),
            LocalMeasure(listOf(local(1.4, 80, now - 200_000)), emptyList(), false),
            now,
        )
        val c = out.here.single()
        assertEquals(Source.DISPATCH, c.source)
        assertEquals("диспетчер", c.mergeNote)
        assertNull(c.lowRub)
        assertEquals(0, c.extraRub)
    }
}
