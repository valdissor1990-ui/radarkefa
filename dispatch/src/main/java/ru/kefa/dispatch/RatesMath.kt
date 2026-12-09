package ru.kefa.dispatch

import java.util.Locale
import kotlin.math.max

/** Чистая математика кэфа и надбавки: без Android, покрыта JVM-тестами. */
object RatesMath {
    /** "включено 1 км, далее 13 $SIGN$$CURRENCY$/км" -> 13.0 */
    fun parseRate(text: String?): Double? {
        val m = Regex("""(\d+(?:[.,]\d+)?)\s*\$""").find(text ?: "") ?: return null
        return m.groupValues[1].replace(",", ".").toDoubleOrNull()
    }

    /** "5,2 км" / "13 мин" / "45 с" -> число в км или минутах. */
    fun parseNum(v: Any?, perMinute: Boolean): Double? {
        if (v == null || v == org.json.JSONObject.NULL) return null
        if (v is Number) return v.toDouble()
        val raw = v.toString().lowercase(Locale.US).replace(",", ".")
        val value = Regex("""\d+(?:\.\d+)?""").find(raw)?.value?.toDoubleOrNull() ?: return null
        return when {
            raw.contains("км") || raw.contains("km") -> value
            Regex("""(^|\s)м($|\s)""").containsMatchIn(raw) || raw.contains("метр") -> value / 1000.0
            perMinute && (Regex("""(^|\s)с($|\s)""").containsMatchIn(raw) || raw.contains("сек")) -> value / 60.0
            else -> value
        }
    }

    fun round2(v: Double): Double = Math.round(v * 100.0) / 100.0

    fun kef(perKm: Double, basePerKm: Double): Double = round2(perKm / basePerKm)

    /** Среднее типичного прироста и минималки, как в эталонном сервере. null — данных нет. */
    fun extraRub(perKm: Double, perMin: Double, basePerKm: Double, basePerMin: Double, minRate: Double?, k: Double, distKm: Double?, mins: Double?): Int? {
        val typical = if (distKm != null && mins != null && distKm > 0 && mins > 0) {
            (perKm - basePerKm) * distKm + (perMin - basePerMin) * mins
        } else null
        val minPart = minRate?.let { it * (k - 1) }
        val parts = listOfNotNull(typical, minPart)
        if (parts.isEmpty()) return null
        return max(0, Math.round(parts.sum() / parts.size).toInt())
    }

    fun baseDrift(k: Double, kMin: Double): Boolean = k < 0.9 || kMin < 0.9
}
