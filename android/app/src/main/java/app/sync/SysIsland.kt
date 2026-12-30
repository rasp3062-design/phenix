package app.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

/**
 * Системный «Суперостров» Xiaomi HyperOS 3: фокус-уведомление с miui.focus.param (протокол 3).
 * Пускать ли приложение в остров, решает сама HyperOS (canShowFocus). Если не пускает, это обычное уведомление.
 * На чистом Android 16 уведомление просится в Live Updates — чип в строке состояния.
 * Все методы вызываются из главного потока (через Island).
 */
object SysIsland {
    private const val CH = "phenix_island"
    private const val ID = 21
    private val GREEN get() = ctx?.let { IslandCfg.color(it) } ?: 0xFF2BD96B.toInt()
    private val main = Handler(Looper.getMainLooper())
    private var ctx: Context? = null
    var enabled = false; private set

    private var online = SyncService.isOnline(); private var pc = "Компьютер"
    private var stats = ""; private var cpu = ""; private var lastStats = 0L; private var last = JSONObject()
    private var cam = false; private var mic = false; private var mirror = false
    private var ev = false; private var evIcon = ""; private var evTitle = ""; private var evText = ""; private var evProg = -1
    private val evEnd = Runnable { ev = false; evProg = -1; post(false) }
    private var appBmp: Bitmap? = null

    // ---------- поддержка ----------
    fun isXiaomi() = Build.MANUFACTURER.orEmpty().let { it.equals("Xiaomi", true) || it.equals("Redmi", true) || it.equals("POCO", true) }

    private fun hasIsland(): Boolean = runCatching {
        Class.forName("android.os.SystemProperties").getDeclaredMethod("getBoolean", String::class.java, Boolean::class.javaPrimitiveType)
            .invoke(null, "persist.sys.feature.island", false) as Boolean
    }.getOrDefault(false)

    private fun protocol(c: Context) = runCatching { Settings.System.getInt(c.contentResolver, "notification_focus_protocol", 0) }.getOrDefault(0)

    /** Разрешила ли HyperOS этому приложению фокус-уведомления (и остров). */
    fun canShowFocus(c: Context): Boolean = isXiaomi() && runCatching {
        val r = c.contentResolver.call(Uri.parse("content://miui.statusbar.notification.public"), "canShowFocus", null,
            Bundle().apply { putString("package", c.packageName) })
        r?.getBoolean("canShowFocus", false) ?: false
    }.getOrDefault(false)

    /** Понятное описание для экрана «Оформление». */
    fun describe(c: Context): String {
        if (!isXiaomi()) return "Это не Xiaomi: системного Суперострова нет. В режиме «HyperOS» будет обычное уведомление, на Android 16 — чип в строке состояния."
        val p = protocol(c); val island = hasIsland(); val ok = canShowFocus(c)
        val os = if (p >= 3) "HyperOS 3" else if (p > 0) "HyperOS (фокус-уведомления v$p)" else "HyperOS"
        return when {
            ok && island -> "$os: системный Суперостров доступен"
            ok -> "$os: фокус-уведомления разрешены, но Суперострова на этой модели нет"
            else -> "$os${if (island) " с Суперостровом" else ""}: Xiaomi пока не пустила Phenix в системный остров (сторонним приложениям его открывает Xiaomi). Можно включить «HyperOS» — вдруг прошивка пустит"
        }
    }

    // ---------- состояние ----------
    fun setEnabled(c: Context, on: Boolean) {
        val app = c.applicationContext
        if (ctx == null) {
            ctx = app
            app.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CH, "Остров HyperOS", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null); enableVibration(false); setShowBadge(false); lockscreenVisibility = Notification.VISIBILITY_PUBLIC })
        }
        if (on == enabled) return
        enabled = on
        if (on) { online = SyncService.isOnline(); post(false) } else { main.removeCallbacks(evEnd); cancel() }
    }

    fun reconfigure() { if (enabled) post(false) }

    fun online(on: Boolean, name: String?) { val ch = on != online; online = on; if (name != null) pc = name; if (ch) post(false) }

    fun stats(m: JSONObject) {
        fun v(k: String) = m.optDouble(k, -1.0).let { if (it < 0) null else it.toInt() }
        cpu = v("cpu")?.let { "$it%" } ?: ""; last = m
        stats = listOfNotNull(v("cpu")?.let { "CPU $it%" }, v("ram")?.let { "RAM $it%" }, v("temp")?.let { "$it°C" }).joinToString(" · ")
        val now = System.currentTimeMillis()
        if (!ev && now - lastStats > 6000) { lastStats = now; post(false) }
    }

    fun live(cam: Boolean?, mic: Boolean?, mirror: Boolean?) {
        cam?.let { this.cam = it }; mic?.let { this.mic = it }; mirror?.let { this.mirror = it }; if (!ev) post(false)
    }

    fun event(icon: String, title: String, text: String, ms: Long) {
        ev = true; evIcon = icon; evTitle = title; evText = text; evProg = -1
        main.removeCallbacks(evEnd); main.postDelayed(evEnd, ms); post(true)
    }

    fun progress(icon: String, title: String, text: String, p: Float) {
        val first = !ev || evProg < 0
        val pr = (p * 100).toInt().coerceIn(0, 100)
        if (!first && pr == evProg) return
        ev = true; evIcon = icon; evTitle = title; evText = text; evProg = pr
        main.removeCallbacks(evEnd); main.postDelayed(evEnd, 12_000); post(first)
    }

    // ---------- уведомление ----------
    private fun cancel() = runCatching { ctx?.getSystemService(NotificationManager::class.java)?.cancel(ID) }

    private fun post(floatUp: Boolean) {
        val c = ctx ?: return
        if (!enabled) return
        if ((!online && !ev) || Remote.visible) { cancel(); return }   // внутри Phenix острова нет
        runCatching { c.getSystemService(NotificationManager::class.java).notify(ID, build(c, floatUp)) }
    }

    private val GLYPH = mapOf("ok" to "✓", "off" to "✕", "down" to "↓", "up" to "↑", "clip" to "📋", "clock" to "⏱", "power" to "⚡", "ring" to "🔔")

    private fun build(c: Context, floatUp: Boolean): Notification {
        val liveTxt = listOfNotNull("камера".takeIf { cam }, "микрофон".takeIf { mic }, "экран".takeIf { mirror }).joinToString(", ")
        val title: String; val content: String; val leftTitle: String; val right: String; val leftBmp: Bitmap
        if (ev) {
            title = evTitle; content = evText; leftTitle = evTitle
            right = if (evProg >= 0) "$evProg%" else GLYPH[evIcon] ?: "•"
            leftBmp = glyph(GLYPH[evIcon] ?: "•", if (evIcon == "off" || evIcon == "power") 0xFFFF5A5F.toInt() else if (evIcon == "ring") 0xFFFF9F0A.toInt() else GREEN)
        } else {
            val pcN = IslandCfg.name(c, pc)
            title = "$pcN на связи"
            content = listOf(stats, if (liveTxt.isEmpty()) "" else "Телефон: $liveTxt").filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "Phenix подключён" }
            leftTitle = pcN; right = IslandCfg.compact(c, online, last).ifEmpty { "●" }; leftBmp = appIcon(c)
        }
        val leftPic = "miui.focus.pic_left"
        val pics = Bundle().apply {
            putParcelable(leftPic, Icon.createWithBitmap(leftBmp))
            putParcelable("miui.focus.pic_app", Icon.createWithBitmap(appIcon(c)))
        }
        val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(c, CH)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title).setContentText(content)
            .setOngoing(online).setOnlyAlertOnce(!floatUp).setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC).setColor(GREEN)
            .setCategory(if (evProg >= 0) Notification.CATEGORY_PROGRESS else Notification.CATEGORY_STATUS)
            .setContentIntent(open)
        if (evProg >= 0) b.setProgress(100, evProg, false)

        val actions = Bundle(); val refs = JSONArray()
        fun act(key: String, name: String, icon: Int, pi: PendingIntent) {
            val a = Notification.Action.Builder(Icon.createWithResource("android", icon), name, pi).build()
            b.addAction(a); actions.putParcelable("miui.focus.action_$key", a)
            refs.put(JSONObject().put("type", 0).put("action", "miui.focus.action_$key").put("actionTitle", name))
        }
        if (ev && evIcon == "ring") act("found", "Нашёл", android.R.drawable.ic_lock_silent_mode, IslandAction.pi(c, "ring", 31))
        else if (!ev && online) {
            // системный остров показывает до 3 кнопок — первые три из «Изменить остров»
            for ((i, k) in IslandCfg.buttons(c).take(3).withIndex()) {
                val icon = when (k) { "lock" -> android.R.drawable.ic_lock_lock; "sleep" -> android.R.drawable.ic_lock_idle_low_battery; "play" -> android.R.drawable.ic_media_pause
                    "next" -> android.R.drawable.ic_media_next; "mute" -> android.R.drawable.ic_lock_silent_mode; else -> android.R.drawable.ic_menu_view }
                val pi = if (k in setOf("screen", "open", "pad")) PendingIntent.getActivity(c, 34 + i,
                    Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).apply { if (k != "open") putExtra("open", if (k == "screen") "pcscreen" else k) },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) else IslandAction.pi(c, k, 32 + i)
                act(k, IslandCfg.ALL[k]!!, icon, pi)
            }
        }

        // ---- фокус-уведомление HyperOS, протокол 3 ----
        val left = JSONObject().put("type", 1).put("picInfo", JSONObject().put("type", 1).put("pic", leftPic))
            .put("textInfo", JSONObject().put("title", cut(leftTitle, 18)))
        val rightJ = JSONObject().put("type", 2).put("textInfo", JSONObject().put("title", right).put("narrowFont", true).put("showHighlightColor", true))
        val island = JSONObject().put("islandProperty", 1).put("islandPriority", 2).put("highlightColor", IslandCfg.hex(c))
            .put("bigIslandArea", JSONObject().put("imageTextInfoLeft", left).put("imageTextInfoRight", rightJ))
            .put("smallIslandArea", JSONObject().put("picInfo", JSONObject().put("type", 1).put("pic", leftPic)))
        if (ev) island.put("islandTimeout", 6)
        val p = JSONObject().put("protocol", 3).put("business", "phenix").put("updatable", true)
            .put("ticker", title).put("tickerPic", "miui.focus.pic_app").put("aodTitle", title).put("aodPic", leftPic)
            .put("enableFloat", floatUp).put("islandFirstFloat", floatUp).put("isShowNotification", true).put("timeout", 720)
            .put("param_island", island)
            .put("baseInfo", JSONObject().put("type", 1).put("title", title).put("content", content.ifEmpty { " " }).put("colorTitle", "#FFFFFF"))
        if (evProg >= 0) p.put("progressInfo", JSONObject().put("progress", evProg).put("colorProgress", IslandCfg.hex(c)).put("colorProgressEnd", IslandCfg.hex(c)))
        if (refs.length() > 0) p.put("actions", refs)

        b.addExtras(Bundle().apply {
            putBundle("miui.focus.pics", pics)
            if (!actions.isEmpty) putBundle("miui.focus.actions", actions)
            putBoolean("android.requestPromotedOngoing", online)          // Android 16 Live Updates
            putCharSequence("android.shortCriticalText", cut(if (right.length <= 6) right else leftTitle, 7))
        })
        return b.build().also { it.extras.putString("miui.focus.param", JSONObject().put("param_v2", p).toString()) }
    }

    private fun cut(s: String, n: Int) = s.replace('\n', ' ').let { if (it.length > n) it.take(n - 1) + "…" else it }

    private fun appIcon(c: Context): Bitmap = appBmp ?: run {
        val s = 128; val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888); val cv = Canvas(bmp)
        runCatching { c.packageManager.getApplicationIcon(c.packageName).apply { setBounds(0, 0, s, s); draw(cv) } }
            .onFailure { cv.drawCircle(s / 2f, s / 2f, s / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GREEN }) }
        bmp.also { appBmp = it }
    }

    private fun glyph(g: String, col: Int): Bitmap {
        val s = 128; val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888); val cv = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col; alpha = 60 }
        cv.drawCircle(s / 2f, s / 2f, s / 2f, p)
        p.color = col; p.textSize = s * 0.52f; p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.DEFAULT_BOLD
        val fm = p.fontMetrics
        cv.drawText(g, s / 2f, s / 2f - (fm.ascent + fm.descent) / 2, p)
        return bmp
    }
}

/** Кнопки системного острова: блокировка и сон ПК, «Нашёл» при поиске телефона. */
class IslandAction : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.getStringExtra("a")) {
            "lock", "sleep", "play", "next", "mute" -> IslandCfg.run(c, i.getStringExtra("a")!!)   // шаги команды остров покажет сам (Island.cmd)
            "ring" -> Phone.stopRing(c)
        }
    }
    companion object {
        fun pi(c: Context, a: String, req: Int): PendingIntent = PendingIntent.getBroadcast(c, req,
            Intent(c, IslandAction::class.java).putExtra("a", a), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
