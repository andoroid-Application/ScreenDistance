package com.example.screendistance

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.roundToInt

class PopupManager(private val ctx: Context) {

    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var popupView: View? = null
    private var hudView: TextView? = null
    private val hideRunnable = Runnable { hidePopup() }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun dp(v: Int): Int =
        (v * ctx.resources.displayMetrics.density).roundToInt()

    fun showPopup(cm: Float) {
        if (!Settings.canDrawOverlays(ctx)) return
        main.post {
            hidePopup()
            val v = LayoutInflater.from(ctx).inflate(R.layout.overlay_popup, null)
            v.findViewById<TextView>(R.id.tvPopup).text =
                ctx.getString(R.string.popup_text, cm.roundToInt())

            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(140)
            }

            v.alpha = 0f
            try {
                wm.addView(v, lp)
            } catch (e: Exception) {
                return@post
            }
            popupView = v
            v.animate().alpha(1f).setDuration(150).start()
            main.postDelayed(hideRunnable, 3000)
        }
    }

    fun hidePopup() {
        main.removeCallbacks(hideRunnable)
        val v = popupView ?: return
        popupView = null
        v.animate().alpha(0f).setDuration(150).withEndAction {
            try {
                wm.removeView(v)
            } catch (_: Exception) {
            }
        }.start()
    }

    fun setHudVisible(visible: Boolean) {
        main.post {
            if (visible) {
                if (hudView != null || !Settings.canDrawOverlays(ctx)) return@post
                val tv = LayoutInflater.from(ctx)
                    .inflate(R.layout.overlay_hud, null) as TextView
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    overlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = dp(48)
                }
                try {
                    wm.addView(tv, lp)
                    hudView = tv
                } catch (_: Exception) {
                }
            } else {
                hudView?.let {
                    try {
                        wm.removeView(it)
                    } catch (_: Exception) {
                    }
                }
                hudView = null
            }
        }
    }

    fun updateHud(cm: Float) {
        main.post {
            hudView?.text = ctx.getString(R.string.hud_text, cm.roundToInt())
        }
    }

    fun release() {
        hidePopup()
        setHudVisible(false)
    }
}