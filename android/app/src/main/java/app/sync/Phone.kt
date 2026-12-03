package app.sync

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.*
import android.provider.Settings
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Что телефон сообщает о себе компьютеру и что делает по его просьбе. */
object Phone {
    fun status(ctx: Context): JSONObject {
        val o = JSONObject().put("t", "phone")
        ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { i ->
            val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            o.put("bat", i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1))
            o.put("charging", st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL)
        }
        runCatching {
            val fs = StatFs(Environment.getDataDirectory().path)
            o.put("storage", ((fs.totalBytes - fs.availableBytes) * 100 / fs.totalBytes).toInt())
            o.put("storageFree", fs.availableBytes / 1_000_000_000)
        }
        runCatching {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            val wi = caps?.transportInfo as? WifiInfo
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true && wi != null) {
                val wm = ctx.getSystemService(WifiManager::class.java)
                o.put("wifi", wm.calculateSignalLevel(wi.rssi) * 100 / wm.maxSignalLevel.coerceAtLeast(1))
            }
        }
        val name = runCatching { Settings.Global.getString(ctx.contentResolver, "device_name") }.getOrNull()
        o.put("model", name?.takeIf { it.isNotBlank() } ?: (Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + Build.MODEL))
        return o
    }

    private var tone: Ringtone? = null
    private val main = Handler(Looper.getMainLooper())
    private const val CH = "phenix_find"

    /** «Найти телефон»: громкий звук будильника и вибрация, пока не нажмут «Нашёл» (или 60 секунд). */
    fun ring(ctx: Context) = main.post {
        stopRing()
        val am = ctx.getSystemService(AudioManager::class.java)
        runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0) }
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        tone = RingtoneManager.getRingtone(ctx, uri)?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            isLooping = true; play()
        }
        ctx.getSystemService(VibratorManager::class.java).defaultVibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0))
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Поиск телефона", NotificationManager.IMPORTANCE_HIGH))
        val stop = PendingIntent.getBroadcast(ctx, 7, Intent(ctx, StopRing::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(7, NotificationCompat.Builder(ctx, CH).setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle("Компьютер ищет телефон").setContentText("Нажмите, чтобы выключить звук")
            .setContentIntent(stop).addAction(0, "Нашёл", stop).setDeleteIntent(stop).setOngoing(true).build())
        Island.show("ring", "Компьютер ищет телефон", "Нажмите, чтобы выключить звук", 60_000)
        main.postDelayed({ stopRing(ctx) }, 60_000)
    }

    fun stopRing(ctx: Context? = SyncService.app) {
        main.removeCallbacksAndMessages(null)
        if (tone != null) Island.show("ok", "Звук выключен", "")
        tone?.stop(); tone = null
        ctx ?: return
        ctx.getSystemService(VibratorManager::class.java).defaultVibrator.cancel()
        ctx.getSystemService(NotificationManager::class.java).cancel(7)
    }

    /** «Без звука» с компьютера: звонки и уведомления на вибрацию. */
    fun silent(ctx: Context) = main.post {
        val ok = runCatching { ctx.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_VIBRATE }.isSuccess
        if (ok) Island.show("ok", "Звук выключен с компьютера", "Включена вибрация")
        SyncService.json(JSONObject().put("t", "toast").put("text", if (ok) "Телефон переведён в режим вибрации" else "Телефон не разрешил выключить звук (включён «Не беспокоить»)"))
    }
}

class StopRing : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = Phone.stopRing(c) }

/** Просьбы компьютера включить камеру, микрофон или показ экрана. Android разрешает это только с подтверждением на телефоне. */
object Remote {
    @Volatile var visible = false   // главный экран Phenix сейчас открыт
    private const val CH = "phenix_req"
    private val NAMES = mapOf("cam" to "камеру", "mic" to "микрофон", "mirror" to "показ экрана")

    fun request(ctx: Context, what: String, on: Boolean) {
        if (!on) { stop(ctx, what); return }
        if (visible) {
            ctx.sendBroadcast(Intent(SyncService.ACTION_EVENT).setPackage(ctx.packageName).putExtra("type", "req").putExtra("json", JSONObject().put("what", what).toString()))
            return
        }
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Запросы компьютера", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(ctx, what.hashCode(), Intent(ctx, MainActivity::class.java).putExtra("req", what)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(8, NotificationCompat.Builder(ctx, CH).setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Компьютер просит ${NAMES[what] ?: what}").setContentText("Нажмите, чтобы включить")
            .setContentIntent(open).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH).build())
    }

    fun stop(ctx: Context, what: String) {
        when (what) {
            "cam" -> CameraActivity.instance?.finish()
            "mic" -> ctx.stopService(Intent(ctx, MicService::class.java))
            "mirror" -> ctx.stopService(Intent(ctx, MirrorService::class.java))
        }
    }
}

/** Управление телефоном с компьютера: нажатия и кнопки «Назад/Домой/Недавние». Включается в «Специальных возможностях». */
class PhenixAccess : AccessibilityService() {
    companion object {
        @Volatile private var inst: PhenixAccess? = null
        fun enabled() = inst != null
        fun service(): PhenixAccess? = inst
        fun tap(x: Double, y: Double) {
            val s = inst ?: return
            val b = s.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
            val p = Path().apply { moveTo((x * b.width()).toFloat(), (y * b.height()).toFloat()) }
            s.dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null)
        }
        fun nav(k: String) {
            inst?.performGlobalAction(when (k) { "home" -> AccessibilityService.GLOBAL_ACTION_HOME; "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS; else -> AccessibilityService.GLOBAL_ACTION_BACK })
        }
    }
    override fun onServiceConnected() { inst = this; Island.refresh(this) }
    override fun onUnbind(i: Intent?): Boolean { inst = null; Island.refresh(applicationContext); return super.onUnbind(i) }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}
}

private fun fgNotice(s: Service, id: Int, text: String, type: Int) {
    val nm = s.getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel("phenix_media", "Камера, микрофон, экран", NotificationManager.IMPORTANCE_LOW))
    val stop = PendingIntent.getService(s, id, Intent(s, s.javaClass).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
    s.startForeground(id, NotificationCompat.Builder(s, "phenix_media").setSmallIcon(android.R.drawable.stat_notify_sync)
        .setContentTitle("Phenix").setContentText(text).setOngoing(true).addAction(0, "Выключить", stop).build(), type)
}

/** Телефон как микрофон ПК: 48 кГц, моно, кусками по 20 мс. */
class MicService : Service() {
    companion object { @Volatile var running = false }
    @Volatile private var go = false

    @android.annotation.SuppressLint("MissingPermission")   // разрешение спрашивает главный экран перед запуском
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        if (i?.action == "stop") { stopSelf(); return START_NOT_STICKY }
        if (running) return START_NOT_STICKY
        fgNotice(this, 11, "Телефон работает как микрофон компьютера", ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        running = true; go = true; Island.live(mic = true)
        SyncService.json(JSONObject().put("t", "mic_start"))
        Thread {
            val rate = 48000; val chunk = rate / 50 * 2
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, chunk * 4))
            } catch (e: SecurityException) { stopSelf(); return@Thread }
            rec.startRecording()
            val buf = ByteArray(chunk)
            while (go) { val n = rec.read(buf, 0, chunk); if (n > 0) SyncService.sendAudio(buf.copyOf(n)) }
            rec.stop(); rec.release()
        }.start()
        return START_NOT_STICKY
    }
    override fun onDestroy() { go = false; running = false; Island.live(mic = false); SyncService.json(JSONObject().put("t", "mic_stop")); super.onDestroy() }
    override fun onBind(i: Intent?): IBinder? = null
}

/** Экран телефона на компьютере: ~12 кадров в секунду, ширина 540. */
class MirrorService : Service() {
    companion object { @Volatile var running = false }
    private var proj: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        if (i?.action == "stop") { stopSelf(); return START_NOT_STICKY }
        val data = i?.getParcelableExtra("data", Intent::class.java) ?: run { stopSelf(); return START_NOT_STICKY }
        fgNotice(this, 12, "Экран телефона показывается на компьютере", ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(i.getIntExtra("code", 0), data) ?: run { stopSelf(); return START_NOT_STICKY }
        proj = p; running = true; Island.live(mirror = true)
        val ht = HandlerThread("mirror").also { it.start() }; thread = ht
        val h = Handler(ht.looper)
        p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopSelf() } }, h)
        val b = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val w = 540; val hh = (b.height().toLong() * w / b.width()).toInt() / 2 * 2
        val r = ImageReader.newInstance(w, hh, PixelFormat.RGBA_8888, 2); reader = r
        var last = 0L
        val out = ByteArrayOutputStream()
        r.setOnImageAvailableListener({ rd ->
            val img = rd.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.elapsedRealtime()
                if (now - last < 80) return@setOnImageAvailableListener
                last = now
                val pl = img.planes[0]
                val bmp = Bitmap.createBitmap(pl.rowStride / pl.pixelStride, hh, Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(pl.buffer)
                val crop = if (bmp.width != w) Bitmap.createBitmap(bmp, 0, 0, w, hh) else bmp
                out.reset(); crop.compress(Bitmap.CompressFormat.JPEG, 55, out)
                SyncService.sendMedia('M', out.toByteArray())
            } finally { img.close() }
        }, h)
        vd = p.createVirtualDisplay("phenix", w, hh, resources.displayMetrics.densityDpi * w / b.width().coerceAtLeast(1),
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, h)
        SyncService.json(JSONObject().put("t", "mirror_start").put("w", w).put("h", hh))
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false; Island.live(mirror = false)
        vd?.release(); reader?.close(); runCatching { proj?.stop() }; thread?.quitSafely()
        SyncService.json(JSONObject().put("t", "mirror_stop"))
        super.onDestroy()
    }
    override fun onBind(i: Intent?): IBinder? = null
}
