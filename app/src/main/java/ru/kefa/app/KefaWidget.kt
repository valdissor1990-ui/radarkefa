package ru.kefa.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/** Виджет 2×1: последний кэф и возраст замера. Данные кладут BgLoop и KefaService. */
class KefaWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        push(ctx)
    }

    companion object {
        /** Короткие имена, чтобы строка влезала в 2×1. */
        fun label(tariff: String): String = when (tariff) {
            "econom" -> "Эко"
            "comfort" -> "Ком"
            else -> tariff
        }

        fun publish(ctx: Context, map: Map<String, Reading>) {
            val t = Live.tariff.value
            val r = map[t]
            Store.widgetLine = r?.extraRub?.let { "${label(t)} · $it ₽" } ?: "—"
            // Если сервер не дал время наблюдения, показываем время получения: виджет не должен «замирать».
            Store.widgetAt = if (r != null) r.atMs.takeIf { it > 0 } ?: System.currentTimeMillis() else 0L
            push(ctx)
        }

        fun push(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, KefaWidget::class.java))
            if (ids.isEmpty()) return
            val note = Store.widgetAt.takeIf { it > 0 }
                ?.let { "${age(System.currentTimeMillis() - it)} назад" }
                ?: "нет замера"
            val views = RemoteViews(ctx.packageName, R.layout.widget_kefa).apply {
                setTextViewText(R.id.widget_value, Store.widgetLine)
                setTextViewText(R.id.widget_note, note)
                setOnClickPendingIntent(
                    R.id.widget_root,
                    PendingIntent.getActivity(
                        ctx,
                        0,
                        Intent(ctx, MainActivity::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
            }
            mgr.updateAppWidget(ids, views)
        }

        private fun age(ms: Long): String {
            val s = ms.coerceAtLeast(0L) / 1000
            return when {
                s < 60 -> "$s с"
                s < 3600 -> "${s / 60} мин"
                else -> "${s / 3600} ч"
            }
        }
    }
}
