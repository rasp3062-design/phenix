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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        setContentView(R.layout.activity_main)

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
        findViewById<View>(R.id.btnPair).setOnClickListener {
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
        islandText.setTextColor(if (online) 0xFF5EE0A0.toInt() else 0xFF8D8D99.toInt())
        pcName.text = host; pcStatus.text = if (online) "В сети" else "Не в сети"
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
                SyncService.start(this); showIsland("Сопряжение выполнено!", 3000)
            }
        }
    }

    override fun onDestroy() { super.onDestroy(); receiver?.let { unregisterReceiver(it) } }
}
