package ru.kefa.app

import org.junit.Assert.assertEquals
import org.junit.Test

class BackgroundTest {
    @Test
    fun widgetLabelsAreShort() {
        assertEquals("Эко", KefaWidget.label("econom"))
        assertEquals("Ком", KefaWidget.label("comfort"))
        assertEquals("other", KefaWidget.label("other"))
    }

    @Test
    fun disabledWins() {
        assertEquals("выключена", bgStatus(false, true, 1_000L, 2_000L))
    }

    @Test
    fun runningShowsAge() {
        assertEquals(
            "работает · последний замер 2 мин назад",
            bgStatus(true, true, 1_000L, 121_000L),
        )
    }

    @Test
    fun stoppedBySystemShowsAge() {
        assertEquals(
            "остановлена системой · последний замер 1 ч назад",
            bgStatus(true, false, 1_000L, 3_601_000L),
        )
    }

    @Test
    fun neverRan() {
        assertEquals("не запущена", bgStatus(true, false, 0L, 5_000L))
    }
}
