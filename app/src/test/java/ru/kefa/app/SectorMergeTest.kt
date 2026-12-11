package ru.kefa.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SectorMergeTest {
    private val now = 1_800_000_000_000L

    private fun cell(dispatch: Reading?, drivers: Reading? = null) = SectorCell(
        id = "s11",
        name = "Сектор 11",
        lat = 56.99,
        lon = 40.97,
        tariff = "econom",
        dispatch = dispatch,
        drivers = drivers,
    )

    @Test
    fun `аномальный замер диспетчера не попадает на карту`() {
        val v = SectorMerge.value(cell(Reading(0.8, null, now, baseDrift = true)), now)
        assertNull(v)
    }

    @Test
    fun `аномальный диспетчер уступает водителям`() {
        val v = SectorMerge.value(
            cell(
                dispatch = Reading(0.8, null, now - 10_000, baseDrift = true),
                drivers = Reading(1.4, 40, now - 5_000),
            ),
            now,
        )!!
        assertEquals("водители", v.note)
        assertEquals(1.4, v.kef!!, 0.001)
        assertEquals(40, v.rub)
    }

    @Test
    fun `возраст расхождения считается по старому источнику`() {
        val v = SectorMerge.value(
            cell(
                dispatch = Reading(1.0, 20, now - 10_000),
                drivers = Reading(1.5, 50, now - 2_000),
            ),
            now,
        )!!
        assertEquals("расхождение", v.note)
        assertEquals(10L, v.ageSec)
    }
}
