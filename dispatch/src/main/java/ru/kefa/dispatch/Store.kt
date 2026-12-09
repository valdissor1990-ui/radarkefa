package ru.kefa.dispatch

import android.content.Context
import android.content.SharedPreferences

/** Настройки диспетчера. Cookie хранится только в зашифрованном виде. */
object Store {
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        if (!::sp.isInitialized) sp = ctx.getSharedPreferences("dispatch", Context.MODE_PRIVATE)
    }

    var cookie: String
        get() = sp.getString("cookie", null)?.let { Crypto.open(it) } ?: ""
        set(v) {
            if (v.isBlank()) sp.edit().remove("cookie").apply()
            else sp.edit().putString("cookie", Crypto.seal(v)).apply()
        }

    var userId: String
        get() = sp.getString("userId", "") ?: ""
        set(v) = sp.edit().putString("userId", v.trim()).apply()

    var intervalMs: Int
        get() = sp.getInt("intervalMs", 60_000)
        set(v) = sp.edit().putInt("intervalMs", v.coerceIn(30_000, 300_000)).apply()

    var port: Int
        get() = sp.getInt("port", 18081)
        set(v) = sp.edit().putInt("port", v.coerceIn(1024, 65535)).apply()

    var running: Boolean
        get() = sp.getBoolean("running", false)
        set(v) = sp.edit().putBoolean("running", v).apply()

    val configured: Boolean get() = cookie.isNotBlank() && userId.isNotBlank()
}
