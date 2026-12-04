package com.flipcover.flip_cover_hub

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * Small blinking red dot shown on top of every app while something is recording,
 * when the user picked the "red dot" indicator mode and allowed "display over other apps".
 *
 * Note: Android's own green camera/mic privacy dot is shown by the system in every mode
 * and cannot (and should not) be hidden by apps.
 */
object RecordingIndicator {
    private val main = Handler(Looper.getMainLooper())
    private val activeSources = mutableSetOf<String>()
    private var dot: View? = null
    private var anim: ObjectAnimator? = null

    /** [source] is e.g. "cctv" or "camera"; the dot stays while any source is active. */
    fun setActive(ctx: Context, source: String, active: Boolean) {
        val app = ctx.applicationContext
        main.post {
            if (active) activeSources.add(source) else activeSources.remove(source)
            refresh(app)
        }
    }

    /** Re-apply after the user changes the indicator mode. */
    fun refreshMode(ctx: Context) {
        val app = ctx.applicationContext
        main.post { refresh(app) }
    }

    private fun refresh(ctx: Context) {
        val want = activeSources.isNotEmpty() &&
            CctvPrefs.indicatorMode(ctx) == CctvPrefs.INDICATOR_OVERLAY &&
            Settings.canDrawOverlays(ctx)
        if (want && dot == null) show(ctx) else if (!want && dot != null) hide(ctx)
    }

    private fun show(ctx: Context) {
        try {
            val density = ctx.resources.displayMetrics.density
            val sizePx = (12 * density).toInt()
            val v = View(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFFE53935.toInt())
                    setStroke((1.5f * density).toInt(), 0xFFFFFFFF.toInt())
                }
            }
            val lp = WindowManager.LayoutParams(
                sizePx,
                sizePx,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = (10 * density).toInt()
                y = (34 * density).toInt()
            }
            (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).addView(v, lp)
            dot = v
            anim = ObjectAnimator.ofFloat(v, View.ALPHA, 1f, 0.25f).apply {
                duration = 800
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        } catch (_: Exception) {
            dot = null
        }
    }

    private fun hide(ctx: Context) {
        anim?.cancel()
        anim = null
        try {
            dot?.let { (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(it) }
        } catch (_: Exception) {
        }
        dot = null
    }
}
