package ru.kefa.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SectorsTest {
    @Test
    fun hasTwentyUniqueSectors() {
        assertEquals(20, Sectors.all.size)
        assertEquals(20, Sectors.all.map { it.id }.distinct().size)
        assertEquals("s01", Sectors.all.first().id)
        assertEquals("s20", Sectors.all.last().id)
    }

    @Test
    fun findsSectorByPoint() {
        assertEquals("s11", Sectors.of(56.99, 40.97)!!.id)
    }

    @Test
    fun findsFirstAndLast() {
        assertEquals("s01", Sectors.of(56.941, 40.901)!!.id)
        assertEquals("s20", Sectors.of(57.059, 41.039)!!.id)
        assertEquals("s20", Sectors.of(57.06, 41.04)!!.id)
    }

    @Test
    fun outsideReturnsNull() {
        assertNull(Sectors.of(56.93, 40.97))
        assertNull(Sectors.of(57.0, 40.89))
        assertNull(Sectors.of(Double.NaN, 40.97))
    }

    @Test
    fun centerIsInsideSector() {
        for (s in Sectors.all) {
            assertTrue(s.contains(s.centerLat, s.centerLon))
            assertEquals(s.id, Sectors.of(s.centerLat, s.centerLon)!!.id)
        }
    }
}
