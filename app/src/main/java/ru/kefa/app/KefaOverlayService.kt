package ru.kefa.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import ru.kefa.core.Sectors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Плавающий кэф через спецвозможности: TYPE_ACCESSIBILITY_OVERLAY виден поверх
 * любых приложений, включая таксометр, а обычные окна он перекрывает.
 */
class KefaOverlayService : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wm: WindowManager? = null
    private var view: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var economValue: TextView? = null
    private var comfortValue: TextView? = null
    private var note: TextView? = null
    /** Неудачные addView подряд: система может держать службу «живой», но без права на окно. */
    private var addFailures = 0

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (Store.quit) {
            runCatching { disableSelf() }
            return
        }
        current = this
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        Live.overlay.value = Store.overlayEnabled
        // Первое окно нельзя добавлять сразу: на части прошивок служба ещё не готова и
        // addView падает с "token null is not valid".
        scope.launch {
            delay(1_000)
            combine(Live.overlay, Live.local, Live.location, Live.overlayTariffs) { _, _, _, _ -> }
                .collect { render() }
        }
        // Во время звонка или обновления система может убрать окно — возвращаем его.
        // Заодно применяем изменённые размер, прозрачность и цвет без перезапуска.
        scope.launch {
            while (true) {
                delay(if (addFailures >= 3) 15_000 else 2_000)
                if (Live.overlay.value) {
                    if (view?.isAttachedToWindow == true) render() else {
                        view = null
                        show()
                    }
                }
            }
        }
        KefaService.start(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (current === this) current = null
        scope.cancel()
        hide()
        super.onDestroy()
    }

    private fun render() {
        if (!Live.overlay.value) {
            hide()
            return
        }
        if (view == null) show()
        (view as? LinearLayout)?.alpha = Store.overlayAlpha / 100f
        val now = System.currentTimeMillis()
        fun fill(tv: TextView?, id: String, label: String) {
            tv ?: return
            if (!Store.overlayWants(id)) {
                tv.visibility = View.GONE
                return
            }
            tv.visibility = View.VISIBLE
            tv.textSize = Store.overlayTextSize
            val r = Live.local.value[id]
            val fresh = r != null && now - r.atMs < 3 * 60_000
            tv.text = "$label · " + (r?.extraRub?.let { "$it ₽" } ?: "—")
            tv.setTextColor(if (fresh) Store.overlayColor else 0xFFFFB74D.toInt())
        }
        fill(economValue, "econom", "Эконом")
        fill(comfortValue, "comfort", "Комфорт")
        val shown = listOf("econom", "comfort")
            .filter { Store.overlayWants(it) }
            .mapNotNull { Live.local.value[it] }
        val time = shown.maxOfOrNull { it.atMs }?.takeIf { it > 0 }?.let {
            SimpleDateFormat("HH:mm", Locale.US).format(Date(it))
        }
        val sector = Live.location.value?.let { Sectors.of(it.lat, it.lon)?.id }
        note?.text = when {
            !Store.localReady -> "нет входа в Яндекс"
            else -> listOfNotNull(sector, time).joinToString(" · ").ifBlank { "нет замера" }
        }
    }

    private fun show() {
        val w = wm ?: return
        if (view != null) return
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(30, 14, 30, 14)
            alpha = Store.overlayAlpha / 100f
            background = GradientDrawable().apply {
                cornerRadius = 30f
                setColor(0xE6171C24.toInt())
                setStroke(3, 0xFF2A3340.toInt())
            }
        }
        fun tariffView() = TextView(this).apply {
            textSize = Store.overlayTextSize
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Store.overlayColor)
        }
        economValue = tariffView()
        comfortValue = tariffView()
        note = TextView(this).apply {
            textSize = 10f
            setTextColor(0xFFB8C0CC.toInt())
        }
        card.addView(economValue)
        card.addView(comfortValue)
        card.addView(note)
        card.setOnClickListener {
            runCatching {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            }
        }

        var dx = 0f
        var dy = 0f
        var moved = false
        card.setOnTouchListener { v, e ->
            val p = params ?: return@setOnTouchListener false
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    dx = e.rawX - p.x
                    dy = e.rawY - p.y
                    moved = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    p.x = (e.rawX - dx).toInt()
                    p.y = (e.rawY - dy).toInt()
                    moved = true
                    runCatching { w.updateViewLayout(v, p) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    Store.overlayX = p.x
                    Store.overlayY = p.y
                    if (moved) {
                        moved = false
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = Store.overlayX
            y = Store.overlayY
        }
        runCatching { w.addView(card, params) }
            .onSuccess {
                addFailures = 0
                view = card
                render()
            }
            .onFailure {
                addFailures++
                Log.warn("overlay", "add: ${it.message}")
            }
    }

    private fun hide() {
        val v = view ?: return
        view = null
        runCatching { wm?.removeView(v) }
    }

    companion object {
        @Volatile private var current: KefaOverlayService? = null

        /** Полное закрытие: убрать окно и выключить спецвозможность, иначе система поднимет процесс снова. */
        fun shutdown() {
            val s = current ?: return
            current = null
            s.hide()
            runCatching { s.disableSelf() }
        }

        /** Включён ли наш сервис в системных спецвозможностях. */
        /** Реально ли служба подключена: после падения список настроек врёт. */
        val isConnected: Boolean get() = current != null

        /** Служба в памяти, но окно не создаётся: лечится только переподключением. */
        val isBroken: Boolean get() = (current?.addFailures ?: 0) >= 3

        /** Для интерфейса: служба может ещё подключаться после старта, это не ошибка. */
        fun enabled(ctx: Context): Boolean = runCatching {
            val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
            am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any {
                it.resolveInfo.serviceInfo.name == KefaOverlayService::class.java.name
            }
        }.getOrDefault(false)
    }
}
