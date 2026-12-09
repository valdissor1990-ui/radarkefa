package ru.kefa.core

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

class ApiError(message: String, val code: Int = 0) : Exception(message)

data class Rates(
    val perKm: Double?,
    val perMin: Double?,
    val min: Double?,
    val price: Int?,
    val demand: String?,
    val value: Double?,
    val distanceKm: Double?,
    val timeMin: Double?,
)

/** Клиент Яндекс.Такси для служебного аккаунта. Cookie приходит из настроек диспетчера. */
object Yandex {
    private val json = "application/json; charset=utf-8".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    private data class Csrf(val sk: String, val at: Long)

    // Разные аккаунты (диспетчер и водитель) не должны перезаписывать токен друг друга.
    private val csrfCache = java.util.concurrent.ConcurrentHashMap<String, Csrf>()

    @Synchronized
    fun csrf(cookie: String): String {
        val now = System.currentTimeMillis()
        csrfCache[cookie]?.let { if (now - it.at < 50 * 60_000) return it.sk }
        val req = Request.Builder()
            .url("${Config.API}/csrf_token")
            .post("{}".toRequestBody(json))
            .header("cookie", cookie)
            .header("user-agent", Config.UA)
            .header("content-type", "application/json")
            .header("x-requested-with", "XMLHttpRequest")
            .build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw ApiError("csrf ${r.code}", r.code)
            val sk = JSONObject(text).optString("sk")
            if (sk.isBlank()) throw ApiError("csrf empty", 0)
            csrfCache[cookie] = Csrf(sk, now)
            return sk
        }
    }

    fun invalidate(cookie: String) {
        csrfCache.remove(cookie)
    }

    fun routestats(cookie: String, userId: String, lat: Double, lon: Double): Map<String, Rates> {
        val sk = csrf(cookie)
        val (destLat, destLon) = Config.destPoint(lat, lon)
        val reqs = org.json.JSONArray()
        for (t in Config.tariffs) {
            reqs.put(JSONObject().put("class", t.cls).put("requirements", JSONObject().put("coupon", "")))
        }
        val body = JSONObject()
            .put("route", org.json.JSONArray().put(org.json.JSONArray().put(lon).put(lat))
                .put(org.json.JSONArray().put(destLon).put(destLat)))
            .put("selected_class", "")
            .put("format_currency", true)
            .put("requirements", JSONObject().put("coupon", ""))
            .put("payment", JSONObject().put("type", "cash"))
            .put("id", userId)
            .put("summary_version", 2)
            .put("is_lightweight", false)
            .put("supports_paid_options", true)
            .put("tariff_requirements", reqs)
            .put("use_toll_roads", false)
            .put("supported_markup", "tml-0.1")
            .put("extended_description", true)
            .toString()

        val req = Request.Builder()
            .url("${Config.API}/3.0/routestats")
            .post(body.toRequestBody(json))
            .header("content-type", "application/json")
            .header("x-requested-with", "XMLHttpRequest")
            .header("x-taxi", "${Config.UA} turboapp_taxi")
            .header("x-yataxi-userid", userId)
            .header("x-csrf-token", sk)
            .header("x-request-id", UUID.randomUUID().toString())
            .header("cookie", cookie)
            .header("user-agent", Config.UA)
            .header("accept-language", "ru")
            .build()

        return http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (r.code == 401 || r.code == 403) {
                invalidate(cookie)
                throw ApiError("auth ${r.code}", r.code)
            }
            if (r.code == 429) {
                // Токен мог протухнуть одновременно с лимитом: в следующий раз возьмём свежий.
                invalidate(cookie)
                throw ApiError("429", 429)
            }
            if (text.trimStart().startsWith("<")) throw ApiError("captcha", 0)
            if (!r.isSuccessful) throw ApiError("routestats ${r.code}", r.code)
            val root = JSONObject(text)
            val dist = num(root.opt("distance"), false)
            val time = num(root.opt("time"), true)
            val out = LinkedHashMap<String, Rates>()
            val levels = root.optJSONArray("service_levels") ?: org.json.JSONArray()
            for (i in 0 until levels.length()) {
                val sl = levels.optJSONObject(i) ?: continue
                val cls = sl.optString("class")
                val t = Config.tariffs.firstOrNull { it.cls == cls } ?: continue
                val r = ratesOf(sl, dist, time)
                if ((r.perKm ?: 0.0) <= 0.0 || (r.perMin ?: 0.0) <= 0.0) continue
                out[t.id] = r
            }
            if (out.isEmpty()) throw ApiError("no tariffs", 0)
            out
        }
    }

    private fun ratesOf(sl: JSONObject, dist: Double?, time: Double?): Rates {
        val details = sl.optJSONArray("details_tariff") ?: org.json.JSONArray()
        var kmComment: String? = null
        var minComment: String? = null
        var priceComment: String? = null
        for (i in 0 until details.length()) {
            val d = details.optJSONObject(i) ?: continue
            val v = d.optString("value")
            when (d.optString("type")) {
                "comment" -> when {
                    v.contains("/км") -> kmComment = v
                    v.contains("/мин") -> minComment = v
                }
                "price" -> priceComment = v
            }
        }
        val finalPrice = sl.optJSONObject("prices")
            ?.optJSONObject("raw")
            ?.optInt("final_price", 0)
            ?.takeIf { it > 0 }
        return Rates(
            perKm = RatesMath.parseRate(kmComment),
            perMin = RatesMath.parseRate(minComment),
            min = RatesMath.parseRate(priceComment),
            price = finalPrice ?: RatesMath.parseRate(sl.optString("price"))?.toInt(),
            demand = sl.optJSONObject("paid_options")
                ?.optJSONObject("alert_properties")
                ?.optString("label")
                ?.takeIf { it.isNotBlank() },
            value = sl.optJSONObject("paid_options")?.optDouble("value")?.takeIf { !it.isNaN() },
            distanceKm = dist,
            timeMin = time,
        )
    }

    private fun num(v: Any?, perMinute: Boolean): Double? = RatesMath.parseNum(v, perMinute)
}
