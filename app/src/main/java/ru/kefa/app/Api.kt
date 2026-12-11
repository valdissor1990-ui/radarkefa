package ru.kefa.app

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class ApiException(message: String, val code: Int = 0) : Exception(message)

object Api {
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    fun hmacHex(keyHex: String, message: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(keyHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray(), "HmacSHA256"))
        return Security.hex(mac.doFinal(message.toByteArray()))
    }

    private fun call(path: String, method: String = "GET", body: String? = null, auth: Boolean = true): String {
        repeat(2) { attempt ->
            val b = Request.Builder().url(Store.baseUrl + path)
            if (body != null) b.method(method, body.toRequestBody(jsonType))
            else b.method(method, null)
            b.header("x-app-version", "${BuildConfig.VERSION_CODE}")
            if (auth) {
                val id = Store.deviceId
                val key = Store.deviceKey
                if (id != null && key != null) {
                    b.header("x-device-id", id)
                    b.header("x-device-key", key)
                }
            }
            client.newCall(b.build()).execute().use { r ->
                val text = r.body?.string().orEmpty()
                // Сервер потерял устройство (переустановка, чистка data): заново регистрируемся и повторяем.
                if (r.code == 401 && auth && attempt == 0) {
                    Log.warn("api", "device unknown, re-registering")
                    Store.resetDevice()
                    registerIfNeeded()
                    return@repeat
                }
                if (!r.isSuccessful) throw ApiException("HTTP ${r.code} $path: ${text.take(200)}", r.code)
                return text
            }
        }
        throw ApiException("unauthorized $path", 401)
    }

    @Synchronized
    fun registerIfNeeded() {
        if (Store.deviceId != null && Store.deviceKey != null) return
        val body = JSONObject()
            .put("installId", Store.installId)
            .put("model", android.os.Build.MODEL)
            .put("sdk", android.os.Build.VERSION.SDK_INT)
            .put("versionCode", BuildConfig.VERSION_CODE)
            .put("versionName", BuildConfig.VERSION_NAME)
            .toString()
        val o = JSONObject(call("/api/device/register", "POST", body, auth = false))
        val id = o.optString("deviceId")
        val key = o.optString("deviceKey")
        if (id.isBlank() || key.length != 64) throw ApiException("bad register response")
        Store.deviceId = id
        Store.deviceKey = key
        Log.info("api", "device registered $id")
    }

    /** Снимок кэфов; заодно сообщает серверу свою точку для общей карты водителей. */
    fun snapshot(lat: Double? = null, lon: Double? = null): Snapshot {
        val q = if (lat != null && lon != null) "?lat=${round3(lat)}&lon=${round3(lon)}" else ""
        return Parse.snapshot(call("/api/snapshot$q"))
    }

    /** Замер в точке водителя + 4 луча по радиусу. Координаты уходят только в запросе. */
    fun nearby(lat: Double, lon: Double, radiusKm: Double = 1.0): Nearby {
        val raw = call("/api/at?lat=$lat&lon=$lon&radiusKm=$radiusKm")
        return Parse.nearby(raw) ?: throw ApiException("bad nearby response")
    }

    /** Последний релиз на GitHub: тег vNN и APK в ассетах. */
    fun latest(): OtaManifest? {
        val req = Request.Builder()
            .url("https://api.github.com/repos/${BuildConfig.OTA_OWNER}/${BuildConfig.OTA_REPO}/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "radarkefa")
            .get()
            .build()
        client.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw ApiException("github ${r.code}", r.code)
            return Parse.githubRelease(text)
        }
    }

    /**
     * Возвращает только новые команды: nonce должен расти, иначе ответ считается повтором.
     * Синхронизация нужна, чтобы UI и воркер не обгоняли друг друга: сервер удаляет
     * команды при выдаче, и ответ, пришедший позже нового, иначе будет выброшен.
     */
    @Synchronized
    fun commands(retry: Boolean = true): List<Command> {
        val key = Store.deviceKey ?: return emptyList()
        val id = Store.deviceId ?: return emptyList()
        val req = Request.Builder()
            .url(Store.baseUrl + "/api/device/commands")
            .header("x-device-id", id)
            .header("x-device-key", key)
            .header("x-app-version", "${BuildConfig.VERSION_CODE}")
            .get()
            .build()
        client.newCall(req).execute().use { r ->
            if (r.code == 401 && retry) {
                Store.resetDevice()
                registerIfNeeded()
                return commands(retry = false)
            }
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw ApiException("HTTP ${r.code} commands", r.code)
            val sig = r.header("x-kefa-signature").orEmpty()
            if (hmacHex(key, text) != sig) {
                Log.error("api", "commands signature mismatch")
                throw ApiException("bad signature")
            }
            val (nonce, list) = Parse.commands(text)
            if (nonce <= Store.lastCommandNonce) return emptyList()
            Store.lastCommandNonce = nonce
            return list
        }
    }

    fun ack(commandId: String, status: String, result: String = "") {
        val body = JSONObject().put("commandId", commandId).put("status", status).put("result", result).toString()
        call("/api/device/ack", "POST", body)
    }

    /** Отчёт водителя: координаты округляются до 3 знаков, сервер хранит только сектор. */
    fun report(lat: Double, lon: Double, tariff: String, kef: Double, extraRub: Int?, observedAtMs: Long): String? {
        val body = JSONObject()
            .put("lat", round3(lat))
            .put("lon", round3(lon))
            .put("tariff", tariff)
            .put("kef", kef)
            .put("extraRub", extraRub ?: JSONObject.NULL)
            .put("observedAtMs", observedAtMs)
            .toString()
        val o = JSONObject(call("/api/report", "POST", body))
        if (!o.optBoolean("accepted")) return null
        val sector = o.optString("sector").ifBlank { null } ?: return null
        Store.lastReportAt = System.currentTimeMillis()
        Store.lastReportSector = sector
        return sector
    }

    private fun round3(v: Double): Double = Math.round(v * 1000.0) / 1000.0

    fun sendLogs(entries: List<String>): Int {
        Log.info("api", "send logs n=${entries.size}")
        val arr = org.json.JSONArray()
        entries.takeLast(400).forEach { arr.put(it) }
        val body = JSONObject()
            .put("deviceId", Store.deviceId)
            .put("versionCode", BuildConfig.VERSION_CODE)
            .put("entries", arr)
            .toString()
        val text = call("/api/logs", "POST", body)
        return JSONObject(text).optInt("accepted")
    }
}
