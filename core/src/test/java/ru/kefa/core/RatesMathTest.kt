package ru.kefa.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RatesMathTest {
    @Test
    fun `ставка из живого ответа Яндекса`() {
        assertEquals(13.0, RatesMath.parseRate("включено 1 км, далее 13 \$SIGN\$\$CURRENCY\$/км")!!, 0.001)
        assertEquals(6.9, RatesMath.parseRate("включено 1 мин., далее 6,9 \$SIGN\$\$CURRENCY\$/мин.")!!, 0.001)
        assertEquals(15.8, RatesMath.parseRate("далее 15,8 \$SIGN\$\$CURRENCY\$/км")!!, 0.001)
        assertEquals(85.0, RatesMath.parseRate("от 85 \$SIGN\$\$CURRENCY\$")!!, 0.001)
        assertNull(RatesMath.parseRate(null))
        assertNull(RatesMath.parseRate("нет цены"))
    }

    @Test
    fun `длина и время маршрута`() {
        assertEquals(5.2, RatesMath.parseNum("5,2 км", false)!!, 0.001)
        assertEquals(13.0, RatesMath.parseNum("13 мин", true)!!, 0.001)
        assertEquals(0.6, RatesMath.parseNum("600 м", false)!!, 0.001)
        assertEquals(1.0, RatesMath.parseNum("60 с", true)!!, 0.001)
    }

    @Test
    fun `кэф и надбавка совпадают с эталоном`() {
        val station = RatesMath.extraRub(
            perKm = 15.41, perMin = 7.11, basePerKm = 13.0, basePerMin = 6.0,
            minRate = 115.0, k = 1.19, distKm = 3.0, mins = 9.0
        )
        assertEquals(20, station)

        val south = RatesMath.extraRub(
            perKm = 18.34, perMin = 8.47, basePerKm = 13.0, basePerMin = 6.0,
            minRate = 165.0, k = 1.41, distKm = 4.5, mins = 11.0
        )
        assertEquals(59, south)

        assertEquals(1.41, RatesMath.kef(18.34, 13.0), 0.001)
        assertTrue(RatesMath.baseDrift(0.85, 1.0))
        assertTrue(!RatesMath.baseDrift(1.0, 1.0))
    }

    @Test
    fun `id точки не зависит от локали`() {
        assertEquals("p57.000_40.974", Config.pointId(56.9999, 40.9739))
        assertEquals("p56.970_40.970", Config.pointId(56.97, 40.97))
    }

    @Test
    fun `луч на 1 км уходит на север`() {
        val (lat, lon) = Config.destPoint(56.9999, 40.9739, 0.0, 1.0)
        assertTrue(lat > 57.0)
        assertEquals(40.9739, lon, 0.001)
    }

    @Test
    fun `точки вне района в очередь не идут`() {
        assertTrue(Config.inArea(56.9999, 40.9739))
        for (bearing in listOf(0.0, 90.0, 180.0, 270.0)) {
            val (lat, lon) = Config.destPoint(56.9999, 40.9739, bearing, Config.RADIUS_KM)
            assertTrue("луч $bearing", Config.inArea(lat, lon))
        }
        assertTrue(!Config.inArea(39.237, -123.150))
        assertTrue(!Config.inArea(57.5, 40.9739))
    }

    @Test
    fun `пустые значения и число в parseNum`() {
        assertNull(RatesMath.parseNum(null, false))
        assertNull(RatesMath.parseNum(org.json.JSONObject.NULL, false))
        assertEquals(2.5, RatesMath.parseNum(2.5, false)!!, 0.001)
    }

    @Test
    fun `надбавка без дистанции и минимума не считается`() {
        assertNull(RatesMath.extraRub(15.0, 7.0, 13.0, 6.0, null, 1.15, null, null))
        assertEquals(9, RatesMath.extraRub(15.0, 7.0, 13.0, 6.0, 70.0, 1.13, null, null))
    }
}
