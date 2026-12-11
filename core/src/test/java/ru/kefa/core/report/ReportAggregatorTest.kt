package ru.kefa.core.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportAggregatorTest {
    private val now = 1_800_000_000_000L

    private fun report(
        device: String,
        kef: Double,
        rub: Int? = null,
        at: Long = now,
        sector: String = "s11",
        tariff: String = "econom",
    ) = DriverReport(sector, tariff, kef, rub, at, device)

    @Test
    fun rejectsOutOfRange() {
        val a = ReportAggregator()
        assertFalse(a.add(report("d1", 0.8), now))
        assertFalse(a.add(report("d1", 5.1), now))
        assertFalse(a.add(report("d1", 1.2, 3000), now))
        assertFalse(a.add(report("d1", 1.2, at = now - 11 * 60_000), now))
        assertFalse(a.add(report("d1", 1.2, at = now + 2 * 60_000), now))
        assertFalse(a.add(report("d1", 1.2, sector = "s99"), now))
    }

    @Test
    fun mediansThreeReports() {
        val a = ReportAggregator()
        assertTrue(a.add(report("d1", 1.2, 20), now))
        assertTrue(a.add(report("d2", 1.4, 40), now))
        assertTrue(a.add(report("d3", 1.6, 60), now))
        val s = a.summary("s11", "econom", now)!!
        assertEquals(1.4, s.kef, 0.001)
        assertEquals(40, s.extraRub)
        assertEquals(3, s.count)
        assertEquals(now, s.observedAtMs)
    }

    @Test
    fun medianEvenCount() {
        val a = ReportAggregator()
        a.add(report("d1", 1.0, 10), now)
        a.add(report("d2", 1.2, 20), now)
        a.add(report("d3", 1.4, 30), now)
        a.add(report("d4", 1.6, 40), now)
        assertEquals(1.3, a.summary("s11", "econom", now)!!.kef, 0.001)
    }

    @Test
    fun dedupByDevice() {
        val a = ReportAggregator()
        a.add(report("d1", 1.2, 20), now)
        a.add(report("d1", 1.6, 60), now + 1_000)
        val s = a.summary("s11", "econom", now + 1_000)!!
        assertEquals(1.6, s.kef, 0.001)
        assertEquals(60, s.extraRub)
        assertEquals(1, s.count)
    }

    @Test
    fun expiresAfterTtl() {
        val a = ReportAggregator()
        a.add(report("d1", 1.4, 40), now)
        assertNull(a.summary("s11", "econom", now + 4 * 60_000 + 1))
    }

    @Test
    fun `отчёт с часами впереди в пределах допуска виден`() {
        val a = ReportAggregator()
        assertTrue(a.add(report("d1", 1.4, 40, at = now + 30_000), now))
        val s = a.summary("s11", "econom", now)!!
        assertEquals(1.4, s.kef, 0.001)
        assertEquals(1, s.count)
    }

    @Test
    fun separatesTariffsAndSectors() {
        val a = ReportAggregator()
        a.add(report("d1", 1.2, 20, tariff = "econom"), now)
        a.add(report("d1", 1.8, 80, tariff = "comfort"), now)
        assertEquals(1.2, a.summary("s11", "econom", now)!!.kef, 0.001)
        assertEquals(1.8, a.summary("s11", "comfort", now)!!.kef, 0.001)
        assertNull(a.summary("s12", "econom", now))
    }

    @Test
    fun capsCellSize() {
        val a = ReportAggregator()
        repeat(60) { i ->
            a.add(report("d$i", 1.0 + i * 0.01, 10, at = now - i * 1_000), now)
        }
        assertTrue(a.summary("s11", "econom", now)!!.count <= 50)
    }

    @Test
    fun pruneRemovesExpired() {
        val a = ReportAggregator()
        a.add(report("d1", 1.2, 20), now)
        assertEquals(1, a.cellCount())
        a.prune(now + 11 * 60_000)
        assertEquals(0, a.cellCount())
    }
}
