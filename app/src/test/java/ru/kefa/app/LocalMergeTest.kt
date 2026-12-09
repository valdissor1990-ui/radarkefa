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
    private val lat = 56.9999
    private val lon = 40.9739
    private val point = Config.pointId(lat, lon)
    private val cellId = "$point:econom"

    private fun dispatch(k: Double, rub: Int, at: Long) = Cell(
        id = point,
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

    private fun apply(n: Nearby, m: LocalMeasure) = LocalMerge.apply(n, m, lat, lon, 1.0, now)

    @Test
    fun `без диспетчера строится точка и лучи`() {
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
        assertNull(LocalMerge.localNearby(LocalMeasure(emptyList(), emptyList(), false), lat, lon, 1.0, now))
    }

    @Test
    fun `без локального замера ответ не меняется`() {
        val n = nearby(dispatch(1.0, 0, now - 10_000))
        assertEquals(n, apply(n, LocalMeasure(emptyList(), emptyList(), false)))
    }

    @Test
    fun `расхождение даёт диапазон рублей`() {
        val out = apply(
            nearby(dispatch(1.0, 0, now - 10_000)),
            LocalMeasure(listOf(local(1.5, 100, now - 5_000)), emptyList(), false),
        )
        val c = out.here.single()
        assertEquals(0, c.lowRub)
        assertEquals(100, c.highRub)
        assertEquals("расхождение", c.mergeNote)
        assertEquals("0–100 ₽", rubCell(c))
        // Ставки — у источника с большим кэфом (локальный 1.5), а не у диспетчера.
        assertEquals(19.5, c.perKm!!, 0.001)
    }

    @Test
    fun `совпадающий свежий локальный замер выбирается`() {
        val out = apply(
            nearby(dispatch(1.0, 0, now - 10_000)),
            LocalMeasure(listOf(local(1.02, 10, now - 5_000)), emptyList(), false),
        )
        val c = out.here.single()
        assertEquals(Source.LOCAL, c.source)
        assertEquals("локально", c.mergeNote)
        assertEquals(10, c.extraRub)
        assertEquals(5L, c.ageSec)
    }

    @Test
    fun `просроченный локальный замер остаётся за диспетчером`() {
        val out = apply(
            nearby(dispatch(1.0, 0, now - 10_000)),
            LocalMeasure(listOf(local(1.4, 80, now - 200_000)), emptyList(), false),
        )
        val c = out.here.single()
        assertEquals(Source.DISPATCH, c.source)
        assertEquals("диспетчер", c.mergeNote)
        assertNull(c.lowRub)
        assertEquals(0, c.extraRub)
    }

    @Test
    fun `возраст считается по выбранному источнику`() {
        val invalidLocal = local(1.0, 0, now - 1_000).copy(k = null, status = ObservationStatus.OUTLIER)
        val out = apply(
            nearby(dispatch(1.0, 0, now - 170_000)),
            LocalMeasure(listOf(invalidLocal), emptyList(), false),
        )
        val c = out.here.single()
        assertEquals(Source.DISPATCH, c.source)
        assertEquals(170L, c.ageSec)
    }

    @Test
    fun `локальные лучи заполняют пустые сектора диспетчера`() {
        val (dLat, dLon) = Config.destPoint(lat, lon, 0.0, 1.0)
        val north = Config.pointId(dLat, dLon)
        val n = Nearby(null, 1.0, emptyList(), listOf(Sector("С", 0, 1.0, emptyList())), 4, false)
        val ringObs = local(1.0, 0, now).copy(cellId = "$north:econom")
        val out = apply(n, LocalMeasure(emptyList(), listOf(ringObs), false))
        assertEquals(1, out.ring.single().cells.size)
        assertEquals(Source.LOCAL, out.ring.single().cells.single().source)
        assertEquals("локально", out.ring.single().cells.single().mergeNote)
    }

    @Test
    fun `пустая точка диспетчера дополняется локальной`() {
        val n = Nearby(null, 1.0, emptyList(), emptyList(), 0, false)
        val out = apply(n, LocalMeasure(listOf(local(1.0, 0, now)), emptyList(), false))
        assertEquals(1, out.here.size)
        assertEquals("локально", out.here.single().mergeNote)
    }

    @Test
    fun `непустой сектор дополняется вторым тарифом`() {
        val (dLat, dLon) = Config.destPoint(lat, lon, 0.0, 1.0)
        val north = Config.pointId(dLat, dLon)
        val base = dispatch(1.0, 0, now - 10_000).copy(id = north, cellId = "$north:econom")
        val n = Nearby(null, 1.0, emptyList(), listOf(Sector("С", 0, 1.0, listOf(base))), 0, false)
        val comfort = local(1.0, 0, now).copy(cellId = "$north:comfort")
        val out = apply(n, LocalMeasure(emptyList(), listOf(comfort), false))
        val cells = out.ring.single().cells
        assertEquals(2, cells.size)
        assertEquals(Source.DISPATCH, cells.first { it.tariff == "econom" }.source)
        assertEquals(Source.LOCAL, cells.first { it.tariff == "comfort" }.source)
    }

    @Test
    fun `точка без тарифа не подменяет диспетчера`() {
        val n = Nearby(null, 1.0, emptyList(), emptyList(), 0, false)
        val noTariff = local(1.0, 0, now).copy(status = ObservationStatus.NO_TARIFF)
        val out = apply(n, LocalMeasure(listOf(noTariff), emptyList(), false))
        assertEquals(0, out.here.size)
    }
}
