package ru.kefa.app

import org.junit.Assert.assertEquals
import org.junit.Test

class AccountPickTest {
    private val ids = listOf("0", "1", "2")

    @Test
    fun keepsLiveActive() {
        assertEquals("1", Store.pickAccount("1", ids, listOf("1", "2")))
    }

    @Test
    fun skipsDeadActive() {
        assertEquals("2", Store.pickAccount("0", ids, listOf("2")))
    }

    @Test
    fun keepsDeadSavedWhenNobodyIsLive() {
        assertEquals("1", Store.pickAccount("1", ids, emptyList()))
    }

    @Test
    fun unknownSavedFallsToFirst() {
        assertEquals("0", Store.pickAccount("9", ids, emptyList()))
    }

    @Test
    fun emptyListMeansLegacyZero() {
        assertEquals("0", Store.pickAccount(null, emptyList(), emptyList()))
    }
}
