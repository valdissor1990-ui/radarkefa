package ru.kefa.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/** Уведомление в шторке о новой версии: OTA не должен теряться в фоне. */
object OtaNotify {
    private const val CHANNEL = "kefa-updates"
    private const val ID = 3

    fun show(ctx: Context, m: OtaManifest, ready: Boolean) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Обновления", NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = "Новая версия Кэфы" }
            )
        }
        // Если APK уже скачан и установка разрешена — тап сразу открывает установщик.
        val apk = if (ready && Updater.canInstall(ctx)) Updater.cached(ctx, m) else null
        val intent = apk?.let { Updater.installIntent(ctx, it) }
            ?: Intent(ctx, MainActivity::class.java)
        val open = PendingIntent.getActivity(
            ctx,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = when {
            apk != null -> "Нажмите, чтобы установить"
            ready -> "Откройте Кэфу и нажмите «Установить»"
            else -> "Нажмите, чтобы открыть Кэфу"
        }
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_kefa)
            .setContentTitle(
                if (ready) "Обновление ${m.versionName} готово"
                else "Доступно обновление ${m.versionName}"
            )
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(m.notes.ifBlank { text }))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        runCatching { nm.notify(ID, n) }
    }

    fun cancel(ctx: Context) {
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(ID) }
    }
}
