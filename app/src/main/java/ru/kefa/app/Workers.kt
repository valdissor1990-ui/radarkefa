package ru.kefa.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

class DeviceWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        if (Store.quit) return Result.success()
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
        }.getOrElse {
            Log.warn("sync", "failed: ${it.message}")
            Result.retry()
        }
    }
}

class UpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        if (Store.quit) return Result.success()
        return runCatching {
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
}
