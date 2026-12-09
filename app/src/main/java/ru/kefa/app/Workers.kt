package ru.kefa.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

class DeviceWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = runCatching {
        val snap = Sync.once()
        Log.info("sync", "cells=${snap.cells.size} stale=${snap.stale}")
        Result.success()
    }.getOrElse {
        Log.warn("sync", "failed: ${it.message}")
        Result.retry()
    }
}

class UpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = runCatching {
        val m = Api.latest()
        if (Updater.updateAvailable(m) && m != null) {
            Updater.download(applicationContext, m)
            Store.downloadedVersion = m.versionCode
            Log.info("ota", "v${m.versionCode} ready")
        }
        Result.success()
    }.getOrElse {
        Log.warn("ota", "check failed: ${it.message}")
        Result.success()
    }
}
