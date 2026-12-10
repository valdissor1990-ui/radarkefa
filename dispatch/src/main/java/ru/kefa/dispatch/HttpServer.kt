package ru.kefa.dispatch

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import ru.kefa.core.Config
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors

/**
 * Минимальный HTTP/1.1-сервер на ServerSocket: Content-Length, Connection: close,
 * один поток на соединение. Нужен только водительскому приложению в локальной сети.
 */
class HttpServer(private val port: Int) {
    private var server: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(8)
    @Volatile private var running = false

    @Synchronized
    fun start() {
        if (running) return
        server = ServerSocket(port)
        running = true
        Thread({
            while (running) {
                val s = try {
                    server?.accept()
                } catch (e: Exception) {
                    null
                } ?: break
                pool.execute { handle(s) }
            }
        }, "kefa-http").start()
        Log.info("http", "слушаю 0.0.0.0:$port")
    }

    @Synchronized
    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
        pool.shutdownNow()
        Log.info("http", "остановлен")
    }

    private fun handle(socket: Socket) {
        try {
            socket.soTimeout = 10_000
            val input = BufferedInputStream(socket.getInputStream())
            val head = readHead(input) ?: return
            val lines = head.split("\r\n")
            val parts = lines.first().split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val target = parts[1]
            val path = target.substringBefore('?')
            val query = parseQuery(target.substringAfter('?', ""))
            val headers = HashMap<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) headers[lines[i].substring(0, idx).trim().lowercase()] = lines[i].substring(idx + 1).trim()
            }
            val len = headers["content-length"]?.toIntOrNull() ?: 0
            val body = if (len > 0) {
                val buf = ByteArray(len)
                var read = 0
                while (read < len) {
                    val n = input.read(buf, read, len - read)
                    if (n <= 0) break
                    read += n
                }
                String(buf, 0, read, Charsets.UTF_8)
            } else ""

            val out = socket.getOutputStream()
            route(method, path, query, headers, body, out)
        } catch (e: Exception) {
            Log.warn("http", "соединение: ${e.message}")
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun readHead(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        var last4 = 0
        while (sb.length < 16_384) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            sb.append(b.toChar())
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) return sb.toString()
        }
        return sb.toString()
    }

    private fun route(method: String, path: String, query: Map<String, String>, headers: Map<String, String>, body: String, out: OutputStream) {
        val deviceId = headers["x-device-id"]
        val deviceKey = headers["x-device-key"]

        when {
            path == "/api/health" -> respond(out, 200, Engine.health().toString())

            path == "/api/device/register" && method == "POST" -> {
                val req = runCatching { JSONObject(body) }.getOrElse { JSONObject() }
                respond(out, 200, Engine.register(req).toString())
            }

            path == "/api/device/commands" -> {
                if (!Engine.authorized(deviceId, deviceKey)) return respond(out, 401, error("unknown device"))
                val (nonce, list) = Engine.commandsFor(deviceId!!)
                val arr = org.json.JSONArray()
                list.forEach { c ->
                    arr.put(JSONObject().put("id", c.id).put("type", c.type).put("args", c.args ?: JSONObject()))
                }
                val text = JSONObject().put("nonce", nonce).put("commands", arr).toString()
                val sig = Crypto.hmacHex(deviceKey!!, text)
                respond(out, 200, text, mapOf("x-kefa-signature" to sig))
            }

            path == "/api/device/ack" -> {
                if (!Engine.authorized(deviceId, deviceKey)) return respond(out, 401, error("unknown device"))
                respond(out, 200, JSONObject().put("ok", true).toString())
            }

            path == "/api/logs" && method == "POST" -> {
                if (!Engine.authorized(deviceId, deviceKey)) return respond(out, 401, error("unknown device"))
                val req = runCatching { JSONObject(body) }.getOrNull()
                    ?: return respond(out, 400, error("bad json"))
                val entries = req.optJSONArray("entries")
                val lines = buildList {
                    if (entries != null) for (i in 0 until entries.length()) add(entries.optString(i))
                }
                val accepted = Logs.append(deviceId!!, lines)
                Log.info("logs", "водитель прислал журнал: $accepted строк")
                respond(out, 200, JSONObject().put("accepted", accepted).toString())
            }

            path == "/api/report" && method == "POST" -> {
                if (!Engine.authorized(deviceId, deviceKey)) return respond(out, 401, error("unknown device"))
                val req = runCatching { JSONObject(body) }.getOrNull()
                    ?: return respond(out, 400, error("bad json"))
                val (code, json) = Engine.report(deviceId!!, req)
                respond(out, code, json.toString())
            }

            path == "/api/app/latest" -> respond(out, 404, error("not found"))

            path == "/api/snapshot" -> {
                if (!Engine.authorized(deviceId, deviceKey)) return respond(out, 401, error("unknown device"))
                val lat = query["lat"]?.toDoubleOrNull()
                val lon = query["lon"]?.toDoubleOrNull()
                if (lat != null && lon != null) Engine.touchLocation(deviceId!!, lat, lon)
                respond(out, 200, Engine.snapshotJson(false).toString())
            }

            path == "/api/at" -> {
                if (!Engine.authorized(deviceId, deviceKey)) return respond(out, 401, error("unknown device"))
                val lat = query["lat"]?.toDoubleOrNull()
                val lon = query["lon"]?.toDoubleOrNull()
                if (lat == null || lon == null) return respond(out, 400, error("lat/lon required"))
                val radius = (query["radiusKm"]?.toDoubleOrNull() ?: Config.RADIUS_KM).coerceIn(0.2, 5.0)
                val dirs = query["dirs"]?.toIntOrNull() ?: 4
                if (Engine.pointNow(lat, lon).isNullOrEmpty()) Engine.enqueue(lat, lon)
                respond(out, 200, Engine.nearbyJson(lat, lon, radius, dirs).toString())
            }

            else -> respond(out, 404, error("not found"))
        }
    }

    private fun error(msg: String): String = JSONObject().put("error", msg).toString()

    private fun respond(out: OutputStream, code: Int, body: String, extra: Map<String, String> = emptyMap()) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $code ${reason(code)}\r\n")
        sb.append("content-type: application/json; charset=utf-8\r\n")
        sb.append("content-length: ${bytes.size}\r\n")
        sb.append("cache-control: no-store\r\n")
        sb.append("connection: close\r\n")
        for ((k, v) in extra) sb.append("$k: $v\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun reason(code: Int): String = when (code) {
        200 -> "OK"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        404 -> "Not Found"
        429 -> "Too Many Requests"
        500 -> "Internal Server Error"
        else -> "OK"
    }

    private fun parseQuery(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val map = HashMap<String, String>()
        for (pair in raw.split('&')) {
            val i = pair.indexOf('=')
            if (i <= 0) continue
            val k = URLDecoder.decode(pair.substring(0, i), "UTF-8")
            val v = URLDecoder.decode(pair.substring(i + 1), "UTF-8")
            map[k] = v
        }
        return map
    }
}
