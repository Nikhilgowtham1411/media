package com.nikhil.media

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

class FloatingPopupService : Service() {
    private lateinit var wm: WindowManager
    private var bubble: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panel: LinearLayout? = null
    private var statusView: TextView? = null

    private fun px(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        Bridge.listener = { refresh() }
        showBubble()
    }

    private fun lp(w: Int, h: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun refresh() {
        statusView?.text = Bridge.status
        bubble?.text = if (Bridge.running) "${Bridge.saved}" else "M"
    }

    private fun showBubble() {
        val size = px(48)
        val params = lp(size, size).apply { x = 0; y = px(160) }
        bubbleParams = params
        val view = TextView(this).apply {
            text = "M"
            textSize = 17f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(40, 105, 220))
                setStroke(px(2), Color.WHITE)
            }
            var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
            setOnTouchListener { v, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = params.x; oy = params.y; moved = false }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (e.rawX - sx).toInt(); val dy = (e.rawY - sy).toInt()
                        if (Math.abs(dx) > 10 || Math.abs(dy) > 10) moved = true
                        if (moved) { params.x = ox + dx; params.y = oy + dy; wm.updateViewLayout(v, params) }
                    }
                    MotionEvent.ACTION_UP -> if (!moved) { if (panel == null) showPanel() else hidePanel() }
                }
                true
            }
        }
        bubble = view
        wm.addView(view, params)
    }

    private fun showPanel() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14), px(12), px(14), px(12))
            background = GradientDrawable().apply {
                setColor(Color.rgb(28, 31, 38)); cornerRadius = px(16).toFloat(); setStroke(px(1), Color.GRAY)
            }
        }
        box.addView(TextView(this).apply {
            text = "MediaLab • Telegram"
            textSize = 15f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
        })
        val st = TextView(this).apply {
            text = Bridge.status; textSize = 12f; setTextColor(Color.LTGRAY); setPadding(0, px(6), 0, px(8))
        }
        statusView = st
        box.addView(st)
        box.addView(button("START", Color.rgb(40, 105, 220)) { onStart() }, LinearLayout.LayoutParams(-1, -2))
        box.addView(button("OPEN LIST", Color.rgb(70, 80, 100)) {
            hidePanel()
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("list", true))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        box.addView(button("STOP", Color.rgb(170, 60, 60)) { TelegramMediaService.instance?.stopScan() },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        box.addView(TextView(this).apply {
            text = "CLOSE"; textSize = 13f; gravity = Gravity.CENTER; setTextColor(Color.LTGRAY)
            setPadding(0, px(10), 0, px(2)); setOnClickListener { hidePanel() }
        })
        panel = box
        val b = bubbleParams
        wm.addView(box, lp(px(230), -2).apply { x = (b?.x ?: 0) + px(54); y = b?.y ?: px(160) })
    }

    private fun button(label: String, color: Int, action: () -> Unit) = TextView(this).apply {
        text = label; textSize = 15f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(px(12), px(10), px(12), px(10))
        background = GradientDrawable().apply { setColor(color); cornerRadius = px(12).toFloat() }
        setOnClickListener { action() }
    }

    private fun onStart() {
        val svc = TelegramMediaService.instance
        if (svc == null) {
            Bridge.update("Accessibility ON చేయండి: Settings → MediaLab Telegram Saver")
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        hidePanel() // keep the chat unobstructed while scanning; tap the bubble to see progress / STOP
        svc.startScan()
    }

    private fun hidePanel() {
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        statusView = null
    }

    override fun onDestroy() {
        Bridge.listener = null
        hidePanel()
        bubble?.let { runCatching { wm.removeView(it) } }
        bubble = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
