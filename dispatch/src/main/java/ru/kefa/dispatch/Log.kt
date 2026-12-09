package ru.kefa.dispatch

import android.util.Log as ALog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Кольцевой журнал в памяти: показывается на экране и уходит водителю через /api/logs. */
object Log {
    private val buf = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun add(level: String, tag: String, msg: String) {
        val line = "${fmt.format(Date())} $level $tag: ${msg.take(400)}"
        buf.addLast(line)
        while (buf.size > 500) buf.removeFirst()
        when (level) {
            "E" -> ALog.e(tag, msg)
            "W" -> ALog.w(tag, msg)
            else -> ALog.i(tag, msg)
        }
    }

    fun info(tag: String, msg: String) = add("I", tag, msg)
    fun warn(tag: String, msg: String) = add("W", tag, msg)
    fun error(tag: String, msg: String, e: Throwable? = null) =
        add("E", tag, if (e == null) msg else "$msg: ${e.message}")

    @Synchronized
    fun tail(n: Int = 300): List<String> = buf.toList().takeLast(n)
}
