package ru.kefa.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Разрешено ли приложению работать без ограничений батареи. */
fun batteryExempt(ctx: Context): Boolean = runCatching {
    (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager)
        .isIgnoringBatteryOptimizations(ctx.packageName)
}.getOrDefault(false)

/** Разрешены ли уведомления (на Android 13+ это отдельное разрешение). */
fun notificationsGranted(ctx: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

/** Статус фоновой работы для настроек. */
fun bgStatus(enabled: Boolean, running: Boolean, lastAt: Long, now: Long = System.currentTimeMillis()): String {
    if (!enabled) return "выключена"
    val age = lastAt.takeIf { it > 0 }?.let { " · последний замер ${agoShort(now - it)} назад" }.orEmpty()
    return when {
        running -> "работает$age"
        lastAt > 0 -> "остановлена системой$age"
        else -> "не запущена"
    }
}

private fun agoShort(ms: Long): String {
    val s = ms.coerceAtLeast(0L) / 1000
    return when {
        s < 60 -> "$s с"
        s < 3600 -> "${s / 60} мин"
        else -> "${s / 3600} ч"
    }
}

/** Экран автозапуска конкретного производителя. false — экран не найден. */
fun openAutostart(ctx: Context): Boolean {
    val candidates = when (Build.MANUFACTURER.lowercase()) {
        "xiaomi", "redmi", "poco" -> listOf(
            "com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity",
        )
        "huawei", "honor" -> listOf(
            "com.huawei.systemmanager/.startupmgr.ui.StartupNormalAppListActivity",
            "com.huawei.systemmanager/.appcontrol.activity.StartupAppControlActivity",
        )
        "samsung" -> listOf(
            "com.samsung.android.lool/com.samsung.android.sm.ui.battery.BatteryActivity",
            "com.samsung.android.sm/com.samsung.android.sm.ui.battery.BatteryActivity",
        )
        "oppo", "realme", "oneplus" -> listOf(
            "com.coloros.safecenter/com.coloros.safecenter.permission.startup.StartupAppListActivity",
            "com.oppo.safe/com.oppo.safe.permission.startup.StartupAppListActivity",
            "com.oneplus.security/com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity",
        )
        "vivo", "iqoo" -> listOf(
            "com.vivo.permissionmanager/com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
            "com.iqoo.secure/com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
        )
        else -> emptyList()
    }
    for (c in candidates) {
        val comp = ComponentName.unflattenFromString(c) ?: continue
        val i = Intent().setComponent(comp).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { ctx.startActivity(i) }.isSuccess) return true
    }
    return false
}

/** Карточка приложения — общий запасной путь, если экран производителя не открылся. */
fun openAppDetails(ctx: Context) {
    runCatching {
        ctx.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

fun openNotificationSettings(ctx: Context) {
    runCatching {
        ctx.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.onFailure { openAppDetails(ctx) }
}

/** Короткая подсказка под кнопкой автозапуска. */
fun vendorHint(): String = when (Build.MANUFACTURER.lowercase()) {
    "xiaomi", "redmi", "poco" -> "MIUI/HyperOS: включите «Автозапуск», батарея — «Нет ограничений»"
    "huawei", "honor" -> "EMUI: «Запуск приложений» → вручную, батарея — «Не ограничивать»"
    "samsung" -> "One UI: не добавляйте в «Спящие приложения», батарея — «Без ограничений»"
    "oppo", "realme", "oneplus" -> "ColorOS/OxygenOS: разрешите автозапуск и фоновую активность"
    "vivo", "iqoo" -> "Funtouch: разрешите автозапуск и фоновую активность"
    else -> "Если фон останавливается, снимите ограничения батареи"
}
