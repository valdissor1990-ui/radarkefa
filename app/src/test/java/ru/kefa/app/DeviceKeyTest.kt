package ru.kefa.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceKeyTest {
    @Test
    fun acceptsHex64() {
        assertTrue(isDeviceKey("0123456789abcdef".repeat(4)))
        assertTrue(isDeviceKey("A".repeat(64)))
    }

    @Test
    fun rejectsBrokenKeys() {
        assertFalse(isDeviceKey(""))
        assertFalse(isDeviceKey("0123456789abcdef".repeat(3)))
        assertFalse(isDeviceKey("z".repeat(64)))
        assertFalse(isDeviceKey("ключ".repeat(20)))
    }
}
