package ru.kefa.app

import android.content.Context
import java.io.File

/**
 * История кэфов: одна строка на тариф за замер, хранится час.
 * Файл маленький (60 строк/час), поэтому чистка — по размеру.
 */
object History {
    private const val FILE = "history.tsv"
    private const val MAX_BYTES = 48 * 1024L

    fun add(ctx: Context, map: Map<String, Reading>) {
        if (map.isEmpty()) return
        val now = System.currentTimeMillis()
        val text = map.entries.joinToString("\n") { (t, r) ->
            "$now\t$t\t${r.extraRub ?: -1}\t${r.kef}"
        } + "\n"
        runCatching {
            val f = File(ctx.filesDir, FILE)
            if (f.length() > MAX_BYTES) {
                f.writeText(f.readLines().takeLast(300).joinToString("\n") + "\n")
            }
            f.appendText(text)
        }
    }

    /** Рубли за последний час по тарифу, старые → новые. */
    fun tail(ctx: Context, tariff: String): List<Int> {
        val f = File(ctx.filesDir, FILE)
        if (!f.exists()) return emptyList()
        val cutoff = System.currentTimeMillis() - 60 * 60_000
        return runCatching {
            f.readLines().mapNotNull { line ->
                val p = line.split('\t')
                if (p.size < 4 || p[1] != tariff) return@mapNotNull null
                val at = p[0].toLongOrNull() ?: return@mapNotNull null
                if (at < cutoff) return@mapNotNull null
                p[2].toIntOrNull()?.takeIf { it >= 0 }
            }.takeLast(60)
        }.getOrDefault(emptyList())
    }
}
