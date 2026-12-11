package ru.kefa.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * Управление нашей спецвозможностью.
 * Без WRITE_SECURE_SETTINGS Android не даёт включать её программно — тогда открываем настройки.
 * Право выдаётся один раз через ADB: adb shell pm grant ru.kefa.app android.permission.WRITE_SECURE_SETTINGS
 */
object Access {
    private val component = ComponentName(BuildConfig.APPLICATION_ID, KefaOverlayService::class.java.name)

    fun enabled(ctx: Context): Boolean = KefaOverlayService.enabled(ctx)

    /** Список настроек врёт после падения службы: он остаётся «включённым», но не работает. */
    fun connected(): Boolean = KefaOverlayService.isConnected && !KefaOverlayService.isBroken

    /**
     * Поднимает только упавшую службу. Выключенную пользователем в системе не трогает:
     * иначе приложение включало бы её против воли.
     */
    fun ensure(ctx: Context) {
        if (!connected() && enabled(ctx)) enable(ctx)
    }

    fun canWrite(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun enable(ctx: Context): Boolean = write(ctx, true)

    fun disable(ctx: Context): Boolean = write(ctx, false)

    private fun write(ctx: Context, on: Boolean): Boolean {
        if (!canWrite(ctx)) return false
        val resolver = ctx.contentResolver
        val flat = component.flattenToString()
        val list = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').filter { it.isNotBlank() }.toMutableSet()
        if (on) {
            // MIUI не поднимает сервис, помеченный «упавшим»: помогает только убрать и вернуть запись.
            if (flat in list && !connected()) {
                Settings.Secure.putString(
                    resolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    (list - flat).joinToString(":"),
                )
            }
            list += flat
        } else list -= flat
        val ok = Settings.Secure.putString(
            resolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            list.joinToString(":"),
        )
        Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, if (list.isEmpty()) 0 else 1)
        Log.info("access", if (on) "enable=$ok" else "disable=$ok")
        return ok
    }

    /** Карточка нашего сервиса в настройках; если прошивка её не знает — общий список. */
    fun open(ctx: Context) {
        val detail = Intent(ACTION_DETAILS)
            .putExtra(Intent.EXTRA_COMPONENT_NAME, component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(detail) }.onFailure {
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    // Публичной константы в SDK нет, но действие поддерживается большинством прошивок.
    private const val ACTION_DETAILS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"
}
