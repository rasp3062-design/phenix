package app.sync

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/**
 * Динамический остров поверх всех приложений — вокруг фронтальной камеры, как на iPhone.
 * В покое: маленькая чёрная капсула (связь с ПК и загрузка процессора).
 * События (файл, команда, буфер, камера, микрофон) раскрывают его на пару секунд.
 * Нажатие — большая карточка: показатели ПК и быстрые кнопки. Долгое нажатие — открыть Phenix.
 * Если включено «Управление Phenix» (спец. возможности), остров рисуется над строкой состояния.
 */
object Island {
    private val main = Handler(Looper.getMainLooper())
    private var view: IslandView? = null
    private var wm: WindowManager? = null
    private var lp: WindowManager.LayoutParams? = null
    private var host: Context? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("phonesync", Context.MODE_PRIVATE)

    /** Какой остров показывать: auto — системный HyperOS, если Xiaomi пускает, иначе свой; system; own; both; off. */
    fun mode(ctx: Context): String = prefs(ctx).getString("island_mode", null) ?: if (prefs(ctx).getBoolean("island", true)) "auto" else "off"
    fun setMode(ctx: Context, m: String) { prefs(ctx).edit().putString("island_mode", m).putBoolean("island", m != "off").apply(); hyper = null }
    @Volatile private var hyper: Boolean? = null
    private fun hyperOk(ctx: Context) = hyper ?: SysIsland.canShowFocus(ctx).also { hyper = it }
    fun useOwn(ctx: Context) = when (mode(ctx)) { "own", "both" -> true; "auto" -> !hyperOk(ctx); else -> false }
    fun useSys(ctx: Context) = when (mode(ctx)) { "system", "both" -> true; "auto" -> hyperOk(ctx); else -> false }
    private fun paired(ctx: Context) = prefs(ctx).contains("pairing")

    /** «Управление Phenix» рисует поверх экрана само, отдельное разрешение ему не нужно. */
    fun allowed(ctx: Context) = Settings.canDrawOverlays(ctx) || PhenixAccess.service() != null
    fun enabled(ctx: Context) = useOwn(ctx) && allowed(ctx) && paired(ctx)

    /** Показать, убрать или пересоздать остров (после смены настроек или включения спец. возможностей). */
    fun refresh(ctx: Context) = main.post {
        val app = ctx.applicationContext
        hyper = null
        SysIsland.setEnabled(app, useSys(app) && paired(app))
        SysIsland.reconfigure()   // пока Phenix открыт, остров спрятан (и системный, и свой), вне приложения — снова на месте
        val want = enabled(app) && !Remote.visible
        val acc = PhenixAccess.service()
        val ctxToUse: Context = acc ?: app
        if (!want) { detach(); return@post }
        if (view != null && host === ctxToUse) return@post
        detach()
        runCatching { attach(ctxToUse, acc != null) }.onFailure { detach() }
    }

    private fun attach(ctx: Context, aboveStatusBar: Boolean) {
        val w = ctx.getSystemService(WindowManager::class.java)
        val v = IslandView(ctx)
        val p = WindowManager.LayoutParams(1, 1,
            if (aboveStatusBar) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            title = "Phenix Island"
        }
        wm = w; lp = p; view = v; host = ctx
        v.place = { width, height -> runCatching { p.width = width; p.height = height; p.x = v.cx - width / 2; p.y = v.topY; w.updateViewLayout(v, p) } }
        w.addView(v, p)
        v.start()
    }

    private fun detach() {
        view?.let { v -> runCatching { wm?.removeViewImmediate(v) } }
        view = null; wm = null; lp = null; host = null
    }

    /** Новые настройки острова из «Изменить остров». */
    fun reconfigure(ctx: Context) = main.post { view?.reconfigure(); SysIsland.reconfigure() }

    /** Пробное событие сразу после выбора режима — видно, что системный остров работает, даже без компьютера. */
    fun preview(ctx: Context) = main.post {
        if (!SysIsland.enabled) return@post
        SysIsland.event("ok", "Остров HyperOS включён", if (SyncService.isOnline()) "Здесь будут события компьютера" else "Компьютер не на связи — остров появится, когда он подключится", 5000)
    }

    // ---------- события ----------
    fun online(on: Boolean, name: String? = null) = main.post {
        SysIsland.online(on, name)
        if (SysIsland.enabled) SysIsland.event(if (on) "ok" else "off", if (on) "Компьютер на связи" else "Компьютер отключился", if (on) name.orEmpty() else "Связь вернётся сама", 2500)
        view?.apply { online = on; if (name != null) this.name = name; if (on) show("ok", "Компьютер на связи", this.name, 2200) else show("off", "Компьютер отключился", "Связь вернётся сама", 2500) } }
    fun status(m: JSONObject) = main.post { SysIsland.stats(m); view?.apply { stats = m; if (mode == IslandView.Mode.COMPACT || mode == IslandView.Mode.EXPANDED) invalidate() } }
    fun show(icon: String, title: String, sub: String = "", ms: Long = 2600) = main.post {
        if (SysIsland.enabled) SysIsland.event(icon, title, sub, ms); view?.show(icon, title, sub, ms) }
    fun progress(icon: String, title: String, sub: String, p: Float) = main.post {
        if (SysIsland.enabled) SysIsland.progress(icon, title, sub, p); view?.progress(icon, title, sub, p) }
    fun live(cam: Boolean? = null, mic: Boolean? = null, mirror: Boolean? = null) = main.post {
        SysIsland.live(cam, mic, mirror)
        view?.apply { cam?.let { this.cam = it }; mic?.let { this.mic = it }; mirror?.let { this.mirror = it }; relayout() }
    }
    fun cmd(a: String, stage: String, err: String) {
        val n = mapOf("lock" to "Блокировка", "sleep" to "Сон", "restart" to "Перезагрузка", "shutdown" to "Выключение", "cancel" to "Отмена")[a] ?: "Команда"
        if (a == "cancel") {
            if (stage == "done") show("ok", "Выключение отменено", "") else if (stage == "failed") show("off", "Отменять нечего", "Компьютер не выключается", 3000)
            return
        }
        when (stage) {
            "accepted" -> show("ok", "$n: компьютер получил", "")
            "scheduled" -> show("clock", "$n через 15 секунд", "Можно отменить в Phenix", 4000)
            "going_down" -> show("power", if (a == "restart") "Компьютер перезагружается" else "Компьютер выключается", "Связь вернётся сама", 4000)
            "done" -> show("ok", if (a == "restart") "Перезагрузка завершена" else if (a == "shutdown") "Компьютер выключен" else "$n: выполнено", "")
            "failed" -> show("off", "$n не выполнена", err, 4000)
        }
    }
}

class IslandView(ctx: Context) : View(ctx) {
    enum class Mode { COMPACT, ACTIVITY, EXPANDED }
    private val d = resources.displayMetrics.density
    private var acc = IslandCfg.color(ctx)
    var place: (Int, Int) -> Unit = { _, _ -> }
    var mode = Mode.COMPACT
    var online = SyncService.isOnline(); var name = "Компьютер"; var stats = JSONObject()
    var cam = false; var mic = false; var mirror = false
    private var icon = ""; private var title = ""; private var sub = ""; private var prog = -1f
    private var curW = 0f; private var curH = 0f; private var anim: ValueAnimator? = null
    private var alphaC = 1f
    var cx = 0; var topY = 0
    private var hole = RectF()
    private val back = Runnable { collapse() }

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF5F5F7.toInt(); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val subP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFA3A3AA.toInt(); typeface = Typeface.DEFAULT }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val icP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = acc }
    /** Перечитать настройки острова (цвет, название, кнопки). */
    fun reconfigure() { acc = IslandCfg.color(context); relayout(); invalidate() }
    private val btnRects = mutableListOf<Pair<RectF, String>>()

    fun start() {
        val wm = context.getSystemService(WindowManager::class.java)
        val metrics = wm.maximumWindowMetrics
        val cut = metrics.windowInsets.displayCutout?.boundingRects?.firstOrNull { it.top <= 4 }
        if (cut != null && cut.width() < metrics.bounds.width() / 3) {
            hole = RectF(cut); cx = cut.centerX(); topY = max(0, cut.top - (4 * d).toInt())
        } else { cx = metrics.bounds.width() / 2; topY = (6 * d).toInt() }
        val (w, h) = target(); curW = w; curH = h; place(w.toInt() + 2, h.toInt() + 2); invalidate()
    }

    private fun compactSize(): Pair<Float, Float> {
        val h = max(hole.height() + 8 * d, 32 * d)
        val extra = (if (cam) 1 else 0) + (if (mic) 1 else 0) + (if (mirror) 1 else 0)
        return Pair(max(hole.width() + 104 * d, 132 * d) + extra * 12 * d, h)
    }
    private fun target(): Pair<Float, Float> {
        val sw = resources.displayMetrics.widthPixels
        return when (mode) {
            Mode.COMPACT -> compactSize()
            Mode.ACTIVITY -> Pair(min(sw - 20 * d, 360 * d), max(compactSize().second + 26 * d, 60 * d))
            Mode.EXPANDED -> Pair(min(sw - 20 * d, 380 * d), 196 * d)
        }
    }

    private fun go(m: Mode) {
        if (m == mode && anim == null) { relayout(); return }
        mode = m; relayout()
    }

    /** Плавно меняет размер капсулы с «пружиной». Окно на время анимации — по большему из размеров. */
    fun relayout() {
        val (tw, th) = target(); val fw = curW; val fh = curH
        anim?.cancel()
        place(max(fw, tw).toInt() + 2, max(fh, th).toInt() + 2)
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 460; interpolator = OvershootInterpolator(1.15f)
            addUpdateListener { val t = it.animatedValue as Float; curW = fw + (tw - fw) * t; curH = fh + (th - fh) * t; alphaC = min(1f, it.animatedFraction * 1.6f); invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { if (anim === a) { anim = null; place(tw.toInt() + 2, th.toInt() + 2) } }
            })
            start()
        }
    }

    fun show(icon: String, title: String, sub: String, ms: Long) {
        if (mode == Mode.EXPANDED) return
        this.icon = icon; this.title = title; this.sub = sub; prog = -1f
        removeCallbacks(back); go(Mode.ACTIVITY); postDelayed(back, ms)
    }
    fun progress(icon: String, title: String, sub: String, p: Float) {
        if (mode == Mode.EXPANDED) return
        this.icon = icon; this.title = title; this.sub = sub; prog = p.coerceIn(0f, 1f)
        removeCallbacks(back)
        if (mode != Mode.ACTIVITY) go(Mode.ACTIVITY) else invalidate()
        postDelayed(back, 8000)
    }
    private fun collapse() { removeCallbacks(back); go(Mode.COMPACT) }

    // ---------- рисование ----------
    override fun onDraw(c: Canvas) {
        val l = (width - curW) / 2f
        val r = min(curH / 2f, if (mode == Mode.EXPANDED) 34 * d else curH / 2f)
        c.drawRoundRect(l, 0f, l + curW, curH, r, r, bg)
        val a = (alphaC * 255).toInt()
        c.save(); c.clipRect(l, 0f, l + curW, curH)
        when (mode) {
            Mode.COMPACT -> drawCompact(c, l, a)
            Mode.ACTIVITY -> drawActivity(c, l, a)
            Mode.EXPANDED -> drawExpanded(c, l, a)
        }
        c.restore()
    }

    private fun drawCompact(c: Canvas, l: Float, a: Int) {
        val cy = curH / 2f
        dot.color = if (online) acc else 0xFFFF5A5F.toInt(); dot.alpha = a
        c.drawCircle(l + 16 * d, cy, 4.5f * d, dot)
        var x = l + 28 * d
        for ((on, col) in listOf(cam to 0xFF2BD96B.toInt(), mic to 0xFFFF9F0A.toInt(), mirror to 0xFF0A84FF.toInt())) if (on) {
            dot.color = col; dot.alpha = a; c.drawCircle(x, cy, 3.5f * d, dot); x += 12 * d
        }
        txt.textSize = 13 * d; txt.alpha = a
        val s = IslandCfg.compact(context, online, stats)
        c.drawText(s, l + curW - 14 * d - txt.measureText(s), cy + 4.5f * d, txt)
    }

    private fun drawIcon(c: Canvas, kind: String, cx: Float, cy: Float, s: Float, a: Int) {
        icP.strokeWidth = 2.2f * d; icP.alpha = a
        icP.color = when (kind) { "off" -> 0xFFFF5A5F.toInt(); "power" -> 0xFFFF5A5F.toInt(); "ring" -> 0xFFFF9F0A.toInt(); else -> acc }
        val bgc = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = icP.color; alpha = (a * 0.18f).toInt() }
        c.drawCircle(cx, cy, s, bgc)
        val p = Path(); val u = s / 12f
        when (kind) {
            "ok" -> { p.moveTo(cx - 5 * u, cy); p.lineTo(cx - 1.5f * u, cy + 4 * u); p.lineTo(cx + 5.5f * u, cy - 4 * u) }
            "off" -> { p.moveTo(cx - 4 * u, cy - 4 * u); p.lineTo(cx + 4 * u, cy + 4 * u); p.moveTo(cx + 4 * u, cy - 4 * u); p.lineTo(cx - 4 * u, cy + 4 * u) }
            "down" -> { p.moveTo(cx, cy - 5 * u); p.lineTo(cx, cy + 4 * u); p.moveTo(cx - 4 * u, cy); p.lineTo(cx, cy + 4 * u); p.lineTo(cx + 4 * u, cy) }
            "up" -> { p.moveTo(cx, cy + 5 * u); p.lineTo(cx, cy - 4 * u); p.moveTo(cx - 4 * u, cy); p.lineTo(cx, cy - 4 * u); p.lineTo(cx + 4 * u, cy) }
            "clip" -> { p.addRoundRect(cx - 4 * u, cy - 4 * u, cx + 4 * u, cy + 5 * u, 1.5f * u, 1.5f * u, Path.Direction.CW); p.moveTo(cx - 2 * u, cy - 5.5f * u); p.lineTo(cx + 2 * u, cy - 5.5f * u) }
            "clock" -> { p.addCircle(cx, cy, 5.5f * u, Path.Direction.CW); p.moveTo(cx, cy - 3 * u); p.lineTo(cx, cy); p.lineTo(cx + 2.5f * u, cy + 1.5f * u) }
            "power" -> { p.moveTo(cx, cy - 6 * u); p.lineTo(cx, cy - 1 * u); p.addArc(cx - 5 * u, cy - 4 * u, cx + 5 * u, cy + 6 * u, -60f, 300f) }
            "ring" -> { p.moveTo(cx - 5 * u, cy + 3 * u); p.lineTo(cx + 5 * u, cy + 3 * u); p.moveTo(cx - 4 * u, cy + 3 * u); p.lineTo(cx - 4 * u, cy - 1 * u); p.addArc(cx - 4 * u, cy - 5 * u, cx + 4 * u, cy + 3 * u, 180f, 180f); p.moveTo(cx + 4 * u, cy - 1 * u); p.lineTo(cx + 4 * u, cy + 3 * u) }
            else -> p.addCircle(cx, cy, 3 * u, Path.Direction.CW)
        }
        c.drawPath(p, icP)
    }

    private fun drawActivity(c: Canvas, l: Float, a: Int) {
        val cy = curH / 2f + (if (hole.height() > 0) 0f else 0f)
        val s = min(18 * d, curH / 2f - 8 * d)
        drawIcon(c, icon, l + 14 * d + s, cy, s, a)
        val tx = l + 24 * d + 2 * s
        val maxW = curW - (tx - l) - (if (prog >= 0) 50 * d else 16 * d)
        txt.textSize = 14.5f * d; txt.alpha = a; subP.textSize = 12.5f * d; subP.alpha = a
        val tt = TextUtilsEllipsize(title, txt, maxW); val st = TextUtilsEllipsize(sub, subP, maxW)
        if (st.isEmpty()) c.drawText(tt, tx, cy + 5 * d, txt)
        else { c.drawText(tt, tx, cy - 2 * d, txt); c.drawText(st, tx, cy + 15 * d, subP) }
        if (prog >= 0) {
            val rr = 13 * d; val rx = l + curW - 18 * d - rr
            ring.strokeWidth = 3.5f * d; ring.color = 0xFF2F2F34.toInt(); ring.alpha = a; c.drawCircle(rx, cy, rr, ring)
            ring.color = acc; ring.alpha = a; c.drawArc(rx - rr, cy - rr, rx + rr, cy + rr, -90f, 360f * prog, false, ring)
        }
    }

    private fun drawExpanded(c: Canvas, l: Float, a: Int) {
        val pad = 20 * d; var y = 30 * d + max(0f, hole.height() - 10 * d)
        txt.textSize = 16 * d; txt.alpha = a; subP.textSize = 12.5f * d; subP.alpha = a
        dot.color = if (online) acc else 0xFFFF5A5F.toInt(); dot.alpha = a
        c.drawCircle(l + pad + 4 * d, y - 5 * d, 4.5f * d, dot)
        c.drawText(TextUtilsEllipsize(IslandCfg.name(context, name), txt, curW / 2), l + pad + 16 * d, y, txt)
        val st = if (online) "на связи" else "нет связи"
        c.drawText(st, l + curW - pad - subP.measureText(st), y, subP)
        // кольца
        y += 18 * d
        val items = listOf("cpu" to "CPU", "ram" to "RAM", "disk" to "Диск", "temp" to "°C")
        val cw = (curW - 2 * pad) / 4; val rr = 19 * d
        for ((i, it) in items.withIndex()) {
            val x = l + pad + cw * i + cw / 2; val ccy = y + rr + 2 * d
            val v = stats.optDouble(it.first, Double.NaN)
            ring.strokeWidth = 4 * d; ring.color = 0xFF2F2F34.toInt(); ring.alpha = a; c.drawCircle(x, ccy, rr, ring)
            if (!v.isNaN()) { ring.color = if (v > 88) 0xFFFF5A5F.toInt() else acc; ring.alpha = a; c.drawArc(x - rr, ccy - rr, x + rr, ccy + rr, -90f, 360f * (v / 100).toFloat().coerceIn(0f, 1f), false, ring) }
            txt.textSize = 12 * d; val vs = if (v.isNaN()) "—" else v.toInt().toString(); c.drawText(vs, x - txt.measureText(vs) / 2, ccy + 4 * d, txt)
            subP.textSize = 11 * d; c.drawText(it.second, x - subP.measureText(it.second) / 2, ccy + rr + 15 * d, subP)
        }
        // кнопки
        btnRects.clear()
        val btns = IslandCfg.buttons(context).map { it to IslandCfg.ALL[it]!! }
        if (btns.isEmpty()) return
        val by = curH - 50 * d; val bh = 38 * d; val bw = (curW - 2 * pad - (btns.size - 1) * 8 * d) / btns.size
        val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1E1E21.toInt(); alpha = a }
        txt.textSize = 13 * d
        for ((i, b) in btns.withIndex()) {
            val bx = l + pad + i * (bw + 8 * d); val rect = RectF(bx, by, bx + bw, by + bh)
            c.drawRoundRect(rect, bh / 2, bh / 2, bp)
            c.drawText(b.second, rect.centerX() - txt.measureText(b.second) / 2, rect.centerY() + 4.5f * d, txt)
            btnRects += rect to b.first
        }
    }

    @Suppress("FunctionName")
    private fun TextUtilsEllipsize(s: String, p: Paint, w: Float): String {
        if (p.measureText(s) <= w) return s
        var e = s.length
        while (e > 0 && p.measureText(s, 0, e) + p.measureText("…") > w) e--
        return s.substring(0, e) + "…"
    }

    // ---------- касания ----------
    private val longPress = Runnable { openApp(null); performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val l = (width - curW) / 2f
        when (e.actionMasked) {
            MotionEvent.ACTION_OUTSIDE -> { if (mode == Mode.EXPANDED) collapse(); return false }
            MotionEvent.ACTION_DOWN -> {
                if (e.x < l || e.x > l + curW || e.y > curH) return false
                if (mode != Mode.EXPANDED) postDelayed(longPress, 500)
                return true
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                if (mode == Mode.EXPANDED) {
                    val hit = btnRects.firstOrNull { it.first.contains(e.x, e.y) }?.second
                    if (hit != null) { IslandCfg.run(context, hit); performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM) }
                    collapse()
                } else if (icon == "ring" && mode == Mode.ACTIVITY) { Phone.stopRing(context); collapse() }
                else { removeCallbacks(back); performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); go(Mode.EXPANDED) }
                return true
            }
            MotionEvent.ACTION_CANCEL -> removeCallbacks(longPress)
        }
        return true
    }

    private fun openApp(view: String?) = IslandCfg.open(context, view)
}
