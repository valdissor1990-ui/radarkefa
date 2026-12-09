package ru.kefa.app

import org.junit.Assert.assertEquals
import org.junit.Test

class HmacTest {
    @Test fun knownVector() {
        // RFC 4231, test case 1 (key = "key", data = "The quick brown fox jumps over the lazy dog")
        val got = Api.hmacHex("6b6579", "The quick brown fox jumps over the lazy dog")
        assertEquals("f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8", got)
    }

    @Test fun differentKeysDifferentSignatures() {
        val a = Api.hmacHex("aa".repeat(32), "body")
        val b = Api.hmacHex("bb".repeat(32), "body")
        assertEquals(64, a.length)
        org.junit.Assert.assertNotEquals(a, b)
    }
}
