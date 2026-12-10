package ru.kefa.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/** Виджет 2×1: последний кэф и время замера. Данные кладёт KefaService. */
class KefaWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        push(ctx)
    }

    companion object {
        fun push(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, KefaWidget::class.java))
            if (ids.isEmpty()) return
            val views = RemoteViews(ctx.packageName, R.layout.widget_kefa).apply {
                setTextViewText(R.id.widget_value, Store.widgetLine)
                setTextViewText(
                    R.id.widget_note,
                    Store.widgetNote.ifBlank { "нет замера" } + " · нажмите, чтобы открыть",
                )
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
    }
}
