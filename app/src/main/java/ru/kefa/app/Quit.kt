package ru.kefa.app

import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.work.WorkManager

/** Полное закрытие: окно, сервисы, отложенные задачи и сам процесс. */
object Quit {
    fun now(ctx: Context) {
        Store.quit = true
        KefaOverlayService.shutdown()
        BgLoop.stop()
        runCatching { ctx.stopService(Intent(ctx, KefaService::class.java)) }
        runCatching {
            WorkManager.getInstance(ctx).cancelUniqueWork("kefa-sync")
            WorkManager.getInstance(ctx).cancelUniqueWork("kefa-update")
        }
        runCatching {
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancelAll()
        }
        (ctx as? Activity)?.finishAffinity()
        Handler(Looper.getMainLooper()).postDelayed({
            Process.killProcess(Process.myPid())
        }, 600)
    }
}
