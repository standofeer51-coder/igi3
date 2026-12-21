package com.igi.assistant

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/** Узкая полоса у края экрана. Срабатывает только на смах ДВУМЯ пальцами вправо. */
class StripView(ctx: Context, private val onGesture: () -> Unit) : View(ctx) {
    private val density = ctx.resources.displayMetrics.density
    private var maxPointers = 0
    private var armed = false
    private var fired = false
    private var startX = 0f
    private var startY = 0f

    private fun reset() {
        maxPointers = 0
        armed = false
        fired = false
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                reset()
                maxPointers = 1
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                maxPointers = maxOf(maxPointers, e.pointerCount)
                if (e.pointerCount == 2 && !fired) {
                    armed = true
                    startX = (e.getX(0) + e.getX(1)) / 2f
                    startY = (e.getY(0) + e.getY(1)) / 2f
                } else {
                    armed = false
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (armed && !fired && e.pointerCount == 2) {
                    val x = (e.getX(0) + e.getX(1)) / 2f
                    val y = (e.getY(0) + e.getY(1)) / 2f
                    val dx = x - startX
                    val dy = y - startY
                    if (dx > 90f * density && abs(dy) < dx * 0.8f) {
                        fired = true
                        onGesture()
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                armed = false
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }
}

/** Плавающие окна поверх приложений: ромб внизу по центру и полоса для жеста. */
class Overlay(private val ctx: Context) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var root: LinearLayout? = null
    private var diamond: DiamondView? = null
    private var label: TextView? = null
    private var strip: StripView? = null

    private fun px(dp: Float): Int = (dp * ctx.resources.displayMetrics.density).toInt()

    fun canDraw(): Boolean = Settings.canDrawOverlays(ctx)

    fun show(state: VisualState, text: String) {
        main.post {
            if (!canDraw()) return@post
            if (root == null) createDiamond()
            diamond?.setVisual(state)
            label?.text = text
            root?.let { r ->
                r.animate().cancel()
                r.animate().alpha(1f).translationY(0f).setDuration(400L).start()
            }
        }
    }

    fun setText(text: String) {
        main.post { label?.text = text }
    }

    fun setLevel(v: Float) {
        diamond?.level = v
    }

    fun pulse() {
        main.post { diamond?.pulse() }
    }

    fun hide() {
        main.post {
            val r = root ?: return@post
            r.animate().cancel()
            r.animate().alpha(0f).translationY(px(90f).toFloat()).setDuration(450L)
                .withEndAction { removeDiamond() }.start()
        }
    }

    private fun createDiamond() {
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lp.y = px(32f)

        val box = LinearLayout(ctx)
        box.orientation = LinearLayout.VERTICAL
        box.gravity = Gravity.CENTER_HORIZONTAL
        box.alpha = 0f
        box.translationY = px(120f).toFloat()

        val d = DiamondView(ctx)
        val tv = TextView(ctx)
        tv.setTextColor(Color.WHITE)
        tv.textSize = 14f
        tv.gravity = Gravity.CENTER
        tv.maxLines = 2
        tv.maxWidth = px(260f)
        tv.setShadowLayer(8f, 0f, 2f, Color.BLACK)

        box.addView(d)
        val tlp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        tlp.topMargin = -px(46f)
        box.addView(tv, tlp)

        try {
            wm.addView(box, lp)
            root = box
            diamond = d
            label = tv
        } catch (e: Exception) {
            root = null
        }
    }

    private fun removeDiamond() {
        root?.let {
            try { wm.removeView(it) } catch (_: Exception) {}
        }
        root = null
        diamond = null
        label = null
    }

    fun showStrip(tint: Boolean, onGesture: () -> Unit) {
        main.post {
            removeStripNow()
            if (!canDraw()) return@post
            val dm = ctx.resources.displayMetrics
            val v = StripView(ctx, onGesture)
            v.setBackgroundColor(if (tint) 0x442F7BFF else 0x00000000)
            val lp = WindowManager.LayoutParams(
                px(40f),
                (dm.heightPixels * 0.4f).toInt(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            )
            lp.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            lp.x = px(28f)
            try {
                wm.addView(v, lp)
                strip = v
            } catch (e: Exception) {
                strip = null
            }
        }
    }

    fun hideStrip() {
        main.post { removeStripNow() }
    }

    private fun removeStripNow() {
        strip?.let {
            try { wm.removeView(it) } catch (_: Exception) {}
        }
        strip = null
    }
}
