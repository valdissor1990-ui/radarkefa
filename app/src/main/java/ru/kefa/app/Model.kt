package ru.kefa.app

import org.json.JSONObject
import ru.kefa.core.model.Source

data class Cell(
    val id: String,
    val name: String,
    val tariff: String,
    val tariffName: String,
    val cellId: String,
    val status: String,
    val kef: Double?,
    val extraRub: Int?,
    val baseDrift: Boolean,
    val perKm: Double?,
    val perMin: Double?,
    val ageSec: Long?,
    val baseVersion: String?,
    val lastError: String?,
    val source: Source = Source.DISPATCH,
    val observedAtMs: Long? = null,
    /** Диапазон рублей при расхождении источников; null — одна цифра. */
    val lowRub: Int? = null,
    val highRub: Int? = null,
    /** Короткая пометка: «локально», «диспетчер», «расхождение». */
    val mergeNote: String? = null,
)

data class Sector(val dir: String, val bearing: Int, val distanceKm: Double, val cells: List<Cell>)

/** Одно показание источника по сектору и тарифу. */
data class Reading(
    val kef: Double,
    val extraRub: Int?,
    val atMs: Long,
    val count: Int = 1,
    val baseDrift: Boolean = false,
)

/** Серверный блок сектора: замер диспетчера и данные водителей раздельно. */
data class SectorCell(
    val id: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val tariff: String,
    val dispatch: Reading?,
    val drivers: Reading?,
)

/** Ответ /api/at: замер в точке водителя и 4 луча по 1 км. */
data class Nearby(
    val probe: String?,
    val radiusKm: Double,
    val here: List<Cell>,
    val ring: List<Sector>,
    val pending: Int,
    val degraded: Boolean,
) {
    fun cellsFor(t: String): List<Cell> = if (t.isBlank()) here else here.filter { it.tariff == t }
    fun sectorFor(t: String, s: Sector): List<Cell> = if (t.isBlank()) s.cells else s.cells.filter { it.tariff == t }
}

data class Snapshot(
    val updatedAt: String?,
    val stale: Boolean,
    val degraded: Boolean,
    val stoppedReason: String?,
    val freshCount: Int,
    val totalCells: Int,
    val offeredCells: Int,
    val notOfferedCount: Int,
    val cells: List<Cell>,
    val sectors: List<SectorCell> = emptyList(),
    val drivers: List<DriverPin> = emptyList(),
) {
    fun forTariff(t: String): List<Cell> = if (t.isBlank()) cells else cells.filter { it.tariff == t }
}

/** Другой водитель на общей карте: координаты уже округлены сервером до 3 знаков. */
data class DriverPin(val id: String, val lat: Double, val lon: Double, val at: Long)

data class OtaManifest(
    val versionCode: Int,
    val versionName: String,
    val url: String,
    val sha256: String,
    val size: Long,
    val notes: String,
    val mandatory: Boolean,
)

data class Command(val id: String, val type: String, val args: JSONObject?)

object Parse {
    private fun d(o: JSONObject, k: String): Double? =
        if (o.has(k) && !o.isNull(k)) o.optDouble(k).takeIf { !it.isNaN() } else null

    private fun l(o: JSONObject, k: String): Long? =
        if (o.has(k) && !o.isNull(k)) o.optLong(k) else null

    private fun s(o: JSONObject, k: String): String? =
        if (o.has(k) && !o.isNull(k)) o.optString(k).ifBlank { null } else null

    fun cell(z: JSONObject): Cell {
        val id = z.optString("id")
        val tariff = z.optString("tariff", "econom")
        return Cell(
            id = id,
            name = z.optString("name", id),
            tariff = tariff,
            tariffName = z.optString("tariffName", tariff),
            cellId = z.optString("cellId", "$id:$tariff"),
            status = z.optString("status", "no_data"),
            kef = d(z, "kef"),
            extraRub = l(z, "extraRub")?.toInt(),
            baseDrift = z.optBoolean("baseDrift", false),
            perKm = d(z, "perKm"),
            perMin = d(z, "perMin"),
            ageSec = l(z, "ageSec"),
            baseVersion = s(z, "baseVersion"),
            lastError = s(z, "lastError"),
            source = if (z.optString("source", "dispatch").equals("local", ignoreCase = true)) Source.LOCAL else Source.DISPATCH,
            observedAtMs = (l(z, "observedAtMs") ?: l(z, "measuredAt"))?.takeIf { it > 0 },
        )
    }

    fun nearby(raw: String): Nearby? = runCatching {
        val o = JSONObject(raw)
        val here = o.optJSONArray("here") ?: return null
        val ring = o.optJSONArray("ring") ?: return null
        fun cellsOf(a: org.json.JSONArray?): List<Cell> =
            (0 until (a?.length() ?: 0)).map { cell(a!!.getJSONObject(it)) }
        Nearby(
            probe = s(o, "probe"),
            radiusKm = o.optDouble("radiusKm", 1.0),
            here = cellsOf(here),
            ring = (0 until ring.length()).map { i ->
                val r = ring.getJSONObject(i)
                Sector(
                    dir = r.optString("dir"),
                    bearing = r.optInt("bearing"),
                    distanceKm = r.optDouble("distanceKm", 1.0),
                    cells = cellsOf(r.optJSONArray("cells")),
                )
            },
            pending = o.optInt("pending"),
            degraded = o.optBoolean("degraded", false),
        )
    }.getOrNull()

    fun snapshot(raw: String): Snapshot {
        val o = JSONObject(raw)
        val arr = o.optJSONArray("zones") ?: o.optJSONArray("cells") ?: return Snapshot(
            null, true, true, "empty response", 0, 0, 0, 0, emptyList()
        )
        val cells = (0 until arr.length()).map { i -> cell(arr.getJSONObject(i)) }
        return Snapshot(
            updatedAt = s(o, "updatedAt"),
            stale = o.optBoolean("stale", true),
            degraded = o.optBoolean("degraded", false),
            stoppedReason = s(o, "stoppedReason"),
            freshCount = o.optInt("freshCount"),
            totalCells = o.optInt("totalCells", cells.size),
            offeredCells = o.optInt("offeredCells", cells.size),
            notOfferedCount = o.optInt("notOfferedCount"),
            cells = cells,
            sectors = sectors(o),
            drivers = drivers(o),
        )
    }

    private fun drivers(root: JSONObject): List<DriverPin> {
        val arr = root.optJSONArray("drivers") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").ifBlank { return@mapNotNull null }
            val lat = d(o, "lat") ?: return@mapNotNull null
            val lon = d(o, "lon") ?: return@mapNotNull null
            DriverPin(id, lat, lon, l(o, "at") ?: 0L)
        }
    }

    private fun reading(o: JSONObject?): Reading? {
        if (o == null || o.isNull("kef")) return null
        val kef = d(o, "kef") ?: return null
        val at = l(o, "measuredAt") ?: l(o, "observedAtMs") ?: return null
        return Reading(kef, l(o, "extraRub")?.toInt(), at, o.optInt("count", 1), o.optBoolean("baseDrift", false))
    }

    fun sectors(root: JSONObject): List<SectorCell> {
        val arr = root.optJSONArray("sectors") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").ifBlank { return@mapNotNull null }
            val tariff = o.optString("tariff").ifBlank { return@mapNotNull null }
            val lat = d(o, "lat") ?: return@mapNotNull null
            val lon = d(o, "lon") ?: return@mapNotNull null
            SectorCell(
                id = id,
                name = o.optString("name", id),
                lat = lat,
                lon = lon,
                tariff = tariff,
                dispatch = reading(o.optJSONObject("dispatch")),
                drivers = reading(o.optJSONObject("drivers")),
            )
        }
    }

    fun githubRelease(raw: String): OtaManifest? = runCatching {
        val o = JSONObject(raw)
        val code = Regex("""(\d+)$""").find(o.optString("tag_name"))?.groupValues?.get(1)?.toIntOrNull()
        if (code == null || code <= 0) return null
        val assets = o.optJSONArray("assets") ?: return null
        var url: String? = null
        var sha = ""
        var size = 0L
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            if (!a.optString("name").endsWith(".apk", ignoreCase = true)) continue
            url = a.optString("browser_download_url").ifBlank { null } ?: continue
            size = a.optLong("size")
            sha = a.optString("digest").removePrefix("sha256:").lowercase()
            break
        }
        if (url.isNullOrBlank()) return null
        OtaManifest(
            versionCode = code,
            versionName = "1.0.$code",
            url = url,
            sha256 = if (sha.length == 64) sha else "",
            size = size,
            notes = o.optString("body"),
            mandatory = false,
        )
    }.getOrNull()

    fun commands(raw: String): Pair<Long, List<Command>> {
        val o = JSONObject(raw)
        val nonce = o.optLong("nonce")
        val arr = o.optJSONArray("commands") ?: return nonce to emptyList()
        val list = (0 until arr.length()).map { i ->
            val c = arr.getJSONObject(i)
            Command(c.optString("id"), c.optString("type"), c.optJSONObject("args"))
        }
        return nonce to list
    }
}
