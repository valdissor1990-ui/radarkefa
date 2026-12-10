package ru.kefa.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import ru.kefa.app.R

/**
 * Держит процесс живым и показывает кэф в постоянном уведомлении.
 * Замеры и синхронизацию ведёт BgLoop — он живёт, пока жив хотя бы один компонент.
 */
class KefaService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Кэф в фоне", NotificationManager.IMPORTANCE_LOW)
        )
        val n = notification(null, "запускается")
        // Android 14+ запрещает тип location без разрешения; без него сервис не нужен.
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && Loc.hasPermission(this)) {
                startForeground(NOTIF, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIF, n)
            }
        }.isSuccess
        if (!started) {
            stopSelf()
            return
        }
        BgLoop.start(this)
        scope.launch { Live.local.collect { updateNotification() } }
        scope.launch { Live.error.collect { updateNotification() } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(rub: Int?, note: String): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_kefa)
            .setContentTitle("Кэф" + (rub?.let { " · $it ₽" } ?: ""))
            .setContentText(note)
            .setOngoing(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            )
            .build()

    private fun updateNotification() {
        val rub = Live.local.value[Live.tariff.value]?.extraRub
        val note = if (Live.error.value == null) "обновляется в фоне" else "сервер недоступен"
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIF, notification(rub, note))
        }
    }

    companion object {
        private const val CHANNEL = "kefa-live"
        private const val NOTIF = 1

        /** Повторный вызов безопасен: сервис просто получает onStartCommand ещё раз. */
        fun start(ctx: Context) {
            if (!Loc.hasPermission(ctx)) return
            runCatching {
                ContextCompat.startForegroundService(ctx, Intent(ctx, KefaService::class.java))
            }
        }
    }
}
