package ru.kefa.dispatch

import java.io.File

/** Файловый журнал водителей: <deviceId>.log с ротацией на 2 МБ. */
object Logs {
    private const val MAX_BYTES = 2 * 1024 * 1024L

    @Volatile private var root: File? = null
    @Volatile var acceptedLines = 0L
        private set

    fun init(filesDir: File) {
        root = File(filesDir, "logs")
    }

    @Synchronized
    fun append(deviceId: String, lines: List<String>): Int {
        if (lines.isEmpty()) return 0
        val dir = root ?: return 0
        dir.mkdirs()
        val safe = deviceId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            .take(64)
            .ifBlank { "unknown" }
        val file = File(dir, "$safe.log")
        if (file.length() > MAX_BYTES) {
            val old = File(dir, "$safe.1.log")
            old.delete()
            file.renameTo(old)
        }
        file.appendText(lines.joinToString("\n") { it.take(500) } + "\n")
        acceptedLines += lines.size
        return lines.size
    }
}
