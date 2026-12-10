package ru.kefa.dispatch

import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpServerDriversTest {
    private fun call(
        port: Int,
        path: String,
        method: String = "GET",
        body: String? = null,
        id: String? = null,
        key: String? = null,
    ): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        if (id != null) c.setRequestProperty("x-device-id", id)
        if (key != null) c.setRequestProperty("x-device-key", key)
        if (body != null) {
            c.doOutput = true
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        c.disconnect()
        return code to text
    }

    private fun register(port: Int, model: String): Pair<String, String> {
        val (_, text) = call(
            port, "/api/device/register", "POST",
            JSONObject().put("model", model).toString(),
        )
        val o = JSONObject(text)
        return o.getString("deviceId") to o.getString("deviceKey")
    }

    private fun snapshot(port: Int, id: String, key: String, lat: Double, lon: Double): JSONObject {
        val (code, text) = call(port, "/api/snapshot?lat=$lat&lon=$lon", id = id, key = key)
        assertEquals(200, code)
        return JSONObject(text)
    }

    @Test
    fun `второй водитель видит округлённую точку первого`() {
        val port = ServerSocket(0).use { it.localPort }
        val server = HttpServer(port)
        server.start()
        try {
            val (idA, keyA) = register(port, "a")
            val (idB, keyB) = register(port, "b")

            snapshot(port, idA, keyA, 57.0123456, 40.9876543)
            val drivers = snapshot(port, idB, keyB, 57.0, 41.0).getJSONArray("drivers")
            val a = (0 until drivers.length())
                .map { drivers.getJSONObject(it) }
                .first { it.getString("id") == idA }

            assertEquals(57.012, a.getDouble("lat"), 0.0001)
            assertEquals(40.988, a.getDouble("lon"), 0.0001)
            assertTrue(a.getLong("at") > 0)
        } finally {
            server.stop()
        }
    }
}
