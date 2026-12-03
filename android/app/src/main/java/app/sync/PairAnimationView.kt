package app.sync

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator

/**
 * Анимация подключения после сканирования QR:
 * 1) зелёная рамка загорается по краям экрана и сходится к центру в кольцо;
 * 2) кольцо крутится, пока телефон подключается;
 * 3) успех: кольцо замыкается, рисуется галочка, она плавно уходит вверх, появляется «Подключение успешно»;
 *    ошибка: кольцо краснеет, крестик и подсказка.
 */
class PairAnimationView(ctx: Context) : View(ctx) {
    private val green = 0xFF2BD96B.toInt()
    private val red = 0xFFFF5A5F.toInt()
    private val d = resources.displayMetrics.density
    private val R = 42 * d

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = green }
    private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF5F5F7.toInt(); textSize = 21 * d; textAlign = Paint.Align.CENTER; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
    private val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFA3A3AA.toInt(); textSize = 14 * d; textAlign = Paint.Align.CENTER }

    private var t = 0f                 // время с начала, мс
    private var outcomeAt = -1f        // когда пришёл результат
    private var ok = true
    private var host = ""
    private var fade = 1f
    private val clock = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { t = (android.os.SystemClock.uptimeMillis() - start).toFloat(); step(); invalidate() }
    }
    private var start = 0L
    var onDone: (() -> Unit)? = null

    init { isClickable = true }   // пока идёт анимация, нажатия не уходят под неё

    fun startScan() { start = android.os.SystemClock.uptimeMillis(); clock.start() }

    /** Телефон подключился. Ждём, чтобы рамка успела сойтись в кольцо. */
    fun success(pcName: String) { if (outcomeAt < 0) { host = pcName; ok = true; outcomeAt = maxOf(t, 1400f); performHapticFeedback(HapticFeedbackConstants.CONFIRM) } }
    fun fail() { if (outcomeAt < 0) { ok = false; outcomeAt = maxOf(t, 1400f); performHapticFeedback(HapticFeedbackConstants.REJECT) } }
    val waiting get() = outcomeAt < 0

    private fun step() {
        if (outcomeAt < 0) return
        val k = t - outcomeAt
        val end = if (ok) 2600f else 3200f
        if (k > end) fade = 1f - cl((k - end) / 350f)
        if (k > end + 350) { clock.cancel(); (parent as? ViewGroup)?.removeView(this); onDone?.invoke() }
    }

    private fun cl(x: Float) = x.coerceIn(0f, 1f)
    private fun ease(x: Float) = 1f - (1f - cl(x)).let { it * it * it }
    private fun lerp(a: Float, b: Float, x: Float) = a + (b - a) * x

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val cx = w / 2; val cy = h / 2
        c.drawColor(Color.argb((cl(t / 300f) * 0.88f * 255 * fade).toInt(), 0, 0, 0))
        val alpha = (255 * fade).toInt()

        if (t < 900) {   // рамка с краёв к центру
            val e = ease(t / 900f)
            val inset = 6 * d
            val rect = RectF(lerp(inset, cx - R, e), lerp(inset, cy - R, e), lerp(w - inset, cx + R, e), lerp(h - inset, cy + R, e))
            stroke.strokeWidth = lerp(10 * d, 5 * d, e); stroke.color = green; stroke.alpha = alpha
            stroke.setShadowLayer(lerp(22 * d, 10 * d, e), 0f, 0f, green)
            val rr = lerp(34 * d, R, e)
            c.drawRoundRect(rect, rr, rr, stroke)
            return
        }

        val k = if (outcomeAt < 0) -1f else t - outcomeAt
        val lift = if (ok && k >= 0) ease((k - 700) / 500f) else 0f
        val y = cy - 56 * d * lift
        val oval = RectF(cx - R, y - R, cx + R, y + R)
        stroke.strokeWidth = 5 * d; stroke.alpha = alpha

        if (k < 0) {   // ждём подключения: кольцо крутится
            stroke.color = green; stroke.alpha = alpha; stroke.setShadowLayer(10 * d, 0f, 0f, green)
            c.drawArc(oval, (t - 900) * 0.45f - 90, 252f, false, stroke)
            sub.alpha = (cl((t - 900) / 300f) * alpha).toInt()
            c.drawText("Подключаюсь к компьютеру…", cx, cy + R + 40 * d, sub)
            return
        }

        if (ok) {
            val close = ease(k / 300f)
            stroke.color = green; stroke.alpha = alpha; stroke.setShadowLayer(10 * d, 0f, 0f, green)
            c.drawArc(oval, -90f, lerp(252f, 360f, close), false, stroke)
            val chk = ease((k - 300) / 400f)
            if (chk > 0) {
                val p = Path().apply { moveTo(cx - 0.42f * R, y + 0.02f * R); lineTo(cx - 0.12f * R, y + 0.32f * R); lineTo(cx + 0.45f * R, y - 0.30f * R) }
                val pm = PathMeasure(p, false); val part = Path(); pm.getSegment(0f, pm.length * chk, part, true)
                stroke.strokeWidth = 6 * d; c.drawPath(part, stroke)
            }
            val tx = cl((k - 700) / 500f)
            title.alpha = (ease(tx) * alpha).toInt(); sub.alpha = title.alpha
            val ty = cy + 40 * d + (1 - ease(tx)) * 14 * d
            c.drawText("Подключение успешно", cx, ty, title)
            if (host.isNotEmpty()) c.drawText("Компьютер: $host", cx, ty + 26 * d, sub)
        } else {
            val a = ease(k / 300f)
            val shake = (Math.sin(k / 28.0) * 6 * d * (1 - a)).toFloat()
            stroke.color = red; stroke.alpha = alpha; stroke.clearShadowLayer()
            oval.offset(shake, 0f); c.drawOval(oval, stroke)
            stroke.strokeWidth = 6 * d; stroke.alpha = (a * alpha).toInt()
            val s = 0.32f * R
            c.drawLine(cx - s + shake, y - s, cx + s + shake, y + s, stroke); c.drawLine(cx + s + shake, y - s, cx - s + shake, y + s, stroke)
            title.alpha = (a * alpha).toInt(); sub.alpha = title.alpha
            c.drawText("Компьютер не ответил", cx, cy + R + 44 * d, title)
            c.drawText("Проверьте, что Phenix запущен на компьютере", cx, cy + R + 70 * d, sub)
        }
    }

    override fun onDetachedFromWindow() { clock.cancel(); super.onDetachedFromWindow() }
}
