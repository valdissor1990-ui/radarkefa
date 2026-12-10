package ru.kefa.app

import android.content.Context
import android.content.SharedPreferences
import java.util.UUID

object Store {
    private lateinit var p: SharedPreferences

    // Ключ в памяти на процесс: если keystore не смог зашифровать, регистрация не разваливается.
    private var memKey: String? = null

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
        get() {
            memKey?.let { return it }
            val raw = p.getString("deviceKey", null) ?: return null
            Crypto.open(raw)?.let { return it }
            // Старые установки: ключ лежал открытым текстом (64 hex). Шифруем один раз.
            if (raw.length == 64 && raw.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
                runCatching { Crypto.seal(raw) }.getOrNull()?.let { p.edit().putString("deviceKey", it).apply() }
                return raw
            }
            return null
        }
        set(v) {
            if (v == null) return
            memKey = v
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
            if (v.isBlank()) {
                p.edit().remove("cookie").apply()
                return
            }
            // При сбое keystore старую пару не оставляем: иначе повторится чужой аккаунт.
            val sealed = runCatching { Crypto.seal(v) }.getOrNull()
            if (sealed == null) p.edit().remove("cookie").apply()
            else p.edit().putString("cookie", sealed).apply()
        }

    var userId: String
        get() {
            val raw = p.getString("userId", null) ?: return ""
            Crypto.open(raw)?.let { return it }
            // Старые установки: id лежал открытым текстом.
            if (Cookies.isUserId(raw)) {
                runCatching { Crypto.seal(raw) }.getOrNull()?.let { p.edit().putString("userId", it).apply() }
                return raw
            }
            return ""
        }
        set(v) {
            val id = v.trim()
            if (id.isEmpty()) {
                p.edit().remove("userId").apply()
                return
            }
            val sealed = runCatching { Crypto.seal(id) }.getOrNull()
            if (sealed == null) p.edit().remove("userId").apply()
            else p.edit().putString("userId", sealed).apply()
        }

    /** Есть ли личный аккаунт Яндекса, пригодный для локальных замеров. */
    val localReady: Boolean get() = cookie.isNotBlank() && userId.isNotBlank()

    var lastReportAt: Long
        get() = p.getLong("lastReportAt", 0L)
        set(v) = p.edit().putLong("lastReportAt", v).apply()

    var lastReportSector: String?
        get() = p.getString("lastReportSector", null)
        set(v) = p.edit().putString("lastReportSector", v).apply()

    var lastLogLine: String?
        get() = p.getString("lastLogLine", null)
        set(v) = p.edit().putString("lastLogLine", v).apply()

    /** ok / auth / limit / error / none — последний ответ Яндекса. */
    var sessionState: String
        get() = p.getString("sessionState", "none") ?: "none"
        set(v) = p.edit().putString("sessionState", v).apply()

    var sessionAt: Long
        get() = p.getLong("sessionAt", 0L)
        set(v) = p.edit().putLong("sessionAt", v).apply()

    /** Плавающее окно кэфа через спецвозможности. Переживает перезапуск приложения. */
    /** Плавающий кэф включён по умолчанию; выключить можно в настройках. */
    var overlayEnabled: Boolean
        get() = p.getBoolean("overlayEnabled", true)
        set(v) = p.edit().putBoolean("overlayEnabled", v).apply()

    /** Какие тарифы показывать в окне: "econom", "comfort" или оба через запятую. */
    var overlayTariffs: String
        get() = p.getString("overlayTariffs", "econom,comfort") ?: "econom,comfort"
        set(v) = p.edit().putString("overlayTariffs", v).apply()

    fun overlayWants(id: String): Boolean =
        overlayTariffs.split(',').any { it.trim() == id }

    /** Размер текста в окне, sp. */
    var overlayTextSize: Float
        get() = p.getFloat("overlayTextSize", 16f)
        set(v) = p.edit().putFloat("overlayTextSize", v.coerceIn(11f, 28f)).apply()

    /** Прозрачность окна, проценты. */
    var overlayAlpha: Int
        get() = p.getInt("overlayAlpha", 90)
        set(v) = p.edit().putInt("overlayAlpha", v.coerceIn(30, 100)).apply()

    /** Цвет свежего показания. */
    var overlayColor: Int
        get() = p.getInt("overlayColor", 0xFF7ED99A.toInt())
        set(v) = p.edit().putInt("overlayColor", v).apply()

    var signalEnabled: Boolean
        get() = p.getBoolean("signalEnabled", false)
        set(v) = p.edit().putBoolean("signalEnabled", v).apply()

    /** Порог надбавки в рублях; 0 — не проверять. */
    var signalRub: Int
        get() = p.getInt("signalRub", 30)
        set(v) = p.edit().putInt("signalRub", v.coerceIn(0, 999)).apply()

    /** Порог множителя; 0 — не проверять. */
    var signalK: Float
        get() = p.getFloat("signalK", 1.5f)
        set(v) = p.edit().putFloat("signalK", v.coerceIn(0f, 9f)).apply()

    var signalTariff: String
        get() = p.getString("signalTariff", "econom") ?: "econom"
        set(v) = p.edit().putString("signalTariff", v).apply()

    var signalSound: Boolean
        get() = p.getBoolean("signalSound", true)
        set(v) = p.edit().putBoolean("signalSound", v).apply()

    var signalVibrate: Boolean
        get() = p.getBoolean("signalVibrate", true)
        set(v) = p.edit().putBoolean("signalVibrate", v).apply()

    var signalVolume: Int
        get() = p.getInt("signalVolume", 80)
        set(v) = p.edit().putInt("signalVolume", v.coerceIn(1, 100)).apply()

    /** Строка для виджета: последнее показание и время. */
    var widgetLine: String
        get() = p.getString("widgetLine", "нет данных") ?: "нет данных"
        set(v) = p.edit().putString("widgetLine", v).apply()

    var widgetNote: String
        get() = p.getString("widgetNote", "") ?: ""
        set(v) = p.edit().putString("widgetNote", v).apply()

    var overlayX: Int
        get() = p.getInt("overlayX", 40)
        set(v) = p.edit().putInt("overlayX", v).apply()

    var overlayY: Int
        get() = p.getInt("overlayY", 220)
        set(v) = p.edit().putInt("overlayY", v).apply()

    /** Пользователь нажал «Закрыть полностью»: системные компоненты не должны подниматься заново. */
    var quit: Boolean
        get() = p.getBoolean("quit", false)
        set(v) = p.edit().putBoolean("quit", v).apply()

    /** dev: живые данные через adb push в files/ — короче, чем вставлять 2 КБ cookie в поле. */
    fun importDevFiles(dir: java.io.File): Boolean {
        val c = runCatching { java.io.File(dir, "cookie.txt").readText().trim() }.getOrNull().orEmpty()
        val u = runCatching { java.io.File(dir, "userid.txt").readText().trim() }.getOrNull().orEmpty()
        if (c.isBlank() || u.isBlank()) return false
        cookie = c
        // Не пишем userId, если cookie не сохранилась: иначе останется чужая пара.
        if (cookie != c) return false
        userId = u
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

    fun resetDevice() {
        memKey = null
        p.edit().remove("deviceId").remove("deviceKey").remove("lastNonce").apply()
    }
}
