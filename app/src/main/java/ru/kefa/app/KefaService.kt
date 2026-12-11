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
import kotlinx.coroutines.delay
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
        if (Store.quit) {
            // Сервис подняли после полного закрытия: показываем пустую заглушку и уходим.
            startForeground(NOTIF, notification(null, "закрыто"))
            stopSelf()
            return
        }
        if (!Store.bgEnabled) {
            startForeground(NOTIF, notification(null, "фон выключен"))
            stopSelf()
            return
        }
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
        isRunning = true
        Wake.cancel(this)
        BgLoop.start(this)
        scope.launch { Live.local.collect { onLocal() } }
        scope.launch { Live.error.collect { updateNotification() } }
        KefaWidget.push(this)
        // Статус настройки мог измениться, пока приложение было свёрнуто.
        scope.launch {
            while (true) {
                updateNotification()
                // Служба могла умереть при обновлении APK. Настройки при этом считают её включённой,
                // поэтому проверяем реальное подключение и перезапускаем.
                if (Store.overlayEnabled) Access.ensure(this@KefaService)
                delay(30_000)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Store.quit) {
            stopSelf()
            return START_NOT_STICKY
        }
        updateNotification()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Свайп из недавних не должен убивать фон, если пользователь его включил. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!Store.quit && Store.bgEnabled) {
            // Система могла убить сервис вместе с задачей — будильник вернёт его.
            Wake.schedule(this)
        } else if (!Store.quit) {
            Quit.now(this)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isRunning = false
        scope.cancel()
        if (Store.bgEnabled && !Store.quit) Wake.schedule(this)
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
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIF, notification(rub, statusNote()))
        }
    }

    /** Один общий источник: уведомление, виджет и сигнал о высоком кэфе. */
    private fun onLocal() {
        updateNotification()
        KefaWidget.publish(this, Live.local.value)
        Signal.check(this, Live.local.value)
    }

    /** Короткий ответ на вопрос «всё ли включено»: спецвозможности и батарея. */
    private fun statusNote(): String {
        val wantOverlay = Store.overlayEnabled
        val overlay = Access.connected()
        val battery = batteryExempt(this)
        return when {
            wantOverlay && !overlay && !battery ->
                "включите спецвозможности и снимите ограничения батареи"
            wantOverlay && !overlay -> "включите спецвозможности"
            !battery -> "снимите ограничения батареи"
            !Store.localReady -> "войдите в Яндекс: замеры не идут"
            Live.error.value != null -> "всё включено · сервер недоступен"
            wantOverlay -> "всё включено · окно и фон работают"
            else -> "фон работает · окно выключено"
        }
    }

    companion object {
        private const val CHANNEL = "kefa-live"
        private const val NOTIF = 1

        /** Жив ли foreground-сервис: по этому флагу UI и будильник решают, поднимать ли его. */
        @Volatile
        var isRunning = false
            private set

        /** Повторный вызов безопасен: сервис просто получает onStartCommand ещё раз. */
        fun start(ctx: Context) {
            if (Store.quit || !Store.bgEnabled || !Loc.hasPermission(ctx)) return
            runCatching {
                ContextCompat.startForegroundService(ctx, Intent(ctx, KefaService::class.java))
            }
        }

        fun stop(ctx: Context) {
            isRunning = false
            runCatching { ctx.stopService(Intent(ctx, KefaService::class.java)) }
        }
    }
}
