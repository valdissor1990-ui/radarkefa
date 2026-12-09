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
        val line = "${fmt.format(Date())} $level/$tag: ${msg.replace('\n', ' ')}\n"
        synchronized(lock) {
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

    fun pendingPayload(): List<String> = tail(400)

    fun sizeBytes(): Long = runCatching { File(dir, "app.log").length() }.getOrDefault(0)
}
