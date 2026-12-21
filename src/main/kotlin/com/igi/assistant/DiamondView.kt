package com.igi.assistant

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class VisualState(val rgb: Int) {
    LISTENING(0xFF2F7BFF.toInt()),
    THINKING(0xFFFFB41F.toInt()),
    FOUND(0xFF10D98C.toInt()),
    ERROR(0xFFFF3B72.toInt())
}

/**
 * Кристалл-ромб. Геометрия одна и та же во всех состояниях, меняются цвет, свечение и анимация.
 * Рисуется на Canvas, одним таймером, пока окно видно.
 */
class DiamondView(context: Context) : View(context) {
    private class Facet(val pts: FloatArray, val alpha: Float, val quad: Int)

    private val density = resources.displayMetrics.density
    private var state = VisualState.LISTENING
    private var color = VisualState.LISTENING.rgb
    private var colorAnim: ValueAnimator? = null

    /** Громкость голоса 0..1, её выставляет сервис. */
    @Volatile var level = 0f
    private var smoothLevel = 0f
    private var pulse = 0f
    private var t = 0f
    private var stateTime = 0f
    private var lastNanos = 0L
    private var wListen = 1f
    private var wThink = 0f
    private var wFound = 0f

    private val camera = Camera()
    private val camMatrix = Matrix()

    private val ticker = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { tick() }
    }

    private val facets = listOf(
        Facet(floatArrayOf(130f, 6f, 71f, 88f, 130f, 70f), 0.55f, 0),
        Facet(floatArrayOf(71f, 88f, 12f, 170f, 68f, 170f), 0.38f, 0),
        Facet(floatArrayOf(71f, 88f, 68f, 170f, 130f, 70f), 0.62f, 0),
        Facet(floatArrayOf(130f, 6f, 189f, 88f, 130f, 70f), 0.32f, 1),
        Facet(floatArrayOf(189f, 88f, 248f, 170f, 192f, 170f), 0.22f, 1),
        Facet(floatArrayOf(189f, 88f, 192f, 170f, 130f, 70f), 0.40f, 1),
        Facet(floatArrayOf(130f, 334f, 189f, 252f, 130f, 270f), 0.20f, 2),
        Facet(floatArrayOf(189f, 252f, 248f, 170f, 192f, 170f), 0.30f, 2),
        Facet(floatArrayOf(189f, 252f, 192f, 170f, 130f, 270f), 0.26f, 2),
        Facet(floatArrayOf(130f, 334f, 71f, 252f, 130f, 270f), 0.34f, 3),
        Facet(floatArrayOf(71f, 252f, 12f, 170f, 68f, 170f), 0.28f, 3),
        Facet(floatArrayOf(71f, 252f, 68f, 170f, 130f, 270f), 0.45f, 3),
        Facet(floatArrayOf(130f, 70f, 192f, 170f, 130f, 170f), 0.30f, -1),
        Facet(floatArrayOf(192f, 170f, 130f, 270f, 130f, 170f), 0.18f, -1),
        Facet(floatArrayOf(130f, 270f, 68f, 170f, 130f, 170f), 0.26f, -1),
        Facet(floatArrayOf(68f, 170f, 130f, 70f, 130f, 170f), 0.50f, -1)
    )

    private val paths: List<Path> = facets.map { f ->
        Path().apply {
            moveTo(f.pts[0], f.pts[1])
            lineTo(f.pts[2], f.pts[3])
            lineTo(f.pts[4], f.pts[5])
            close()
        }
    }

    private val outer = Path().apply {
        moveTo(130f, 6f)
        lineTo(248f, 170f)
        lineTo(130f, 334f)
        lineTo(12f, 170f)
        close()
    }

    private val ringPath = Path().apply {
        addOval(RectF(-22f, -10f, 282f, 350f), Path.Direction.CW)
    }

    private val quadDx = floatArrayOf(-1f, 1f, 1f, -1f)
    private val quadDy = floatArrayOf(-1f, -1f, 1f, 1f)
    private val streakX = floatArrayOf(36f, 118f, 196f)
    private val streakW = floatArrayOf(16f, 10f, 14f)
    private val particles = floatArrayOf(130f, 98f, 2.5f, 190f, 150f, 2f, 154f, 232f, 3f, 92f, 206f, 2f, 102f, 132f, 3f, 168f, 112f, 2f, 120f, 256f, 2.5f)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 1.6f
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(2f, 10f), 0f)
    }

    init {
        camera.setLocation(0f, 0f, -20f)
    }

    fun setVisual(newState: VisualState) {
        if (newState == state) return
        state = newState
        stateTime = 0f
        colorAnim?.cancel()
        colorAnim = ValueAnimator.ofArgb(color, newState.rgb).apply {
            duration = 600L
            addUpdateListener { color = it.animatedValue as Int }
            start()
        }
    }

    /** Короткий импульс свечения, например на каждое слово озвучки. */
    fun pulse() {
        pulse = 1f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((200f * density).toInt(), (250f * density).toInt())
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lastNanos = System.nanoTime()
        ticker.start()
    }

    override fun onDetachedFromWindow() {
        ticker.cancel()
        colorAnim?.cancel()
        super.onDetachedFromWindow()
    }

    private fun tick() {
        val now = System.nanoTime()
        val dt = ((now - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.1f)
        lastNanos = now
        t = (t + dt) % 628.318f
        stateTime += dt
        val k = min(1f, dt * 4f)
        wListen += ((if (state == VisualState.LISTENING) 1f else 0f) - wListen) * k
        wThink += ((if (state == VisualState.THINKING) 1f else 0f) - wThink) * k
        wFound += ((if (state == VisualState.FOUND) 1f else 0f) - wFound) * k
        smoothLevel += (level - smoothLevel) * min(1f, dt * 10f)
        level *= (1f - min(1f, dt * 3f))
        pulse = max(0f, pulse - dt * 3f)
        invalidate()
    }

    private fun withAlpha(c: Int, a: Float): Int {
        val v = (a.coerceIn(0f, 1f) * 255f).toInt()
        return Color.argb(v, Color.red(c), Color.green(c), Color.blue(c))
    }

    private fun glowAlpha(): Float {
        var a = 0.28f + 0.07f * sin(t * 1.3f)
        a += wListen * (0.12f + 0.55f * smoothLevel + 0.10f * (0.5f + 0.5f * sin(t * 4f)))
        a += wThink * (0.15f + 0.12f * sin(t * 2.6f))
        a += wFound * (0.20f + 0.08f * sin(t * 2f) + 0.30f * pulse)
        if (state == VisualState.ERROR) {
            a += 0.15f
            if (stateTime in 0.7f..1.1f) a += 0.5f * sin(PI.toFloat() * (stateTime - 0.7f) / 0.4f)
        }
        return a.coerceIn(0f, 0.9f) * 0.8f
    }

    private fun scaleNow(): Float {
        var s = 1f
        s += 0.03f * sin(t * 4f) * wListen
        s += 0.10f * smoothLevel * wListen
        s += 0.07f * pulse
        if (state == VisualState.FOUND && stateTime < 1.1f) s += 0.09f * sin(PI.toFloat() * stateTime / 1.1f)
        if (state == VisualState.ERROR && stateTime < 0.6f) s += 0.05f * sin(PI.toFloat() * stateTime / 0.6f)
        return s
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val ppu = (110f * density) / 236f
        val c = color
        val master = if (state == VisualState.ERROR) 0.35f + 0.65f * min(1f, stateTime) else 1f

        // свечение
        val gr = 100f * density
        glow.shader = RadialGradient(
            cx, cy, gr,
            intArrayOf(withAlpha(c, glowAlpha() * master), withAlpha(c, 0f)),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, gr, glow)

        val sc = scaleNow()
        val rotY = 16f * sin(t * 0.9f) * wThink

        canvas.save()
        canvas.translate(cx, cy)
        if (abs(rotY) > 0.05f) {
            camera.save()
            camera.rotateY(rotY)
            camera.getMatrix(camMatrix)
            camera.restore()
            canvas.concat(camMatrix)
        }
        canvas.scale(ppu * sc, ppu * sc)
        canvas.translate(-130f, -170f)
        val px = 1f / (ppu * sc)

        // тонкое кольцо вокруг (думает)
        if (wThink > 0.02f) {
            ringPaint.color = withAlpha(c, wThink * (0.5f + 0.3f * sin(t * 1.7f)) * master)
            ringPaint.strokeWidth = 1.5f * px
            canvas.drawPath(ringPath, ringPaint)
        }

        // раздвижение граней (ошибка)
        var spread = 0f
        if (state == VisualState.ERROR && stateTime in 0.5f..1.6f) {
            spread = 6f * sin(PI.toFloat() * (stateTime - 0.5f) / 1.1f)
        }

        stroke.strokeWidth = 1.2f * px
        for (i in facets.indices) {
            val f = facets[i]
            canvas.save()
            if (f.quad >= 0 && spread != 0f) canvas.translate(quadDx[f.quad] * spread, quadDy[f.quad] * spread)
            var factor = 1f
            if (f.quad >= 0) {
                factor -= 0.25f * wListen * (0.5f + 0.5f * sin(t * 2.6f + i * 0.9f))
            } else {
                factor -= 0.35f * wThink * (0.5f + 0.5f * sin(t * 3.5f + i * 1.5f))
            }
            fill.color = withAlpha(c, f.alpha * 1.25f * factor * master)
            canvas.drawPath(paths[i], fill)
            if (i == 0) {
                fill.color = withAlpha(Color.WHITE, 0.20f * master)
                canvas.drawPath(paths[i], fill)
            } else if (i == 2) {
                fill.color = withAlpha(Color.WHITE, 0.12f * master)
                canvas.drawPath(paths[i], fill)
            }
            stroke.color = withAlpha(c, 0.9f * master)
            canvas.drawPath(paths[i], stroke)
            canvas.restore()
        }

        // внутренние эффекты, обрезанные по контуру
        canvas.save()
        canvas.clipPath(outer)
        if (wListen > 0.02f) {
            fill.color = withAlpha(0xFF8FE3FF.toInt(), 0.40f * wListen * (0.6f + 0.4f * smoothLevel + 0.4f))
            for (k in 0..2) {
                canvas.save()
                canvas.rotate(28f, 130f, 170f)
                canvas.translate(0f, sin(t * 1.0f + k * 2.1f) * 70f)
                canvas.drawRect(streakX[k], -70f, streakX[k] + streakW[k], 410f, fill)
                canvas.restore()
            }
        }
        if (wThink > 0.02f) {
            fill.color = withAlpha(0xFFFFE9B0.toInt(), 0.9f * wThink)
            canvas.save()
            canvas.rotate(t * 40f, 130f, 170f)
            var p = 0
            while (p < particles.size) {
                canvas.drawCircle(particles[p], particles[p + 1], particles[p + 2], fill)
                p += 3
            }
            canvas.restore()
        }
        canvas.restore()

        // контур
        stroke.strokeWidth = 2f * px
        stroke.color = withAlpha(c, master)
        canvas.drawPath(outer, stroke)

        // волна от светового импульса (нашёл)
        if (state == VisualState.FOUND && stateTime < 1.6f) {
            val k = stateTime / 1.6f
            val s = 0.8f + 1.0f * k
            canvas.save()
            canvas.scale(s, s, 130f, 170f)
            stroke.color = withAlpha(c, 0.9f * (1f - k))
            stroke.strokeWidth = 2f * px / s
            canvas.drawPath(outer, stroke)
            canvas.restore()
        }
        canvas.restore()
    }
}
