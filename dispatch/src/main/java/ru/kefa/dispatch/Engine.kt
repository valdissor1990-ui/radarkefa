package ru.kefa.dispatch

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import ru.kefa.core.ApiError
import ru.kefa.core.Config
import ru.kefa.core.Rates
import ru.kefa.core.RatesMath
import ru.kefa.core.Sectors
import ru.kefa.core.Tariff
import ru.kefa.core.Yandex
import ru.kefa.core.Zone
import ru.kefa.core.report.DriverReport
import ru.kefa.core.report.ReportAggregator
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

data class Cell(
    val zoneId: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val tariff: String,
    val tariffName: String,
    val status: String,
    val perKm: Double?,
    val perMin: Double?,
    val min: Int?,
    val price: Int?,
    val demand: String?,
    val value: Double?,
    val kef: Double?,
    val kefMin: Double?,
    val extraRub: Int?,
    val baseDrift: Boolean,
    val measuredAt: Long,
    val distance: String?,
    val time: String?,
    val lastError: String? = null,
) {
    val cellId: String get() = "$zoneId:$tariff"

    fun json(): JSONObject = JSONObject()
        .put("id", zoneId)
        .put("zoneId", zoneId)
        .put("name", name)
        .put("lat", lat)
        .put("lon", lon)
        .put("tariff", tariff)
        .put("tariffName", tariffName)
        .put("cellId", cellId)
        .put("status", status)
        .put("perKm", perKm ?: JSONObject.NULL)
        .put("perMin", perMin ?: JSONObject.NULL)
        .put("min", min ?: JSONObject.NULL)
        .put("price", price ?: JSONObject.NULL)
        .put("demand", demand ?: JSONObject.NULL)
        .put("value", value ?: JSONObject.NULL)
        .put("kef", kef ?: JSONObject.NULL)
        .put("kefMin", kefMin ?: JSONObject.NULL)
        .put("kRaw", kef ?: JSONObject.NULL)
        .put("extraRub", extraRub ?: JSONObject.NULL)
        .put("baseDrift", baseDrift)
        .put("measuredAt", measuredAt)
        .put("source", "dispatch")
        .put("baseVersion", "v0-manual")
        .put("distance", distance ?: JSONObject.NULL)
        .put("time", time ?: JSONObject.NULL)
        .put("ageSec", max(0L, (System.currentTimeMillis() - measuredAt) / 1000))
        .put("lastError", lastError ?: JSONObject.NULL)
}

data class Device(
    val id: String,
    val key: String,
    val installId: String,
    val model: String,
    val seenAt: Long,
    val lat: Double? = null,
    val lon: Double? = null,
    val locAt: Long = 0L,
)

data class Cmd(val id: String, val type: String, val args: JSONObject?)

/**
 * Всё состояние диспетчера и единственный писатель: проходы опроса идут под mutex,
 * чтение HTTP-потоками — по неизменяемым снимкам @Volatile.
 */
object Engine {
    private val mutex = Mutex()

    @Volatile var cells: Map<String, Cell> = emptyMap()
    @Volatile var points: Map<String, Cell> = emptyMap()
    @Volatile var lastPassAt = 0L
    @Volatile var lastSuccessAt = 0L
    @Volatile var keyState = "idle"
    @Volatile var lastError: String? = null
    @Volatile var degraded = false
    @Volatile var stoppedReason: String? = null
    @Volatile var baseVersion = "v0-manual"

    private val queue = ArrayDeque<String>()
    private var lastPointAt = 0L

    val devices = ConcurrentHashMap<String, Device>()
    private val commands = ConcurrentHashMap<String, MutableList<Cmd>>()
    private val nonces = ConcurrentHashMap<String, Long>()

    private val requestTimes = ArrayDeque<Long>()

    private val reports = ReportAggregator()
    private val reportTimes = ConcurrentHashMap<String, Long>()
    private var sectorCursor = 0

    @Volatile var reportsAccepted = 0L
    @Volatile var reportsRejected = 0L

    fun health(): JSONObject = JSONObject()
        .put("ok", true)
        .put("updatedAt", lastPassAt)
        .put("lastSuccessAt", lastSuccessAt)
        .put("stale", lastPassAt == 0L || System.currentTimeMillis() - lastPassAt > 2 * Store.intervalMs)
        .put("degraded", degraded)
        .put("stoppedReason", stoppedReason ?: JSONObject.NULL)
        .put("keyState", keyState)
        .put("zones", Config.zones.size)
        .put("cells", cells.size)
        .put("points", points.size)
        .put("queued", synchronized(queue) { queue.size })
        .put("pointsCached", points.size)
        .put("baseVersion", baseVersion)
        .put("lastError", lastError ?: JSONObject.NULL)
        .put("sectors", Sectors.all.size)
        .put("reportCells", reports.cellCount())
        .put("reportsAccepted", reportsAccepted)
        .put("reportsRejected", reportsRejected)
        .put("logLines", Logs.acceptedLines)

    /** Один цикл: якоря, затем очередь точек. */
    suspend fun pass() = mutex.withLock {
        val cookie = Store.cookie
        val userId = Store.userId
        if (cookie.isBlank() || userId.isBlank()) {
            keyState = "not_configured"
            stoppedReason = "нет cookie или userId в настройках"
            return@withLock
        }
        val started = System.currentTimeMillis()
        var ok = 0
        var failed = 0
        val allSectors = Sectors.all
        val from = sectorCursor % allSectors.size
        val batch = (0 until Config.SECTORS_PER_PASS).map { allSectors[(from + it) % allSectors.size] }
        sectorCursor = (from + Config.SECTORS_PER_PASS) % allSectors.size
        for (sector in batch) {
            val zone = Zone(sector.id, sector.name, sector.centerLat, sector.centerLon)
            try {
                takeBudget()
                val rates = Yandex.routestats(cookie, userId, zone.lat, zone.lon)
                val next = LinkedHashMap(cells)
                for (t in Config.tariffs) {
                    val r = rates[t.id] ?: continue
                    next["${zone.id}:${t.id}"] = cellOf(zone, t, r)
                    ok++
                }
                cells = next
            } catch (e: Exception) {
                failed++
                lastError = "zone ${zone.id}: ${e.message}"
                degraded = true
                keyState = when ((e as? ApiError)?.code) {
                    429 -> "cooldown"
                    401, 403 -> "auth"
                    else -> keyState
                }
                Log.warn("zone", "ошибка ${zone.id}: ${e.message}")
            }
        }
        if (failed == 0) {
            degraded = false
            lastError = null
            if (keyState != "active") keyState = "active"
        }
        lastPassAt = System.currentTimeMillis()
        if (ok > 0) lastSuccessAt = lastPassAt
        Log.info("pass", "зоны ok=$ok fail=$failed за ${lastPassAt - started} мс")

        drainPointsLocked(cookie, userId, Config.QUEUE_PER_PASS)
        evictPointsLocked()
        reports.prune(System.currentTimeMillis())
    }

    private fun takeBudget() {
        val now = System.currentTimeMillis()
        synchronized(requestTimes) {
            while (requestTimes.isNotEmpty() && now - requestTimes.first() > 60_000) requestTimes.removeFirst()
            if (requestTimes.size >= 11) throw ApiError("budget", 429)
            requestTimes.addLast(now)
        }
    }

    private fun cellOf(zone: Zone, t: Tariff, r: Rates): Cell {
        val perKm = r.perKm ?: 0.0
        val perMin = r.perMin ?: 0.0
        val k = RatesMath.kef(perKm, t.basePerKm)
        val kMin = RatesMath.kef(perMin, t.basePerMin)
        val drift = RatesMath.baseDrift(k, kMin)
        val extra = RatesMath.extraRub(perKm, perMin, t.basePerKm, t.basePerMin, r.min, k, r.distanceKm, r.timeMin)
        return Cell(
            zoneId = zone.id, name = zone.name, lat = zone.lat, lon = zone.lon,
            tariff = t.id, tariffName = t.name, status = "ok",
            perKm = perKm, perMin = perMin, min = r.min?.toInt(), price = r.price,
            demand = r.demand, value = r.value, kef = k, kefMin = kMin,
            extraRub = if (drift) null else extra, baseDrift = drift,
            measuredAt = System.currentTimeMillis(),
            distance = r.distanceKm?.let { String.format(Locale.US, "%.1f км", it) },
            time = r.timeMin?.let { "${it.toInt()} мин" },
        )
    }

    /** Точка: null — нет данных и замер не разрешён прямо сейчас. */
    fun pointNow(lat: Double, lon: Double): Map<String, Cell>? {
        val id = Config.pointId(lat, lon)
        val cached = points.filterKeys { it.startsWith("$id:") }
        if (cached.isNotEmpty() && System.currentTimeMillis() - cached.values.first().measuredAt < Config.POINT_TTL_MS) {
            return cached
        }
        return null
    }

    fun enqueue(lat: Double, lon: Double) {
        if (!Config.inArea(lat, lon)) return
        val id = Config.pointId(lat, lon)
        synchronized(queue) {
            if (queue.none { it == id } && queue.size < Config.POINT_QUEUE_MAX) queue.addLast(id)
        }
    }

    suspend fun measureHere(lat: Double, lon: Double): Boolean = withTimeoutOrNull(9_000) {
        mutex.withLock {
        if (!Config.inArea(lat, lon)) return@withLock false
        val now = System.currentTimeMillis()
        if (now - lastPointAt < Config.POINT_MIN_INTERVAL_MS) return@withLock false
        val cookie = Store.cookie
        val userId = Store.userId
        if (cookie.isBlank() || userId.isBlank()) return@withLock false
        return@withLock try {
            takeBudget()
            val rates = Yandex.routestats(cookie, userId, lat, lon)
            val id = Config.pointId(lat, lon)
            val next = LinkedHashMap(points)
            for (t in Config.tariffs) {
                val r = rates[t.id] ?: continue
                val zone = Zone(id, "Точка", lat, lon)
                next["$id:${t.id}"] = cellOf(zone, t, r)
            }
            points = next
            lastPointAt = now
            true
        } catch (e: Exception) {
            Log.warn("point", "замер здесь не удался: ${e.message}")
            false
        }
        }
    } ?: false

    private suspend fun drainPointsLocked(cookie: String, userId: String, count: Int) {
        var n = count
        while (n > 0) {
            val id = synchronized(queue) { queue.removeFirstOrNull() } ?: return
            val (lat, lon) = parsePointId(id) ?: continue
            val cached = points.filterKeys { it.startsWith("$id:") }
            if (cached.isNotEmpty() && System.currentTimeMillis() - cached.values.first().measuredAt < Config.POINT_TTL_MS) continue
            n--
            try {
                takeBudget()
                val rates = Yandex.routestats(cookie, userId, lat, lon)
                val next = LinkedHashMap(points)
                val zone = Zone(id, "Точка", lat, lon)
                for (t in Config.tariffs) {
                    val r = rates[t.id] ?: continue
                    next["$id:${t.id}"] = cellOf(zone, t, r)
                }
                points = next
                lastPointAt = System.currentTimeMillis()
            } catch (e: Exception) {
                // Битая точка не должна блокировать очередь: выбрасываем её и идём дальше.
                Log.warn("point", "очередь $id: ${e.message}")
            }
        }
    }

    private fun parsePointId(id: String): Pair<Double, Double>? = runCatching {
        val body = id.removePrefix("p")
        val parts = body.split("_")
        parts[0].toDouble() to parts[1].toDouble()
    }.getOrNull()

    private fun evictPointsLocked() {
        val now = System.currentTimeMillis()
        var next = LinkedHashMap(points)
        next.entries.removeIf { now - it.value.measuredAt > Config.POINT_EVICT_MS }
        while (next.size > Config.POINT_MAX) {
            val oldest = next.entries.minByOrNull { it.value.measuredAt } ?: break
            next.remove(oldest.key)
        }
        points = next
    }

    /** Точка водителя + лучи: только кэш, недостающие уходят в очередь. */
    fun nearbyJson(lat: Double, lon: Double, radiusKm: Double, dirs: Int): JSONObject {
        val hereId = Config.pointId(lat, lon)
        val here = points.filterKeys { it.startsWith("$hereId:") }
        var pending = 0
        val ring = JSONArray()
        for ((dir, bearing) in Config.dirs(dirs)) {
            val (dLat, dLon) = Config.destPoint(lat, lon, bearing, radiusKm)
            val id = Config.pointId(dLat, dLon)
            val cached = points.filterKeys { it.startsWith("$id:") }
            val fresh = cached.isNotEmpty() && System.currentTimeMillis() - cached.values.first().measuredAt < Config.POINT_TTL_MS
            if (!fresh) {
                enqueue(dLat, dLon)
                pending++
            }
            val cells = JSONArray()
            (if (fresh) cached.values else emptyList()).sortedBy { it.tariff }.forEach { cells.put(it.json()) }
            ring.put(
                JSONObject()
                    .put("dir", dir)
                    .put("bearing", bearing.toInt())
                    .put("distanceKm", radiusKm)
                    .put("cells", cells)
            )
        }
        val hereArr = JSONArray()
        here.values.sortedBy { it.tariff }.forEach { hereArr.put(it.json()) }
        return JSONObject()
            .put("probe", Config.PROBE_VERSION)
            .put("radiusKm", radiusKm)
            .put("here", hereArr)
            .put("ring", ring)
            .put("pending", pending)
            .put("degraded", degraded)
    }

    fun snapshotJson(admin: Boolean): JSONObject {
        val all = cells.values.sortedWith(compareBy({ it.name }, { it.tariff }))
        val arr = JSONArray()
        all.forEach { arr.put(it.json()) }
        return JSONObject()
            .put("updatedAt", lastPassAt)
            .put("stale", lastPassAt == 0L || System.currentTimeMillis() - lastPassAt > 2 * Store.intervalMs)
            .put("degraded", degraded)
            .put("stoppedReason", stoppedReason ?: JSONObject.NULL)
            .put("freshCount", all.count { it.status == "ok" })
            .put("totalCells", all.size)
            .put("offeredCells", all.size)
            .put("notOfferedCount", 0)
            .put("base", JSONObject().put("version", baseVersion))
            .put("tariffs", JSONArray().also { ta ->
                Config.tariffs.forEach { t ->
                    ta.put(JSONObject().put("id", t.id).put("name", t.name).put("class", t.cls))
                }
            })
            .put("keyState", keyState)
            .put("sectors", sectorsJson())
            .put("drivers", driversJson())
            .put("zones", arr)
    }

    /** По каждому сектору и тарифу: замер диспетчера и данные водителей раздельно. */
    private fun sectorsJson(): JSONArray {
        val now = System.currentTimeMillis()
        val arr = JSONArray()
        for (sector in Sectors.all) {
            for (t in Config.tariffs) {
                val d = cells["${sector.id}:${t.id}"]?.takeIf { it.kef != null }
                val drivers = reports.summary(sector.id, t.id, now)
                if (d == null && drivers == null) continue
                arr.put(
                    JSONObject()
                        .put("id", sector.id)
                        .put("name", sector.name)
                        .put("lat", sector.centerLat)
                        .put("lon", sector.centerLon)
                        .put("tariff", t.id)
                        .put(
                            "dispatch", d?.let {
                                JSONObject()
                                    .put("kef", it.kef!!)
                                    .put("extraRub", it.extraRub ?: JSONObject.NULL)
                                    .put("measuredAt", it.measuredAt)
                                    .put("baseDrift", it.baseDrift)
                            } ?: JSONObject.NULL
                        )
                        .put(
                            "drivers", drivers?.let {
                                JSONObject()
                                    .put("kef", it.kef)
                                    .put("extraRub", it.extraRub ?: JSONObject.NULL)
                                    .put("observedAtMs", it.observedAtMs)
                                    .put("count", it.count)
                            } ?: JSONObject.NULL
                        )
                )
            }
        }
        return arr
    }

    /** Report водителя: координаты сразу превращаются в сектор и не сохраняются. */
    fun report(deviceId: String, body: JSONObject): Pair<Int, JSONObject> {
        val now = System.currentTimeMillis()
        val lat = body.optDouble("lat", Double.NaN)
        val lon = body.optDouble("lon", Double.NaN)
        val sector = Sectors.of(lat, lon) ?: return reject(400, "outside city")
        val tariff = body.optString("tariff")
        if (Config.tariffs.none { it.id == tariff }) return reject(400, "unknown tariff")
        // Report не должен приходить из сектора, далёкого от последней известной точки устройства.
        // shortcut: это только грубая защита от накрутки; подделка /api/snapshot её обходит.
        val known = devices[deviceId]
        val kLat = known?.lat
        val kLon = known?.lon
        if (known != null && kLat != null && kLon != null && now - known.locAt <= LOCATION_FRESH_MS) {
            if (distanceKm(lat, lon, kLat, kLon) > REPORT_MAX_DRIFT_KM) return reject(400, "location mismatch")
        }
        if (!body.has("observedAtMs")) return reject(400, "observedAtMs required")
        val kef = body.optDouble("kef", Double.NaN)
        val extraRub = if (body.has("extraRub") && !body.isNull("extraRub")) body.optInt("extraRub") else null
        if (now - (reportTimes["$deviceId:$tariff"] ?: 0L) < REPORT_MIN_INTERVAL_MS) return reject(429, "too often")
        val observedAtMs = body.optLong("observedAtMs", 0L)
        val added = reports.add(DriverReport(sector.id, tariff, kef, extraRub, observedAtMs, deviceId), now)
        if (!added) return reject(400, "invalid report")
        reportTimes["$deviceId:$tariff"] = now
        reportsAccepted++
        Log.info("report", "принят ${sector.id} $tariff от $deviceId")
        return 200 to JSONObject().put("accepted", true).put("sector", sector.id)
    }

    private fun reject(code: Int, msg: String): Pair<Int, JSONObject> {
        reportsRejected++
        return code to JSONObject().put("accepted", false).put("error", msg)
    }

    // --- устройства водителей ---

    fun register(body: JSONObject): JSONObject {
        val id = Crypto.randomHex(8)
        val key = Crypto.randomHex(32)
        val d = Device(
            id = id, key = key,
            installId = body.optString("installId"),
            model = body.optString("model"),
            seenAt = System.currentTimeMillis(),
        )
        devices[id] = d
        Log.info("device", "зарегистрирован ${d.model} $id")
        return JSONObject().put("deviceId", id).put("deviceKey", key)
    }

    fun authorized(id: String?, key: String?): Boolean {
        if (id == null || key == null) return false
        val d = devices[id] ?: return false
        if (d.key != key) return false
        devices[id] = d.copy(seenAt = System.currentTimeMillis())
        return true
    }

    /** Точка водителя для общей карты: только 3 знака (~100 м), без трека. */
    fun touchLocation(deviceId: String, lat: Double, lon: Double) {
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return
        val d = devices[deviceId] ?: return
        devices[deviceId] = d.copy(
            lat = Math.round(lat * 1000.0) / 1000.0,
            lon = Math.round(lon * 1000.0) / 1000.0,
            locAt = System.currentTimeMillis(),
        )
    }

    /** Водители, чьё приложение подавало признак жизни не дольше [DRIVER_TTL_MS]. */
    private fun driversJson(): JSONArray {
        val now = System.currentTimeMillis()
        val arr = JSONArray()
        devices.values
            .filter { it.lat != null && it.lon != null && now - it.locAt <= DRIVER_TTL_MS }
            .sortedBy { it.id }
            .forEach { d ->
                arr.put(
                    JSONObject()
                        .put("id", d.id)
                        .put("lat", d.lat)
                        .put("lon", d.lon)
                        .put("at", d.locAt)
                )
            }
        return arr
    }

    fun commandsFor(deviceId: String): Pair<Long, List<Cmd>> {
        val nonce = max(System.currentTimeMillis(), (nonces[deviceId] ?: 0L) + 1)
        nonces[deviceId] = nonce
        val list = commands.remove(deviceId)?.toList() ?: emptyList()
        return nonce to list
    }

    fun enqueueCommand(deviceId: String, type: String) {
        val cmd = Cmd(Crypto.randomHex(6), type, JSONObject())
        commands.computeIfAbsent(deviceId) { mutableListOf() }.add(cmd)
        Log.info("cmd", "в очередь $deviceId: $type")
    }

    private fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
            Math.sin(dLon / 2) * Math.sin(dLon / 2)
        return 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
    }

    private const val REPORT_MIN_INTERVAL_MS = 60_000L
    private const val DRIVER_TTL_MS = 3 * 60_000L
    private const val REPORT_MAX_DRIFT_KM = 5.0
    private const val LOCATION_FRESH_MS = 5 * 60_000L
}
