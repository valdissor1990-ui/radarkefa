package ru.kefa.app

import android.app.Application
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
        BgLoop.start(this)
        MapLibre.getInstance(this)
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            Log.crash(e)
            Thread.getDefaultUncaughtExceptionHandler()?.uncaughtException(t, e)
        }
        Security.verifyOrWarn(this)
        schedule()
    }

    private fun schedule() {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val sync = PeriodicWorkRequestBuilder<DeviceWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(this)
            .enqueueUniquePeriodicWork("kefa-sync", ExistingPeriodicWorkPolicy.UPDATE, sync)

        val update = PeriodicWorkRequestBuilder<UpdateWorker>(12, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(this)
            .enqueueUniquePeriodicWork("kefa-update", ExistingPeriodicWorkPolicy.UPDATE, update)
    }
}
