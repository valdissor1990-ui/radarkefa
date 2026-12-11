package ru.kefa.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager

/**
 * Страховка фона: Android 12+ не даёт стартовать location-сервис из фона,
 * поэтому будильник и WorkManager регулярно пробуют поднять его снова.
 */
object Wake {
    private const val REQ = 7301
    private const val INTERVAL_MS = 15 * 60_000L

    private fun intent(ctx: Context) = Intent(ctx, WakeReceiver::class.java)

    private fun pending(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(
            ctx,
            REQ,
            intent(ctx),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** Неточный будильник: не требует SCHEDULE_EXACT_ALARM и работает в Doze. */
    fun schedule(ctx: Context) {
        if (!Store.bgEnabled || Store.quit) return
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        runCatching {
            am.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + INTERVAL_MS,
                pending(ctx),
            )
        }
    }

    fun cancel(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        runCatching { am.cancel(pending(ctx)) }
    }

    /**
     * Если foreground-сервис поднять не дали, один замер сделает WorkManager.
     * Это единственный путь на Android 12+, где старт location-сервиса из фона запрещён.
     */
    fun nudge(ctx: Context) {
        if (!Store.bgEnabled || Store.quit) return
        val req = OneTimeWorkRequestBuilder<DeviceWorker>().build()
        runCatching {
            WorkManager.getInstance(ctx).enqueueUniqueWork("kefa-wake", ExistingWorkPolicy.KEEP, req)
        }
    }
}

/** После перезагрузки или обновления приложения возвращает фон, если он включён. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        if (!Store.bgEnabled || Store.quit) return
        KefaService.start(ctx)
        Wake.nudge(ctx)
        Wake.schedule(ctx)
    }
}

/** Будильник: пробует поднять сервис, а следующий ставит заново. */
class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        if (!Store.bgEnabled || Store.quit) return
        if (KefaService.isRunning) return
        KefaService.start(ctx)
        Wake.nudge(ctx)
        Wake.schedule(ctx)
    }
}
