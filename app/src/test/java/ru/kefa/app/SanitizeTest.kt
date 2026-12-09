package ru.kefa.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SanitizeTest {
    @Test
    fun hidesSecretsTokensAndCoordinates() {
        val line = "INFO/api: Cookie: Session_id=abc123; yandexuid=98765; " +
            "x-device-key=deadbeef key=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef " +
            "lat=56.9999 lon=40.9739"
        val out = Log.sanitize(line)
        assertFalse(out.contains("abc123"))
        assertFalse(out.contains("98765"))
        assertFalse(out.contains("56.9999"))
        assertFalse(out.contains("40.9739"))
        assertFalse(out.contains("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"))
        assertTrue(out.contains("<hidden>"))
        assertTrue(out.contains("<coord>"))
        assertTrue(out.contains("<hex>"))
    }

    @Test
    fun keepsOrdinaryLines() {
        val line = "16:01:02 INFO/pass: зоны ok=5 fail=0 за 320 мс"
        assertTrue(Log.sanitize(line) == line)
    }
}
