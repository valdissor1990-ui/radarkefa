package ru.kefa.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException

class DeviceWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        if (Store.quit) return Result.success()
        // Резерв фона: будильник/WorkManager поднимают сервис или делают один замер.
        if (Store.bgEnabled && !KefaService.isRunning) {
            KefaService.start(applicationContext)
            if (!KefaService.isRunning) {
                runCatching { BgLoop.measureNow(applicationContext) }
                    .onFailure { Log.warn("bg", "wake measure: ${it.message}") }
            }
        }
        return runCatching {
            val snap = Sync.once()
            Log.info("sync", "cells=${snap.cells.size} stale=${snap.stale}")
            val lines = Log.pendingPayload()
            if (lines.isNotEmpty() && lines.lastOrNull() != Store.lastLogLine) {
                val sent = Api.sendLogs(lines)
                Log.info("logs", "sent=$sent")
                Store.lastLogLine = Log.tail(1).lastOrNull()
            }
            Result.success()
        }.getOrElse { DeviceWorker.toWorkerResult(it) }
    }

    companion object {
        /** Превращает исключение работы в Result: отмена пробрасывается, 4xx (кроме 408/429) — 실패, остальное — ретрай. */
        @JvmStatic
        internal fun toWorkerResult(e: Throwable): Result {
            if (e is CancellationException) throw e
            val code = if (e is ApiException) e.code else 0
            return when {
                code in 400..499 && code !in listOf(408, 429) -> {
                    Log.warn("worker", "permanent error code=$code")
                    Result.failure()
                }
                else -> {
                    Log.warn("worker", "retrying after: ${e.message}")
                    Result.retry()
                }
            }
        }
    }
}

class UpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        if (Store.quit) return Result.success()
        val m = runCatching { Api.latest() }.getOrNull() ?: return Result.success()
        if (!Updater.updateAvailable(m)) {
            OtaNotify.cancel(applicationContext)
            return Result.success()
        }
        OtaNotify.show(applicationContext, m, ready = Updater.cached(applicationContext, m) != null)
        return runCatching {
            // Long-running worker: без foreground MIUI душит загрузку 36 МБ.
            setForeground(
                if (Build.VERSION.SDK_INT >= 29) {
                    ForegroundInfo(NOTIF, progress(0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    ForegroundInfo(NOTIF, progress(0))
                }
            )
            Updater.download(applicationContext, m) { done, total ->
                val pct = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
                runCatching {
                    applicationContext.getSystemService(NotificationManager::class.java)
                        .notify(NOTIF, progress(pct))
                }
            }
            runCatching {
                applicationContext.getSystemService(NotificationManager::class.java)
                    .notify(NOTIF, progress(100))
            }
            Store.downloadedVersion = m.versionCode
            OtaNotify.show(applicationContext, m, ready = true)
            Log.info("ota", "v${m.versionCode} ready")
            Result.success()
        }.getOrElse {
            // Проверка/загрузка и так идёт раз в 6 часов: ретрай только тратит сеть и батарею.
            Log.warn("ota", "check failed: ${it.message}")
            Result.success()
        }
    }

    private fun progress(pct: Int): Notification {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        runCatching {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Обновление", NotificationManager.IMPORTANCE_LOW)
            )
        }
        return Notification.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_kefa)
            .setContentTitle("Кэф · обновление")
            .setContentText(if (pct > 0) "Скачано $pct%" else "Скачиваем обновление")
            .setProgress(100, pct, pct == 0)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "kefa-ota"
        private const val NOTIF = 2
    }
}
