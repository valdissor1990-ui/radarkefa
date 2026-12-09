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
        get() = p.getString("deviceKey", null)
        set(v) = p.edit().putString("deviceKey", v).apply()

    var tariff: String
        get() = p.getString("tariff", "") ?: ""
        set(v) = p.edit().putString("tariff", v).apply()

    var lastSnapshot: String?
        get() = p.getString("lastSnapshot", null)
        set(v) = p.edit().putString("lastSnapshot", v).apply()

    var lastCommandNonce: Long
        get() = p.getLong("lastNonce", 0L)
        set(v) = p.edit().putLong("lastNonce", v).apply()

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
