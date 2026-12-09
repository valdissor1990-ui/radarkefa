package ru.kefa.app

import android.content.Context
import android.content.SharedPreferences
import java.util.UUID

object Store {
    private lateinit var p: SharedPreferences

    fun init(context: Context) {
        p = context.getSharedPreferences("kefa", Context.MODE_PRIVATE)
    }

    var baseUrl: String
        get() = (p.getString("baseUrl", BuildConfig.BASE_URL) ?: BuildConfig.BASE_URL).trimEnd('/')
        set(v) = p.edit().putString("baseUrl", v.trim().trimEnd('/')).apply()

    var deviceId: String?
        get() = p.getString("deviceId", null)
        set(v) = p.edit().putString("deviceId", v).apply()

    var deviceKey: String?
        // Старые записи лежат открытым текстом: open вернёт null, отдаём как есть.
        get() = p.getString("deviceKey", null)?.let { Crypto.open(it) ?: it }
        // При сбое keystore не пишем plaintext: устройство просто перерегистрируется.
        set(v) {
            if (v == null) return
            runCatching { Crypto.seal(v) }.getOrNull()?.let { p.edit().putString("deviceKey", it).apply() }
        }

    var tariff: String
        get() = p.getString("tariff", "") ?: ""
        set(v) = p.edit().putString("tariff", v).apply()

    var lastSnapshot: String?
        get() = p.getString("lastSnapshot", null)
        set(v) = p.edit().putString("lastSnapshot", v).apply()

    var lastCommandNonce: Long
        get() = p.getLong("lastNonce", 0L)
        set(v) = p.edit().putLong("lastNonce", v).apply()

    var cookie: String
        get() = p.getString("cookie", null)?.let { Crypto.open(it) } ?: ""
        set(v) {
            if (v.isBlank()) p.edit().remove("cookie").apply()
            else runCatching { Crypto.seal(v) }.getOrNull()?.let { p.edit().putString("cookie", it).apply() }
        }

    var userId: String
        get() = p.getString("userId", "") ?: ""
        set(v) = p.edit().putString("userId", v.trim()).apply()

    /** Есть ли личный аккаунт Яндекса, пригодный для локальных замеров. */
    val localReady: Boolean get() = cookie.isNotBlank() && userId.isNotBlank()

    /** dev: живые данные через adb push в files/ — короче, чем вставлять 2 КБ cookie в поле. */
    fun importDevFiles(dir: java.io.File): Boolean {
        val c = runCatching { java.io.File(dir, "cookie.txt").readText().trim() }.getOrNull().orEmpty()
        val u = runCatching { java.io.File(dir, "userid.txt").readText().trim() }.getOrNull().orEmpty()
        if (c.isBlank() || u.isBlank()) return false
        cookie = c
        userId = u
        // Не удаляем файлы, если cookie не записалась (сбой keystore): импорт можно повторить.
        if (cookie != c) return false
        // Одноразовый импорт: после «Стереть» cookie не должна воскресать из файла.
        java.io.File(dir, "cookie.txt").delete()
        java.io.File(dir, "userid.txt").delete()
        return true
    }

    var downloadedVersion: Int
        get() = p.getInt("downloadedVersion", 0)
        set(v) = p.edit().putInt("downloadedVersion", v).apply()

    var crashPending: Boolean
        get() = p.getBoolean("crashPending", false)
        set(v) = p.edit().putBoolean("crashPending", v).apply()

    val installId: String
        get() = p.getString("installId", null) ?: UUID.randomUUID().toString().also {
            p.edit().putString("installId", it).apply()
        }

    fun resetDevice() = p.edit().remove("deviceId").remove("deviceKey").remove("lastNonce").apply()
}
