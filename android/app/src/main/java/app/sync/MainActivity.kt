package app.sync

import android.Manifest
import android.app.Activity
import android.content.*
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.*
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.*
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.File

/**
 * Главный экран: интерфейс из assets/ui (те же экраны и анимации, что в макетах),
 * а связь с компьютером, файлы, QR и буфер обмена — здесь, в приложении.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private var pairAnim: PairAnimationView? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingWebPermission: PermissionRequest? = null
    private val receivers = mutableListOf<BroadcastReceiver>()
    private val prefs get() = getSharedPreferences(PREFS, MODE_PRIVATE)

    companion object { const val PREFS = "phonesync" }

    // ---------- запуски других экранов ----------
    private val scanQr = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val pairing = r.data?.getStringExtra("pairing") ?: return@registerForActivityResult
        if (r.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        applyPairing(pairing)
    }

    /** Данные сопряжения (из QR или по коду): сохранить, подключиться и показать анимацию. */
    private fun applyPairing(pairing: String) {
        prefs.edit().putString("pairing", pairing).remove("last_host").apply()   // адрес старого ПК больше не нужен
        SyncService.start(this); SyncService.reconnect()
        emit("paired", JSONObject())
        // Зелёная рамка с краёв к центру → кольцо → галочка «Подключение успешно»
        pairAnim?.let { (it.parent as? ViewGroup)?.removeView(it) }
        pairAnim = PairAnimationView(this).also { v ->
            root.addView(v, ViewGroup.LayoutParams(-1, -1))
            v.onDone = { if (pairAnim === v) pairAnim = null }
            v.startScan()
            v.postDelayed({ if (v.waiting) v.fail() }, 20_000)
        }
        Island.refresh(this)
    }
    private val pickToSend = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        uris.forEach { u ->
            SyncService.sendFile(this, u)
            emit("sent", JSONObject().put("name", u.lastPathSegment ?: "файл"))
        }
    }
    private val pickForPage = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data)); fileCallback = null
    }
    private val askMicSvc = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startForegroundService(Intent(this, MicService::class.java)) else emit("toast", JSONObject().put("text", "Нет доступа к микрофону"))
    }
    private val mirrorConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK && r.data != null)
            startForegroundService(Intent(this, MirrorService::class.java).putExtra("code", r.resultCode).putExtra("data", r.data))
        else emit("toast", JSONObject().put("text", "Показ экрана отменён"))
    }

    /** Включить камеру, микрофон или показ экрана для компьютера (только с экрана телефона — так требует Android). */
    private fun startMedia(what: String) = runOnUiThread {
        when (what) {
            "cam" -> startActivity(Intent(this, CameraActivity::class.java))
            "mic" -> if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                startForegroundService(Intent(this, MicService::class.java)) else askMicSvc.launch(Manifest.permission.RECORD_AUDIO)
            "mirror" -> mirrorConsent.launch(getSystemService(android.media.projection.MediaProjectionManager::class.java).createScreenCaptureIntent())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); intent.getStringExtra("req")?.let { startMedia(it) }
        intent.getStringExtra("open")?.let { emit("open", JSONObject().put("view", it)) }
    }
    override fun onResume() { super.onResume(); Remote.visible = true; emitMedia(); islandState(); Island.refresh(this) }
    override fun onPause() { Remote.visible = false; Island.refresh(this); super.onPause() }
    private fun islandState() = Thread {   // проверка HyperOS ходит в системный провайдер — не в главном потоке
        val m = Island.mode(this)
        val st = JSONObject().put("on", m != "off").put("mode", m).put("allowed", android.provider.Settings.canDrawOverlays(this))
            .put("above", PhenixAccess.enabled()).put("own", Island.useOwn(this)).put("sys", Island.useSys(this))
            .put("xiaomi", SysIsland.isXiaomi()).put("hyper", SysIsland.describe(this))
        runOnUiThread { emit("island", st) }
    }.start()
    private fun emitMedia() = emit("media", JSONObject().put("cam", CameraActivity.instance != null).put("mic", MicService.running)
        .put("mirror", MirrorService.running).put("access", PhenixAccess.enabled()))

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        pendingWebPermission?.let { if (ok) it.grant(it.resources) else it.deny() }; pendingWebPermission = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF121214.toInt(); window.navigationBarColor = 0xFF121214.toInt()
        root = FrameLayout(this).apply { setBackgroundColor(0xFF121214.toInt()) }
        web = WebView(this)
        root.addView(web, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        setupWeb()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { web.evaluateJavascript("window.phenix&&phenix.emit('back',{})", null) }
        })
        listen()
        intent.getStringExtra("req")?.let { startMedia(it) }
        intent.getStringExtra("open")?.let { v -> web.postDelayed({ emit("open", JSONObject().put("view", v)) }, 900) }
        if (prefs.contains("pairing")) runCatching { SyncService.start(this) }
        // HyperOS иногда не умеет открыть этот экран — тогда просто пропускаем
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            if (prefs.contains("pairing") && !pm.isIgnoringBatteryOptimizations(packageName))
                startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }

    private fun setupWeb() {
        // Страницы отдаются как https://appassets.androidplatform.net/… — так работают хранилище, звук и микрофон
        // /live/screen.jpg — последний кадр экрана компьютера
        val live = WebViewAssetLoader.PathHandler { _ ->
            SyncService.screenFrame?.let { WebResourceResponse("image/jpeg", null, it.inputStream()).apply { responseHeaders = mapOf("Cache-Control" to "no-store") } }
        }
        val assets = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).addPathHandler("/live/", live).build()
        web.setBackgroundColor(0xFF121214.toInt())
        web.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true; databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false; allowFileAccess = false; allowContentAccess = false
            textZoom = 100
        }
        web.addJavascriptInterface(Bridge(), "Native")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest) = assets.shouldInterceptRequest(r.url)
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = r.url.host != "appassets.androidplatform.net"
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null); fileCallback = cb
                return runCatching { pickForPage.launch(p.createIntent()); true }.getOrElse { fileCallback = null; false }
            }
            override fun onPermissionRequest(req: PermissionRequest) = runOnUiThread {
                if (req.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) {
                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) req.grant(req.resources)
                    else { pendingWebPermission = req; askMic.launch(Manifest.permission.RECORD_AUDIO) }
                } else req.deny()
            }
        }
        web.loadUrl("https://appassets.androidplatform.net/assets/ui/index.html")
    }

    /** Отправить событие в интерфейс. */
    private fun emit(type: String, data: JSONObject) = runOnUiThread {
        web.evaluateJavascript("window.phenix&&phenix.emit('$type',$data)", null)
    }

    // ---------- события от сервиса связи ----------
    private fun listen() {
        fun on(action: String, block: (Intent) -> Unit) {
            val r = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = block(i) }
            ContextCompat.registerReceiver(this, r, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED); receivers += r
        }
        on(SyncService.ACTION_STATUS) { i ->
            val online = i.getBooleanExtra("online", false)
            if (online && i.getBooleanExtra("hello", false)) pairAnim?.success(i.getStringExtra("host") ?: "")
            emit("status", JSONObject().put("online", online).put("host", i.getStringExtra("host")).put("json", i.getStringExtra("json")))
        }
        on(SyncService.ACTION_EVENT) { i ->
            val type = i.getStringExtra("type") ?: return@on
            if (type == "req") startMedia(JSONObject(i.getStringExtra("json") ?: "{}").optString("what"))
            else emit(type, JSONObject(i.getStringExtra("json") ?: "{}"))
            if (type == "cam" || type == "mic") emitMedia()
        }
        on(SyncService.ACTION_CLIP) { i -> emit("clip", JSONObject().put("text", i.getStringExtra("text"))) }
        on(SyncService.ACTION_FILE) { i -> emit("file", JSONObject().put("name", i.getStringExtra("name")).put("path", i.getStringExtra("path")).put("size", i.getLongExtra("size", 0))) }
        on(SyncService.ACTION_CMD) { i -> emit("cmd", JSONObject().put("id", i.getStringExtra("id")).put("a", i.getStringExtra("a")).put("stage", i.getStringExtra("stage")).put("err", i.getStringExtra("err"))) }
        // заряд телефона — для StandBy
        val bat = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                emit("phone", JSONObject().put("charging", st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL).put("level", level))
            }
        }
        registerReceiver(bat, IntentFilter(Intent.ACTION_BATTERY_CHANGED)); receivers += bat
    }

    override fun onDestroy() { receivers.forEach { runCatching { unregisterReceiver(it) } }; web.destroy(); super.onDestroy() }

    // ---------- что умеет интерфейс ----------
    inner class Bridge {
        @JavascriptInterface fun ready() {
            emit("init", JSONObject().put("paired", prefs.contains("pairing")).put("online", SyncService.isOnline()))
            runOnUiThread { registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { i ->
                val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                emit("phone", JSONObject().put("charging", st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL)
                    .put("level", i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)))
            } }
        }
        @JavascriptInterface fun cmd(a: String): String = SyncService.command(a)
        @JavascriptInterface fun pickFile() = runOnUiThread { pickToSend.launch("*/*") }
        @JavascriptInterface fun pair() = runOnUiThread { scanQr.launch(Intent(this@MainActivity, QrScanActivity::class.java)) }
        /** Вход по коду из 6 цифр с экрана Phenix на ПК. Ответ — событие pair_code. */
        @JavascriptInterface fun pairCode(code: String) {
            val digits = code.filter { it.isDigit() }
            if (digits.length != 6) { emit("pair_code", JSONObject().put("ok", false).put("err", "Нужно 6 цифр")); return }
            Thread {
                val res = runCatching { pairByCode(this@MainActivity, digits) }
                runOnUiThread {
                    res.onSuccess { applyPairing(it); emit("pair_code", JSONObject().put("ok", true)) }
                        .onFailure { emit("pair_code", JSONObject().put("ok", false).put("err", it.message ?: "Не получилось подключиться")) }
                }
            }.start()
        }
        @JavascriptInterface fun sendClip(text: String) = runOnUiThread {
            val t = text.ifEmpty {
                getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString() ?: ""
            }
            if (t.isNotEmpty()) SyncService.send(JSONObject().put("t", "clip").put("text", t).toString().toByteArray())
        }
        @JavascriptInterface fun openFile(path: String) = runOnUiThread {
            runCatching {
                val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.provider", File(path))
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, contentResolver.getType(uri) ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        }
        @JavascriptInterface fun vibrate(ms: Int) {
            runCatching { getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createOneShot(ms.toLong().coerceIn(1, 500), VibrationEffect.DEFAULT_AMPLITUDE)) }
        }
        @JavascriptInterface fun orient(mode: String) = runOnUiThread {
            requestedOrientation = when (mode) {
                "landscape" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                "portrait" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
        @JavascriptInterface fun keepOn(on: Boolean) = runOnUiThread {
            if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        @JavascriptInterface fun theme(bg: String, light: Boolean) = runOnUiThread {
            val c = runCatching { Color.parseColor(bg) }.getOrDefault(0xFF121214.toInt())
            window.statusBarColor = c; window.navigationBarColor = c; root.setBackgroundColor(c); web.setBackgroundColor(c)
            WindowCompat.getInsetsController(window, window.decorView).apply { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light }
        }
        // ---------- экран ПК, камера, микрофон, показ экрана ----------
        @JavascriptInterface fun screen(on: Boolean) =
            SyncService.json(JSONObject().put("t", if (on) "screen_start" else "screen_stop").put("fps", 12))
        @JavascriptInterface fun screenSeq(): Long = SyncService.screenSeq
        @JavascriptInterface fun input(json: String) = SyncService.json(JSONObject(json).put("t", "input"))
        @JavascriptInterface fun media(what: String, on: Boolean) { if (on) startMedia(what) else { Remote.stop(this@MainActivity, what); runOnUiThread { web.postDelayed({ emitMedia() }, 400) } } }
        @JavascriptInterface fun mediaState() = emitMedia()
        @JavascriptInterface fun accessOpen() = runOnUiThread {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        @JavascriptInterface fun appInfo() = runOnUiThread {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
        }
        // ---------- саундпад: звуки в микрофон компьютера ----------
        @JavascriptInterface fun padUpload(id: String, b64: String) = SyncService.sendBytes("__pad__$id.wav", android.util.Base64.decode(b64, android.util.Base64.DEFAULT))
        @JavascriptInterface fun padPlay(id: String, vol: Double, loop: Boolean) = SyncService.json(JSONObject().put("t", "pad_play").put("id", id).put("vol", vol).put("loop", loop))
        @JavascriptInterface fun padStop(id: String) = SyncService.json(JSONObject().put("t", "pad_stop").apply { if (id.isNotEmpty()) put("id", id) })
        @JavascriptInterface fun padMonitor(on: Boolean) = SyncService.json(JSONObject().put("t", "pad_monitor").put("on", on))
        @JavascriptInterface fun padHas() = SyncService.json(JSONObject().put("t", "pad_has"))
        /** Устройства вывода звука на ПК; ответ придёт событием audio_devs. */
        @JavascriptInterface fun audioDevs() = SyncService.json(JSONObject().put("t", "audio_devs"))
        @JavascriptInterface fun audioSet(json: String) = SyncService.json(JSONObject(json).put("t", "audio_set"))
        // ---------- остров поверх всех приложений ----------
        @JavascriptInterface fun island(on: Boolean) = islandMode(if (on) "auto" else "off")
        /** auto · system (HyperOS) · own (Phenix) · both · off */
        @JavascriptInterface fun islandMode(m: String) = runOnUiThread {
            if (m !in setOf("auto", "system", "own", "both", "off")) return@runOnUiThread
            Island.setMode(this@MainActivity, m)
            Thread {
                val own = Island.useOwn(this@MainActivity)
                runOnUiThread {
                    if (own && !android.provider.Settings.canDrawOverlays(this@MainActivity))
                        runCatching { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
                    Island.refresh(this@MainActivity); islandState()
                }
            }.start()
        }
        @JavascriptInterface fun islandState() = this@MainActivity.islandState()
        @JavascriptInterface fun online(): Boolean = SyncService.isOnline()
        @JavascriptInterface fun exit() = runOnUiThread { moveTaskToBack(true) }
    }
}
