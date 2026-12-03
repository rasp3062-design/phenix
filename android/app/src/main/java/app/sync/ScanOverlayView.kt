package app.sync

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.view.View
import android.view.animation.LinearInterpolator

/** Рамка сканера: затемнение с прозрачным окном, светящиеся уголки и бегущая линия. */
class ScanOverlayView(ctx: Context, private val accent: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val dim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB8000000.toInt() }
    private val corner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 5 * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        color = accent; setShadowLayer(10 * d, 0f, 0f, accent)
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 3 * d; strokeCap = Paint.Cap.ROUND }
    val box = RectF()
    private var phase = 0f
    private var done = 0f          // 0..1 — анимация «код найден»
    private val loop = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2400; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); loop.start() }
    override fun onDetachedFromWindow() { loop.cancel(); super.onDetachedFromWindow() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val s = minOf(w, h) * 0.68f
        val cx = w / 2f; val cy = h * 0.46f
        box.set(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2)
    }

    /** Код найден: уголки вспыхивают и сжимаются к центру. */
    fun found(then: () -> Unit) {
        loop.cancel()
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420
            addUpdateListener { done = it.animatedValue as Float; invalidate() }
            start()
        }
        postDelayed(then, 460)
    }

    override fun onDraw(c: Canvas) {
        val r = 28 * d
        val shrink = done * box.width() * 0.18f
        val b = RectF(box.left + shrink, box.top + shrink, box.right - shrink, box.bottom - shrink)

        // затемнение вокруг окна
        val p = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
            addRoundRect(box, r, r, Path.Direction.CW)
        }
        c.drawPath(p, dim)

        // уголки
        val len = 38 * d
        corner.strokeWidth = (5 + 2 * done) * d
        fun cornerPath(x: Float, y: Float, sx: Float, sy: Float) = Path().apply {
            moveTo(x, y + sy * len); lineTo(x, y + sy * r)
            quadTo(x, y, x + sx * r, y); lineTo(x + sx * len, y)
        }
        c.drawPath(cornerPath(b.left, b.top, 1f, 1f), corner)
        c.drawPath(cornerPath(b.right, b.top, -1f, 1f), corner)
        c.drawPath(cornerPath(b.left, b.bottom, 1f, -1f), corner)
        c.drawPath(cornerPath(b.right, b.bottom, -1f, -1f), corner)

        // бегущая линия (туда и обратно)
        if (done == 0f) {
            val t = if (phase < 0.5f) phase * 2 else (1 - phase) * 2
            val e = t * t * (3 - 2 * t)
            val y = box.top + 22 * d + (box.height() - 44 * d) * e
            val x0 = box.left + 22 * d; val x1 = box.right - 22 * d
            line.shader = LinearGradient(x0, y, x1, y, intArrayOf(0x00FFFFFF and accent, accent, 0x00FFFFFF and accent), null, Shader.TileMode.CLAMP)
            line.setShadowLayer(8 * d, 0f, 0f, accent)
            c.drawLine(x0, y, x1, y, line)
        }
    }
}
