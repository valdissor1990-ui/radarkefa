package ru.kefa.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CookiesTest {
    @Test
    fun `merge склеивает домены без дублей и первый побеждает`() {
        val merged = Cookies.merge(
            listOf(
                "Session_id=abc; L=one",
                "Session_id=other; yandexuid=42",
                null,
            )
        )
        assertEquals("Session_id=abc; L=one; yandexuid=42", merged)
        assertEquals(listOf("Session_id", "L", "yandexuid"), Cookies.names(merged))
    }

    @Test
    fun `httpOnly Session_id распознаётся`() {
        assertTrue(Cookies.hasSession("Session_id=secret; sessionid2=x"))
        assertFalse(Cookies.hasSession("sessionid2=x; yandexuid=42"))
    }

    @Test
    fun `userId достаётся из json redux и вложенной строки`() {
        val direct = """{"session":{"userId":"E5F90E4D19044040A52EA155FD36FF1D"}}"""
        assertEquals("e5f90e4d19044040a52ea155fd36ff1d", Cookies.userIdFrom(direct))
        val nested = """{"persist:session":"{\"userId\":\"e5f90e4d19044040a52ea155fd36ff1d\"}"}"""
        assertEquals("e5f90e4d19044040a52ea155fd36ff1d", Cookies.userIdFrom(nested))
        assertNull(Cookies.userIdFrom("""{"userId":"short"}"""))
    }

    @Test
    fun `isUserId принимает только 32 hex`() {
        assertTrue(Cookies.isUserId("e5f90e4d19044040a52ea155fd36ff1d"))
        assertFalse(Cookies.isUserId("zE5F90E4D19044040A52EA155FD36FF1D"))
        assertFalse(Cookies.isUserId(""))
        assertFalse(Cookies.isUserId(null))
    }
}
