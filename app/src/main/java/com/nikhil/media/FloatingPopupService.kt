package com.nikhil.media

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

class FloatingPopupService : Service() {
    private lateinit var windowManager: WindowManager
    private var bubble: TextView? = null
    private var panel: LinearLayout? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        showBubble()
    }

    private fun params(width: Int, height: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            width, height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 24; y = 220 }

    private fun showBubble() {
        val view = TextView(this).apply {
            text = "M"
            textSize = 20f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(40, 105, 220))
                setStroke(3, Color.WHITE)
            }
            setOnClickListener { if (panel == null) showPanel() else hidePanel() }
        }
        bubble = view
        windowManager.addView(view, params(58, 58))
    }

    private fun showPanel() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 18, 22, 18)
            background = GradientDrawable().apply {
                setColor(Color.rgb(28, 31, 38))
                cornerRadius = 24f
                setStroke(2, Color.LTGRAY)
            }
        }
        val heading = TextView(this).apply {
            text = "MediaLab"
            textSize = 18f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
        }
        val start = TextView(this).apply {
            text = "START"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(30, 18, 30, 18)
            background = GradientDrawable().apply {
                setColor(Color.rgb(40, 105, 220))
                cornerRadius = 16f
            }
            setOnClickListener {
                val launch = Intent(this@FloatingPopupService, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(launch)
                hidePanel()
            }
        }
        val close = TextView(this).apply {
            text = "CLOSE"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            setPadding(24, 14, 24, 8)
            setOnClickListener { hidePanel() }
        }
        box.addView(heading)
        box.addView(start, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 18 })
        box.addView(close)
        panel = box
        windowManager.addView(box, params(220, -2).apply { x = 92; y = 230 })
    }

    private fun hidePanel() {
        panel?.let { runCatching { windowManager.removeView(it) } }
        panel = null
    }

    override fun onDestroy() {
        hidePanel()
        bubble?.let { runCatching { windowManager.removeView(it) } }
        bubble = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
