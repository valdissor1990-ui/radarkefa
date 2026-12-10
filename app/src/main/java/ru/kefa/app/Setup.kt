package ru.kefa.app

import android.content.Context
import android.os.PowerManager

/** Разрешено ли приложению работать без ограничений батареи. */
fun batteryExempt(ctx: Context): Boolean = runCatching {
    (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager)
        .isIgnoringBatteryOptimizations(ctx.packageName)
}.getOrDefault(false)
