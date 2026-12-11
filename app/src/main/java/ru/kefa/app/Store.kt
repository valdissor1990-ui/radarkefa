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
        normalizeActive()
    }

    /** Активный аккаунт всегда живой, если живой есть хоть один. */
    private fun normalizeActive() {
        val saved = p.getString("activeAcct", "0")
        val ready = acctIds.filter { cookieOf(it).isNotBlank() && userIdOf(it).isNotBlank() }
        val target = pickAccount(saved, acctIds, ready)
        if (target != saved) p.edit().putString("activeAcct", target).apply()
    }

    /** Живой сохранённый → первый живой → сохранённый → первый. */
    internal fun pickAccount(saved: String?, ids: List<String>, ready: Collection<String>): String {
        if (ids.isEmpty()) return "0"
        return saved?.takeIf { it in ready }
            ?: ids.firstOrNull { it in ready }
            ?: saved?.takeIf { it in ids }
            ?: ids.first()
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
            val plain = Crypto.open(raw)
            val key = plain ?: raw
            // Битый ключ валит HMAC и цикл синхронизации: считаем отсутствующим, зарегистрируемся заново.
            if (!isDeviceKey(key)) return null
            if (plain == null) {
                runCatching { Crypto.seal(key) }.getOrNull()?.let { p.edit().putString("deviceKey", it).apply() }
            }
            return key
        }
        set(v) {
            if (v == null || !isDeviceKey(v)) return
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

    /** id аккаунтов через запятую; "0" — пара cookie/userId из старых версий. */
    private val acctIds: List<String>
        get() = (p.getString("acctIds", "0") ?: "0")
            .split(',').filter { it.isNotBlank() }.distinct().ifEmpty { listOf("0") }

    private fun key(id: String, name: String) = if (id == "0") name else "$name$id"

    var activeAcct: String
        get() = p.getString("activeAcct", "0")?.takeIf { it in acctIds } ?: acctIds.first()
        set(v) = if (v in acctIds) p.edit().putString("activeAcct", v).apply() else Unit

    private fun cookieOf(id: String): String =
        p.getString(key(id, "cookie"), null)?.let { Crypto.open(it) } ?: ""

    private fun userIdOf(id: String): String {
        val raw = p.getString(key(id, "userId"), null) ?: return ""
        Crypto.open(raw)?.let { return it }
        // Старые установки: id лежал открытым текстом.
        if (Cookies.isUserId(raw)) {
            runCatching { Crypto.seal(raw) }.getOrNull()
                ?.let { p.edit().putString(key(id, "userId"), it).apply() }
            return raw
        }
        return ""
    }

    private fun writeCookie(id: String, v: String): Boolean {
        val sealed = runCatching { Crypto.seal(v) }.getOrNull() ?: return false
        p.edit().putString(key(id, "cookie"), sealed).apply()
        return true
    }

    private fun writeUserId(id: String, v: String): Boolean {
        val sealed = runCatching { Crypto.seal(v) }.getOrNull() ?: return false
        p.edit().putString(key(id, "userId"), sealed).apply()
        return true
    }

    var cookie: String
        get() = cookieOf(activeAcct)
        set(v) {
            if (v.isBlank()) {
                p.edit().remove(key(activeAcct, "cookie")).apply()
                return
            }
            // При сбое keystore старую пару не оставляем: иначе повторится чужой аккаунт.
            if (!writeCookie(activeAcct, v)) p.edit().remove(key(activeAcct, "cookie")).apply()
        }

    var userId: String
        get() = userIdOf(activeAcct)
        set(v) {
            val id = v.trim()
            if (id.isEmpty()) {
                p.edit().remove(key(activeAcct, "userId")).apply()
                return
            }
            if (!writeUserId(activeAcct, id)) p.edit().remove(key(activeAcct, "userId")).apply()
        }

    data class Account(val id: String, val userId: String, val active: Boolean)

    fun accounts(): List<Account> {
        val act = activeAcct
        return acctIds.mapNotNull { id ->
            val u = userIdOf(id)
            if (u.isBlank()) null else Account(id, u, id == act)
        }
    }

    /** Добавить аккаунт или обновить cookie существующего; новый становится активным. */
    fun addAccount(cookie: String, userId: String): String? {
        val c = cookie.trim()
        val u = userId.trim()
        if (c.isEmpty() || !Cookies.isUserId(u)) return null
        val known = accounts().firstOrNull { it.userId == u }
        val fresh = known == null
        val id = known?.id ?: run {
            val next = (acctIds.mapNotNull { it.toIntOrNull() }.maxOrNull() ?: 0) + 1
            p.edit().putString("acctIds", (acctIds + "$next").joinToString(",")).apply()
            "$next"
        }
        if (!writeCookie(id, c) || !writeUserId(id, u)) {
            p.edit().remove(key(id, "cookie")).remove(key(id, "userId")).apply()
            // Неудачную новую запись не оставляем в списке.
            if (fresh) p.edit().putString("acctIds", (acctIds - id).joinToString(",")).apply()
            return null
        }
        activeAcct = id
        sessionState = "none"
        return id
    }

    /** Следующий готовый аккаунт для повтора после 401/429. */
    fun nextAccount(): Boolean {
        val ids = acctIds
        val from = ids.indexOf(activeAcct)
        for (k in 1 until ids.size) {
            val id = ids[(from + k) % ids.size]
            if (id == activeAcct) continue
            if (cookieOf(id).isNotBlank() && userIdOf(id).isNotBlank()) {
                p.edit().putString("activeAcct", id).apply()
                sessionState = "none"
                Log.info("auth", "замер переключён на аккаунт $id")
                return true
            }
        }
        return false
    }

    fun switchAccount(id: String) {
        if (id !in acctIds) return
        p.edit().putString("activeAcct", id).apply()
        sessionState = "none"
    }

    fun removeAccount(id: String) {
        p.edit().remove(key(id, "cookie")).remove(key(id, "userId")).apply()
        p.edit().putString("acctIds", (acctIds - id).joinToString(",")).apply()
        normalizeActive()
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

    /** Фоновая работа: замеры, уведомление, сигнал. Выключается пользователем. */
    var bgEnabled: Boolean
        get() = p.getBoolean("bgEnabled", true)
        set(v) = p.edit().putBoolean("bgEnabled", v).apply()

    /** Время последнего успешного фонового замера. */
    var bgLastAt: Long
        get() = p.getLong("bgLastAt", 0L)
        set(v) = p.edit().putLong("bgLastAt", v).apply()

    /** Строка для виджета: последнее показание и время. */
    var widgetLine: String
        get() = p.getString("widgetLine", "нет данных") ?: "нет данных"
        set(v) = p.edit().putString("widgetLine", v).apply()

    /** Момент показания для виджета: возраст считается при отрисовке. */
    var widgetAt: Long
        get() = p.getLong("widgetAt", 0L)
        set(v) = p.edit().putLong("widgetAt", v).apply()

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

    val installId: String by lazy {
        p.getString("installId", null) ?: UUID.randomUUID().toString().also {
            p.edit().putString("installId", it).apply()
        }
    }

    fun resetDevice() {
        memKey = null
        p.edit().remove("deviceId").remove("deviceKey").remove("lastNonce").apply()
    }
}

/** Ключ подписи устройства: ровно 64 hex-символа. */
internal fun isDeviceKey(v: String): Boolean =
    v.length == 64 && v.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }

