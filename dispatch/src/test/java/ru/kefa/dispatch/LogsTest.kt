package ru.kefa.dispatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LogsTest {
    private fun tempDir(): File = Files.createTempDirectory("kefa-logs").toFile()

    @Test
    fun appendsLinesToDeviceFile() {
        val dir = tempDir()
        Logs.init(dir)
        assertEquals(2, Logs.append("dev1", listOf("one", "two")))
        val file = File(dir, "logs/dev1.log")
        assertTrue(file.exists())
        assertEquals("one\ntwo\n", file.readText())
    }

    @Test
    fun ignoresEmptyBatch() {
        val dir = tempDir()
        Logs.init(dir)
        assertEquals(0, Logs.append("dev1", emptyList()))
        assertTrue(!File(dir, "logs/dev1.log").exists())
    }

    @Test
    fun sanitizesDeviceId() {
        val dir = tempDir()
        Logs.init(dir)
        Logs.append("../evil", listOf("x"))
        assertTrue(File(dir, "logs/evil.log").exists())
        assertTrue(!File(dir, "../evil.log").exists())
    }
}
