package ru.kefa.dispatch

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class EngineReportTest {
    private fun body(
        lat: Double = 56.99,
        lon: Double = 40.97,
        tariff: String = "econom",
        kef: Double = 1.4,
        at: Long = System.currentTimeMillis(),
    ) = JSONObject()
        .put("lat", lat)
        .put("lon", lon)
        .put("tariff", tariff)
        .put("kef", kef)
        .put("extraRub", 40)
        .put("observedAtMs", at)

    private fun device() = "test-${System.nanoTime()}"

    @Test
    fun acceptsAndMapsToSector() {
        val (code, json) = Engine.report(device(), body())
        assertEquals(200, code)
        assertEquals(true, json.getBoolean("accepted"))
        assertEquals("s11", json.getString("sector"))
    }

    @Test
    fun rejectsOutsideCity() {
        val (code, _) = Engine.report(device(), body(lat = 55.0, lon = 37.0))
        assertEquals(400, code)
    }

    @Test
    fun rejectsUnknownTariffAndBadKef() {
        assertEquals(400, Engine.report(device(), body(tariff = "vip")).first)
        assertEquals(400, Engine.report(device(), body(kef = 9.0)).first)
    }

    @Test
    fun rateLimitsSameDeviceAndTariff() {
        val id = device()
        assertEquals(200, Engine.report(id, body()).first)
        assertEquals(429, Engine.report(id, body()).first)
    }

    @Test
    fun allowsBothTariffsFromOneMeasurement() {
        val id = device()
        assertEquals(200, Engine.report(id, body(tariff = "econom")).first)
        assertEquals(200, Engine.report(id, body(tariff = "comfort")).first)
    }

    @Test
    fun `rejects report far from last known location`() {
        val id = Engine.register(JSONObject().put("model", "test")).getString("deviceId")
        Engine.touchLocation(id, 56.99, 40.97)
        assertEquals(400, Engine.report(id, body(lat = 57.05, lon = 41.03)).first)
    }

    @Test
    fun `accepts report near last known location`() {
        val id = Engine.register(JSONObject().put("model", "test")).getString("deviceId")
        Engine.touchLocation(id, 56.99, 40.97)
        assertEquals(200, Engine.report(id, body(lat = 56.995, lon = 40.975)).first)
    }
}
