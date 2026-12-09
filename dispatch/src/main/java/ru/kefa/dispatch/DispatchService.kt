package ru.kefa.dispatch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface

/** Фоновый сервер диспетчера: держит HTTP и цикл опроса, пока не остановят из UI. */
class DispatchService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: HttpServer? = null
    private var loop: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Store.init(this)
        startForeground(1, notification())
        holdWakeLock()
        if (server == null) {
            val http = HttpServer(Store.port)
            val started = runCatching { http.start() }
            if (started.isFailure) {
                Log.error("service", "порт ${Store.port} занят", started.exceptionOrNull())
                stopSelf()
                return START_NOT_STICKY
            }
            server = http
        }
        if (loop == null) {
            loop = scope.launch {
                while (isActive) {
                    runCatching { Engine.pass() }.onFailure { Log.error("service", "проход", it) }
                    delay(Store.intervalMs.toLong())
                }
            }
        }
        Store.running = true
        return START_STICKY
    }

    override fun onDestroy() {
        loop?.cancel()
        loop = null
        server?.stop()
        server = null
        runCatching { wakeLock?.release() }
        wakeLock = null
        Store.running = false
        scope.cancel()
        Log.info("service", "остановлен")
        super.onDestroy()
    }

    /** Постоянный WakeLock: Doze не должен рвать цикл опроса и сокеты. */
    private fun holdWakeLock() {
        val lock = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kefa:dispatch")
            .also { wakeLock = it }
        if (!lock.isHeld) lock.acquire()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Сервер диспетчера", NotificationManager.IMPORTANCE_LOW)
            )
        }
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("Кэф Диспетчер")
            .setContentText("Сервер ${localIp()}:${Store.port} · кэфы обновляются")
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "kefa_dispatch"

        fun localIp(): String {
            return runCatching {
                NetworkInterface.getNetworkInterfaces().toList()
                    .flatMap { it.inetAddresses.toList() }
                    .filterIsInstance<Inet4Address>()
                    .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
                    ?.hostAddress
                    ?: "127.0.0.1"
            }.getOrDefault("127.0.0.1")
        }
    }
}
