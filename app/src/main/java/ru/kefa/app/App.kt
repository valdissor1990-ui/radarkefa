package ru.kefa.app

import android.app.Application
import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import org.maplibre.android.MapLibre
import java.util.concurrent.TimeUnit

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Log.init(this)
        Live.tariff.value = Store.tariff.ifBlank { "econom" }
        Live.overlay.value = Store.overlayEnabled
        Live.overlayTariffs.value = Store.overlayTariffs
        MapLibre.getInstance(this)
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            Log.crash(e)
            prevHandler?.uncaughtException(t, e)
        }
        Security.verifyOrWarn(this)
        // После «Закрыть полностью» система может поднять процесс ради accessibility-сервиса.
        if (Store.quit) return
        if (Store.bgEnabled) {
            BgLoop.start(this)
            KefaService.start(this)
            Wake.schedule(this)
        }
        schedule(this)
    }

    companion object {
        fun schedule(ctx: Context) {
            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            val sync = PeriodicWorkRequestBuilder<DeviceWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(ctx)
                .enqueueUniquePeriodicWork("kefa-sync", ExistingPeriodicWorkPolicy.UPDATE, sync)

            val update = PeriodicWorkRequestBuilder<UpdateWorker>(6, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(ctx)
                .enqueueUniquePeriodicWork("kefa-update", ExistingPeriodicWorkPolicy.UPDATE, update)
        }
    }
}
