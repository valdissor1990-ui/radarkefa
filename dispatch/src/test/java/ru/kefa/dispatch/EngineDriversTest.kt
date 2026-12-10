package ru.kefa.dispatch

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class EngineDriversTest {
    private fun snapshotDrivers(): List<JSONObject> {
        val arr = Engine.snapshotJson(false).getJSONArray("drivers")
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    @Test
    fun `точка водителя округляется до трёх знаков и попадает в снимок`() {
        val reg = Engine.register(JSONObject().put("model", "test"))
        val id = reg.getString("deviceId")

        Engine.touchLocation(id, 57.0123456, 40.9876543)

        val d = snapshotDrivers().first { it.getString("id") == id }
        assertEquals(57.012, d.getDouble("lat"), 0.0001)
        assertEquals(40.988, d.getDouble("lon"), 0.0001)
    }

    @Test
    fun `водитель без координат в снимок не попадает`() {
        val reg = Engine.register(JSONObject().put("model", "test"))
        val id = reg.getString("deviceId")

        assertEquals(0, snapshotDrivers().count { it.getString("id") == id })
    }
}
