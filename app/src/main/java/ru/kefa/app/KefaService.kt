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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ru.kefa.app.R
import ru.kefa.core.model.ObservationStatus

/**
 * Держит процесс живым и обновляет кэф, когда экран свёрнут.
 * Пока приложение открыто, его собственный цикл работает чаще — фон не дублирует запросы.
 */
class KefaService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null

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
        loop = scope.launch { runLoop() }
        scope.launch { Live.local.collect { updateNotification() } }
        scope.launch { Live.error.collect { updateNotification() } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun runLoop() {
        var lastMeasure = 0L
        var lastSync = 0L
        while (currentCoroutineContext().isActive) {
            // Экран сам обновляет данные; фон подхватывает сразу после сворачивания.
            if (!Live.appVisible.value) {
                val now = System.currentTimeMillis()
                if (now - lastMeasure >= 60_000) {
                    lastMeasure = now
                    measureOnce()
                }
                if (now - lastSync >= 45_000) {
                    lastSync = now
                    syncOnce()
                }
            }
            delay(10_000)
        }
    }

    private suspend fun measureOnce() {
        val loc = Loc.current(this) ?: return
        Live.location.value = loc
        val m = runCatching { LocalHub.measureHere(loc.first, loc.second) }
            .onFailure { Log.warn("bg", "локальный замер: ${it.message}") }
            .getOrNull() ?: return
        val fresh = m.here
            .filter { it.status == ObservationStatus.OK && it.k != null }
            .associate { it.cellId.substringAfterLast(':') to Reading(it.k!!, it.extraRub, it.observedAtMs) }
        if (fresh.isNotEmpty()) Live.local.value = fresh
        Log.info("bg", "замер ok=${fresh.size} rub=${fresh["econom"]?.extraRub}")
    }

    private suspend fun syncOnce() {
        runCatching {
            val loc = Live.location.value
            Sync.once(loc?.first, loc?.second)
        }.onFailure {
            Live.error.value = it.message
            Log.error("bg", "refresh failed", it)
        }.onSuccess {
            Live.error.value = null
        }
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
