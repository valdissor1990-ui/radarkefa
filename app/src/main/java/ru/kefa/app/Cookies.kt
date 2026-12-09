package ru.kefa.app

/** Чистые операции над cookie и id сессии: без WebView, чтобы покрыть тестами. */
object Cookies {
    private val uidRegex = Regex("\"userId\"\\s*:\\s*\"([0-9a-fA-F]{32})\"")
    private val uidEscapedRegex = Regex("\\\\\"userId\\\\\"\\s*:\\s*\\\\\"([0-9a-fA-F]{32})\\\\\"")
    private val uidPlain = Regex("^[0-9a-fA-F]{32}$")

    /** Склеивает cookie из разных доменов: имя встречается один раз, первый источник главнее. */
    fun merge(parts: List<String?>): String {
        val seen = LinkedHashMap<String, String>()
        for (part in parts) {
            for (raw in part.orEmpty().split(';')) {
                val kv = raw.trim()
                val eq = kv.indexOf('=')
                if (eq <= 0) continue
                val name = kv.substring(0, eq).trim()
                if (name.isEmpty() || name in seen) continue
                seen[name] = kv.substring(eq + 1)
            }
        }
        return seen.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun names(cookie: String): List<String> = cookie.split(';').mapNotNull { raw ->
        val eq = raw.indexOf('=')
        if (eq <= 0) null else raw.substring(0, eq).trim().takeIf { it.isNotEmpty() }
    }

    /** Ключевая проверка этапа 6: httpOnly Session_id с непустым значением должен попасть в извлечённую строку. */
    fun hasSession(cookie: String): Boolean = cookie.split(';').any { raw ->
        val eq = raw.indexOf('=')
        eq > 0 && raw.substring(0, eq).trim() == "Session_id" && raw.substring(eq + 1).isNotBlank()
    }

    fun isUserId(s: String?): Boolean = s != null && uidPlain.matches(s)

    /** userId из JSON IndexedDB/Redux или из строки, где JSON завёрнут в строку. */
    fun userIdFrom(json: String): String? {
        val m = uidRegex.find(json) ?: uidEscapedRegex.find(json) ?: return null
        return m.groupValues[1].lowercase()
    }
}
