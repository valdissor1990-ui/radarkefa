package ru.kefa.app

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Кольцевой лог: 2 файла по 1 МБ, без координат и cookie. */
object Log {
    private const val MAX = 1_000_000
    private lateinit var dir: File
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    @Volatile private var ready = false
    private val lock = Any()

    fun init(context: Context) {
        dir = File(context.filesDir, "logs").apply { mkdirs() }
        ready = true
        write("INFO", "app", "start v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    }

    fun info(tag: String, msg: String) = write("INFO", tag, msg)
    fun warn(tag: String, msg: String) = write("WARN", tag, msg)
    fun error(tag: String, msg: String, e: Throwable? = null) =
        write("ERROR", tag, msg + (e?.let { ": ${it.javaClass.simpleName}: ${it.message}" } ?: ""))

    fun crash(e: Throwable) {
        write("FATAL", "crash", e.stackTraceToString().take(8000))
        Store.crashPending = true
    }

    private fun write(level: String, tag: String, msg: String) {
        if (!ready) return
        synchronized(lock) {
            // SimpleDateFormat не потокобезопасен: форматируем под тем же lock, что и запись.
            val line = "${fmt.format(Date())} $level/$tag: ${msg.replace('\n', ' ')}\n"
            runCatching {
                val f = File(dir, "app.log")
                if (f.length() > MAX) {
                    val old = File(dir, "app.1.log")
                    old.delete()
                    f.renameTo(old)
                }
                f.appendText(line)
            }
        }
    }

    fun tail(maxLines: Int = 300): List<String> {
        val out = mutableListOf<String>()
        for (name in listOf("app.1.log", "app.log")) {
            val f = File(dir, name)
            if (f.exists()) out += runCatching { f.readLines().takeLast(maxLines) }.getOrDefault(emptyList())
        }
        return out.takeLast(maxLines)
    }

    fun pendingPayload(): List<String> = tail(400).map(::sanitize)

    private val secret = Regex("""(?i)\b(session_id|sessionid2|yandexuid|authorization|cookie|x-device-key)\s*[=:]\s*[^;\s]+""")
    private val hex64 = Regex("""\b[0-9a-fA-F]{64}\b""")
    private val coord = Regex("""-?\d{1,2}\.\d{4,}""")

    /** Убирает из журнала cookie, токены, HMAC и точные координаты перед отправкой. */
    fun sanitize(line: String): String =
        secret.replace(line, "$1=<hidden>")
            .replace(hex64, "<hex>")
            .replace(coord, "<coord>")

    fun sizeBytes(): Long = runCatching { File(dir, "app.log").length() }.getOrDefault(0)
}
