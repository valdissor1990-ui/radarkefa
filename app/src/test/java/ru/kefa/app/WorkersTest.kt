package ru.kefa.app

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkersTest {
    @Test
    fun `400 returns failure`() {
        val e = ApiException("bad request", 400)
        assertEquals(androidx.work.ListenableWorker.Result.failure(), DeviceWorker.toWorkerResult(e))
    }

    @Test
    fun `408 returns retry`() {
        val e = ApiException("request timeout", 408)
        assertEquals(androidx.work.ListenableWorker.Result.retry(), DeviceWorker.toWorkerResult(e))
    }

    @Test
    fun `429 returns retry`() {
        val e = ApiException("too many requests", 429)
        assertEquals(androidx.work.ListenableWorker.Result.retry(), DeviceWorker.toWorkerResult(e))
    }

    @Test
    fun `500 returns retry`() {
        val e = ApiException("server error", 500)
        assertEquals(androidx.work.ListenableWorker.Result.retry(), DeviceWorker.toWorkerResult(e))
    }

    @Test
    fun `IOException returns retry`() {
        val e = java.io.IOException("network down")
        assertEquals(androidx.work.ListenableWorker.Result.retry(), DeviceWorker.toWorkerResult(e))
    }
}
