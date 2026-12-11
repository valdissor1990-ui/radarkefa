package ru.kefa.app

import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ru.kefa.core.model.ObservationStatus

/**
 * Фоновый цикл живёт в процессе приложения. Процесс держит foreground-сервис,
 * а после его смерти цикл поднимают будильник и WorkManager.
 */
object BgLoop {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    @Synchronized
    fun start(ctx: Context) {
        if (!Store.bgEnabled || Store.quit) return
        if (job?.isActive == true) return
        val app = ctx.applicationContext
        job = scope.launch { run(app) }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
    }

    /** Один замер по запросу: будильник или WorkManager, когда сервис не поднялся. */
    suspend fun measureNow(ctx: Context) = measureOnce(ctx)

    private suspend fun run(ctx: Context) {
        // Даём экрану шанс подняться: при обычном запуске он сам сделает первый замер.
        delay(5_000)
        if (!Store.localReady) Log.warn("bg", "нет входа в Яндекс: замеры не идут")
        var lastMeasure = 0L
        var lastSync = 0L
        while (currentCoroutineContext().isActive) {
            // Пока экран открыт, он сам обновляет данные; фон подхватывает сразу после сворачивания.
            if (!Live.appVisible.value && Loc.hasPermission(ctx)) {
                val now = System.currentTimeMillis()
                if (now - lastMeasure >= 60_000) {
                    lastMeasure = now
                    measureOnce(ctx)
                }
                if (now - lastSync >= 45_000) {
                    lastSync = now
                    syncOnce()
                }
            }
            delay(10_000)
        }
    }

    private suspend fun measureOnce(ctx: Context) {
        if (!Store.localReady || !Store.bgEnabled || Store.quit) return
        val pm = ctx.getSystemService(PowerManager::class.java)
        val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kefa:measure")
        runCatching { lock.acquire(90_000) }
        try {
            val fix = runCatching {
                Loc.best(
                    ctx,
                    timeoutMs = 12_000,
                    allowUpdates = KefaService.isRunning || Live.appVisible.value,
                )
            }.getOrNull() ?: return
            Live.location.value = fix
            if (fix.accuracyM > Loc.MAX_M) {
                Log.warn("bg", "низкая точность ±${fix.accuracyM.toInt()} м — замер пропущен")
                return
            }
            val m = runCatching { LocalHub.measureHere(fix.lat, fix.lon) }
                .onFailure { Log.warn("bg", "локальный замер: ${it.message}") }
                .getOrNull() ?: return
            Store.bgLastAt = System.currentTimeMillis()
            val fresh = m.here
                .filter { it.status == ObservationStatus.OK && it.k != null }
                .associate { it.cellId.substringAfterLast(':') to Reading(it.k!!, it.extraRub, it.observedAtMs) }
            if (fresh.isNotEmpty()) {
                Live.local.value = fresh
                History.add(ctx, fresh)
                Signal.check(ctx, fresh)
                KefaWidget.publish(ctx, fresh)
            }
            Log.info("bg", "замер ok=${fresh.size} rub=${fresh["econom"]?.extraRub}")
        } finally {
            runCatching { if (lock.isHeld) lock.release() }
        }
    }

    private suspend fun syncOnce() {
        runCatching {
            val fix = Live.location.value
            // Неточную точку диспетчеру не отправляем: лучше без маркера, чем в чужом районе.
            val precise = fix == null || fix.accuracyM <= Loc.MAX_M
            Sync.once(if (precise) fix?.lat else null, if (precise) fix?.lon else null)
        }.onFailure {
            Live.error.value = it.message
            Log.error("bg", "refresh failed", it)
        }.onSuccess {
            Live.error.value = null
        }
    }
}
