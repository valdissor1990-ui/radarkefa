package ru.kefa.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocPickTest {
    private val now = 1_000_000L

    private fun fix(accuracyM: Float, ageMs: Long) =
        LocFix(0.0, 0.0, accuracyM, "gps", now - ageMs)

    @Test
    fun takesMostAccurateFreshFix() {
        val picked = LocPick.accurate(
            listOf(fix(50f, 0), fix(10f, 5_000), fix(30f, 1_000)),
            now,
            maxAgeMs = 120_000,
            maxAccuracyM = Loc.TARGET_M,
        )
        assertEquals(10f, picked!!.accuracyM, 0f)
    }

    @Test
    fun rejectsWorseThanTarget() {
        assertNull(
            LocPick.accurate(listOf(fix(200f, 0), fix(80f, 0)), now, 120_000, Loc.TARGET_M)
        )
    }

    @Test
    fun rejectsStaleFix() {
        assertNull(
            LocPick.accurate(listOf(fix(10f, 10 * 60_000L)), now, 120_000, Loc.TARGET_M)
        )
    }

    @Test
    fun emptyListGivesNull() {
        assertNull(LocPick.accurate(emptyList(), now, 120_000, Loc.TARGET_M))
        assertNull(LocPick.bestFresh(emptyList(), now, 120_000))
    }

    @Test
    fun bestFreshPrefersAccurateEvenIfOlder() {
        val picked = LocPick.bestFresh(listOf(fix(300f, 0), fix(20f, 60_000)), now, 120_000)
        assertEquals(20f, picked!!.accuracyM, 0f)
    }
}
