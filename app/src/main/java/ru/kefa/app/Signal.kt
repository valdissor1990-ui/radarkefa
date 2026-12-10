package ru.kefa.app

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Сигнал о высоком кэфе: порог в рублях и/или множителе, звук, вибрация.
 * Дёргается на каждом обновлении Live.local; повтор не чаще раза в 3 минуты.
 */
object Signal {
    private const val COOLDOWN_MS = 3 * 60_000L
    private var lastAt = 0L
    private var lastKey = ""

    @Synchronized
    fun check(ctx: Context, map: Map<String, Reading>) {
        if (!Store.signalEnabled) return
        val r = map[Store.signalTariff] ?: return
        val hitRub = Store.signalRub > 0 && (r.extraRub ?: 0) >= Store.signalRub
        val hitK = Store.signalK > 0f && r.kef >= Store.signalK
        if (!hitRub && !hitK) {
            lastKey = ""
            return
        }

        val now = System.currentTimeMillis()
        val key = "${Store.signalTariff}:${r.extraRub}:${r.kef}"
        if (key == lastKey || now - lastAt < COOLDOWN_MS) return
        lastKey = key
        lastAt = now
        Log.info("signal", "кэф ${r.kef} +${r.extraRub} ₽")
        if (Store.signalSound) beep(Store.signalVolume)
        if (Store.signalVibrate) vibrate(ctx)
    }

    private fun beep(volume: Int) {
        runCatching {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, volume.coerceIn(1, 100))
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 500)
            Handler(Looper.getMainLooper()).postDelayed({ runCatching { tg.release() } }, 900)
        }
    }

    private fun vibrate(ctx: Context) {
        runCatching {
            val v = if (Build.VERSION.SDK_INT >= 31) {
                (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 250, 150, 250), -1))
        }
    }
}
