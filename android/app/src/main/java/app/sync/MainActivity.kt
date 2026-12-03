package app.sync

import android.animation.ValueAnimator
import android.app.Activity
import android.content.*
import android.net.Uri
import android.os.*
import android.provider.OpenableColumns
import android.view.*
import android.view.animation.OvershootInterpolator
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.android.material.card.MaterialCardView
import com.google.android.material.snackbar.Snackbar
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {
    private lateinit var island: MaterialCardView
    private lateinit var islandDot: View
    private lateinit var islandText: TextView
    private lateinit var pcName: TextView; private lateinit var pcStatus: TextView
    private lateinit var statCpu: TextView; private lateinit var statRam: TextView
    private lateinit var statBat: TextView
    private lateinit var filesList: LinearLayout; private lateinit var filesEmpty: TextView
    private lateinit var clipText: EditText
    private val files = mutableListOf<ReceivedFile>()
    private val PICK_FILE = 42; private val PICK_QR = 43
    private var receiver: BroadcastReceiver? = null
    private val PREFS = "phonesync"
    private val islandW0 = 420; private val islandW1 = 1100   // dp * 3 ≈ px

    data class ReceivedFile(val name: String, val path: String, val size: Long)

    // ---------- Подстройка под экран: макет рассчитан на ширину 392 dp ----------
    override fun attachBaseContext(base: Context) = super.attachBaseContext(Screen.fit(base))

    // ---------- Оформление ----------
    data class Palette(val name: String, val bg: Int, val card: Int, val metric: Int, val text: Int, val sub: Int, val line: Int, val light: Boolean)
    private val palettes = listOf(
        Palette("Графит", 0xFF121214.toInt(), 0xFF1E1E21.toInt(), 0xFF2A2A2E.toInt(), 0xFFF5F5F7.toInt(), 0xFFA3A3AA.toInt(), 0xFF2F2F34.toInt(), false),
        Palette("Чёрная", 0xFF000000.toInt(), 0xFF141416.toInt(), 0xFF222225.toInt(), 0xFFF5F5F7.toInt(), 0xFFA3A3AA.toInt(), 0xFF26262A.toInt(), false),
        Palette("Светлая", 0xFFEEEEF2.toInt(), 0xFFFFFFFF.toInt(), 0xFFEDEDF1.toInt(), 0xFF121214.toInt(), 0xFF5C5C64.toInt(), 0xFFE2E2E8.toInt(), true))
    private val accents = listOf(0xFF2BD96B.toInt(), 0xFF0A84FF.toInt(), 0xFFFF9F0A.toInt(), 0xFFBF5AF2.toInt(), 0xFFFF375F.toInt())
    private val radii = listOf("Мягкие" to 28, "Средние" to 18, "Строгие" to 10)
    private val prefsUi get() = getSharedPreferences("ui", MODE_PRIVATE)
    private val pal get() = palettes[prefsUi.getInt("theme", 0).coerceIn(0, palettes.lastIndex)]
    private val accent get() = accents[prefsUi.getInt("accent", 0).coerceIn(0, accents.lastIndex)]
    private val radiusDp get() = radii[prefsUi.getInt("radius", 0).coerceIn(0, radii.lastIndex)].second
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun round(color: Int, r: Int) = android.graphics.drawable.GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }

    private fun applyTheme() {
        val p = pal; val a = accent; val r = radiusDp
        findViewById<View>(R.id.root).setBackgroundColor(p.bg)
        window.statusBarColor = p.bg; window.navigationBarColor = p.bg
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = p.light; isAppearanceLightNavigationBars = p.light
        }
        fun walk(v: View) {
            when {
                v.id == R.id.island -> return
                v is com.google.android.material.button.MaterialButton -> {
                    val primary = v.tag == "primary"; val danger = v.tag == "danger"
                    v.backgroundTintList = android.content.res.ColorStateList.valueOf(if (primary) a else p.card)
                    v.setTextColor(if (primary) 0xFF0B0B0C.toInt() else if (danger) 0xFFFF6B6B.toInt() else p.text)
                    v.strokeColor = android.content.res.ColorStateList.valueOf(if (primary) a else if (danger) 0x66FF5A5F else p.line)
                    v.cornerRadius = dp((r - 6).coerceAtLeast(8))
                    return
                }
                v is com.google.android.material.card.MaterialCardView -> {
                    v.setCardBackgroundColor(p.card); v.radius = dp(r).toFloat(); v.strokeColor = p.line
                }
                v is EditText -> { v.setTextColor(p.text); v.setHintTextColor(p.sub); v.background = round(p.metric, (r - 10).coerceAtLeast(6)) }
                v is TextView -> v.setTextColor(if (v.tag == "title") p.text else p.sub)
                v.tag == "metric" -> v.background = round(p.metric, (r - 10).coerceAtLeast(6))
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(findViewById(R.id.root))
        buildDesign()
    }

    /** Кнопки оформления: тема, цвет акцента, скругление. */
    private fun buildDesign() {
        val box = findViewById<LinearLayout>(R.id.designBox); box.removeAllViews()
        val p = pal
        fun row(title: String, items: List<View>) {
            box.addView(TextView(this).apply { text = title; textSize = 13f; setTextColor(p.sub); setPadding(dp(2), dp(6), 0, dp(6)) })
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            items.forEach { r.addView(it, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6) }) }
            box.addView(r)
        }
        fun chip(label: String, selected: Boolean, onClick: () -> Unit) = TextView(this).apply {
            text = label; textSize = 14f; gravity = android.view.Gravity.CENTER
            setTextColor(if (selected) p.text else p.sub)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(if (selected) (accent and 0x00FFFFFF) or 0x33000000 else p.metric)
                cornerRadius = dp(14).toFloat(); if (selected) setStroke(dp(2), accent)
            }
            setOnClickListener { onClick(); applyTheme() }
        }
        val ui = prefsUi
        row("Тема", palettes.mapIndexed { i, t -> chip(t.name, ui.getInt("theme", 0) == i) { ui.edit().putInt("theme", i).apply() } })
        row("Цвет акцента", accents.mapIndexed { i, c -> View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(c); cornerRadius = dp(14).toFloat(); if (ui.getInt("accent", 0) == i) setStroke(dp(3), p.text)
            }
            contentDescription = "Цвет акцента ${i + 1}"
            setOnClickListener { ui.edit().putInt("accent", i).apply(); applyTheme() }
        } })
        row("Скругление", radii.mapIndexed { i, (n, _) -> chip(n, ui.getInt("radius", 0) == i) { ui.edit().putInt("radius", i).apply() } })
    }

    // ---------- До подключения — только подключение и оформление ----------
    private var pairAnim: PairAnimationView? = null
    private var shownOnline: Boolean? = null
    private fun showArea(online: Boolean) {
        if (shownOnline == online) return
        shownOnline = online
        val show = findViewById<View>(if (online) R.id.connectedArea else R.id.setupArea)
        val hide = findViewById<View>(if (online) R.id.setupArea else R.id.connectedArea)
        hide.visibility = View.GONE
        show.alpha = 0f; show.translationY = dp(16).toFloat(); show.visibility = View.VISIBLE
        show.animate().alpha(1f).translationY(0f).setDuration(350).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        val paired = getSharedPreferences(PREFS, MODE_PRIVATE).contains("pairing")
        if (!online) {
            findViewById<TextView>(R.id.setupTitle).text = if (paired) "Ищу компьютер…" else "Подключите компьютер"
            findViewById<TextView>(R.id.setupSub).text = if (paired)
                "Проверьте, что Phenix запущен на компьютере (значок у часов). Управление появится, как только связь восстановится."
            else "Установите Phenix на компьютер и отсканируйте QR-код. Управление появится после подключения."
            findViewById<com.google.android.material.button.MaterialButton>(R.id.btnPair).text = if (paired) "Подключить заново (QR)" else "Сканировать QR-код"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        applyTheme()
        showArea(SyncService.isOnline())

        island = findViewById(R.id.island); islandDot = findViewById(R.id.islandDot)
        islandText = findViewById(R.id.islandText); pcName = findViewById(R.id.pcName)
        pcStatus = findViewById(R.id.pcStatus); statCpu = findViewById(R.id.statCpu)
        statRam = findViewById(R.id.statRam); statBat = findViewById(R.id.statBat)
        filesList = findViewById(R.id.filesList); filesEmpty = findViewById(R.id.filesEmpty)
        clipText = findViewById(R.id.clipText)

        island.setOnClickListener { showIsland("Статус ПК", 2000) }

        // кнопки: Lock и Sleep — мгновенно
        fun quick(id: Int, cmd: String) = findViewById<View>(id).setOnClickListener { sendCmd(cmd) }
        quick(R.id.btnLock, "lock"); quick(R.id.btnSleep, "sleep")
        quick(R.id.btnCancel, "cancel")

        // Перезагрузка и выключение — удержание 1 с
        fun holdBtn(id: Int, cmd: String, label: String) {
            val btn = findViewById<View>(id); var anim: ValueAnimator? = null
            btn.setOnLongClickListener { sendCmd(cmd); showIsland(label, 4000); true }
            btn.setOnClickListener { showIsland("Удержите для подтверждения", 2000) }
        }
        holdBtn(R.id.btnRestart, "restart", "Перезагрузка через 15 с…")
        holdBtn(R.id.btnShutdown, "shutdown", "Выключение через 15 с…")

        findViewById<View>(R.id.btnSendFile).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).apply { type = "*/*"; putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true) }, PICK_FILE)
        }
        findViewById<View>(R.id.btnClipSend).setOnClickListener {
            val t = clipText.text.toString()
            if (t.isNotEmpty()) { sendMsg(JSONObject().put("t", "clip").put("text", t)); showIsland("Текст отправлен на ПК", 2000) }
        }
        for (id in listOf(R.id.btnPair, R.id.btnRepair)) findViewById<View>(id).setOnClickListener {
            startActivityForResult(Intent(this, QrScanActivity::class.java), PICK_QR)
        }

        // Если уже есть сохранённые настройки — стартуем сразу
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (prefs.contains("pairing")) runCatching { SyncService.start(this) }

        setupReceiver()
        // HyperOS иногда не умеет открыть этот экран — тогда просто пропускаем, а не падаем
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            if (!pm.isIgnoringBatteryOptimizations(packageName))
                startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }

    private fun setupReceiver() {
        receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) = runOnUiThread {
                when (intent.action) {
                    SyncService.ACTION_STATUS -> {
                        val online = intent.getBooleanExtra("online", false)
                        if (online && intent.getBooleanExtra("hello", false)) pairAnim?.success(intent.getStringExtra("host") ?: "")
                        setOnline(online, intent.getStringExtra("host") ?: "Компьютер")
                        statCpu.text = intent.getStringExtra("cpu") ?: "—"
                        statRam.text = intent.getStringExtra("ram") ?: "—"
                        statBat.text = intent.getStringExtra("bat") ?: "—"
                    }
                    SyncService.ACTION_CLIP -> {
                        val txt = intent.getStringExtra("text") ?: return@runOnUiThread
                        clipText.setText(txt); showIsland("Буфер с ПК синхронизирован", 2500)
                    }
                    SyncService.ACTION_CMD -> {
                        val a = intent.getStringExtra("a") ?: ""
                        val what = mapOf("shutdown" to "Выключение", "restart" to "Перезагрузка", "lock" to "Блокировка", "sleep" to "Сон", "cancel" to "Отмена")[a] ?: "Команда"
                        when (intent.getStringExtra("stage")) {
                            "accepted" -> showIsland("$what: компьютер получил команду", 2500)
                            "scheduled" -> showIsland("$what через 15 с. Можно отменить", 6000)
                            "going_down" -> showIsland(if (a == "restart") "Перезагружается, связь вернётся сама" else "Компьютер выключается", 6000)
                            "done" -> showIsland(when (a) { "restart" -> "Перезагрузка завершена, снова на связи"; "shutdown" -> "Компьютер выключен"; else -> "$what: выполнено" }, 4000)
                            "failed" -> showIsland("$what не выполнено: " + (intent.getStringExtra("err") ?: ""), 5000)
                        }
                    }
                    SyncService.ACTION_FILE -> {
                        val name = intent.getStringExtra("name") ?: return@runOnUiThread
                        val path = intent.getStringExtra("path") ?: return@runOnUiThread
                        val size = intent.getLongExtra("size", 0)
                        files.add(0, ReceivedFile(name, path, size)); refreshFiles()
                        showIsland("Файл с ПК: $name", 3500)
                    }
                }
            }
        }
        val filter = IntentFilter().apply { addAction(SyncService.ACTION_STATUS); addAction(SyncService.ACTION_CLIP); addAction(SyncService.ACTION_FILE); addAction(SyncService.ACTION_CMD) }
        registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
    }

    private fun setOnline(online: Boolean, host: String) {
        islandDot.setBackgroundResource(if (online) R.drawable.dot_online else R.drawable.dot_offline)
        islandText.text = if (online) "$host в сети" else "ПК не в сети"
        islandText.setTextColor(if (online) accent else 0xFFA3A3AA.toInt())
        pcName.text = host; pcStatus.text = if (online) "В сети" else "Не в сети"
        showArea(online)
    }

    private fun showIsland(msg: String, ms: Long) {
        islandText.text = msg
        val lp = island.layoutParams; val start = lp.width; val end = resources.displayMetrics.density.toInt() * 320
        ValueAnimator.ofInt(start, end).apply {
            duration = 420; interpolator = OvershootInterpolator(1.2f)
            addUpdateListener { lp.width = it.animatedValue as Int; island.layoutParams = lp }
            start()
        }
        island.postDelayed({
            ValueAnimator.ofInt(island.layoutParams.width, resources.displayMetrics.density.toInt() * 140).apply {
                duration = 320; interpolator = OvershootInterpolator(0.9f)
                addUpdateListener { lp.width = it.animatedValue as Int; island.layoutParams = lp }
                start()
            }
        }, ms)
    }

    private fun sendCmd(cmd: String) {
        SyncService.command(cmd)   // id, повторы и подтверждение — внутри сервиса; шаги приходят в ACTION_CMD
        showIsland(mapOf("lock" to "Блокирую…", "sleep" to "Усыпляю…", "cancel" to "Отмена отправлена").getOrDefault(cmd, "Команда отправлена"), 2500)
    }

    private fun sendMsg(j: JSONObject) = SyncService.send(j.toString().toByteArray())

    private fun refreshFiles() {
        filesList.removeAllViews(); filesEmpty.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        files.take(20).forEach { f ->
            val row = layoutInflater.inflate(android.R.layout.simple_list_item_2, filesList, false)
            (row.findViewById<TextView>(android.R.id.text1)).text = f.name
            (row.findViewById<TextView>(android.R.id.text2)).text = "${f.size / 1024} КБ"
            row.setOnClickListener {
                val uri = FileProvider.getUriForFile(this, "$packageName.provider", File(f.path))
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
            filesList.addView(row)
        }
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (res != Activity.RESULT_OK || data == null) return
        when (req) {
            PICK_FILE -> {
                val uris = mutableListOf<Uri>()
                data.clipData?.let { for (i in 0 until it.itemCount) uris += it.getItemAt(i).uri }
                data.data?.let { uris += it }
                uris.forEach { uri -> SyncService.sendFile(this, uri) }
                showIsland("Отправляю ${uris.size} файл(ов)…", 3000)
            }
            PICK_QR -> {
                val pairing = data.getStringExtra("pairing") ?: return
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("pairing", pairing).apply()
                SyncService.start(this); SyncService.reconnect()
                // Зелёная рамка с краёв к центру → кольцо, пока подключаемся → галочка «Подключение успешно»
                pairAnim?.let { (it.parent as? ViewGroup)?.removeView(it) }
                pairAnim = PairAnimationView(this).also { v ->
                    findViewById<ViewGroup>(R.id.root).addView(v, ViewGroup.LayoutParams(-1, -1))
                    v.onDone = { if (pairAnim === v) pairAnim = null }
                    v.startScan()
                    v.postDelayed({ if (v.waiting) v.fail() }, 20_000)
                }
            }
        }
    }

    override fun onDestroy() { super.onDestroy(); receiver?.let { unregisterReceiver(it) } }
}
