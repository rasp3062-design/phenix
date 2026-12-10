package app.sync

import android.app.*
import android.content.*
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.*
import android.provider.OpenableColumns
import android.util.Base64
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.io.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Фоновая связь Phenix.
 * - Сама переподключается: после перезагрузки ПК, смены сети, перезагрузки телефона (BootReceiver).
 * - Команды доставляются надёжно: у каждой свой id, телефон повторяет её, пока ПК не ответит,
 *   а ПК по id не выполнит одну команду дважды.
 * - Шаги команды приходят в приложение: accepted → scheduled → going_down → done (или failed).
 */
class SyncService : Service() {
    companion object {
        const val ACTION_STATUS = "app.sync.STATUS"
        const val ACTION_CLIP = "app.sync.CLIP"
        const val ACTION_FILE = "app.sync.FILE"
        const val ACTION_CMD = "app.sync.CMD"      // extras: id, a, stage, err
        const val ACTION_EVENT = "app.sync.EVENT"  // extras: type, json — всё остальное для интерфейса
        private val audio = LinkedBlockingQueue<ByteArray>(25)                 // ~0,5 с голоса, дальше старое выкидываем
        private val media = LinkedBlockingQueue<Pair<Char, ByteArray>>(3)      // кадры камеры и экрана: держим только свежие
        @Volatile var screenFrame: ByteArray? = null                           // последний кадр экрана ПК
        @Volatile var screenSeq = 0L
        @Volatile var app: Context? = null

        fun json(o: JSONObject) { queue.offer(o.toString().toByteArray()) }
        fun sendAudio(pcm: ByteArray) { if (online && !audio.offer(pcm)) { audio.poll(); audio.offer(pcm) } }
        fun sendMedia(kind: Char, jpeg: ByteArray) { if (online && !media.offer(kind to jpeg)) { media.poll(); media.offer(kind to jpeg) } }

        /** Отправить файл из памяти (звуки саундпада). */
        fun sendBytes(name: String, data: ByteArray) {   // сразу в очередь: следующая команда «играй» уйдёт после файла
            queue.put(JSONObject().put("t", "file_start").put("name", name).toString().toByteArray())
            var i = 0
            while (i < data.size) { val n = minOf(49152, data.size - i); queue.put(byteArrayOf(1) + data.copyOfRange(i, i + n)); i += n }
            queue.put(JSONObject().put("t", "file_end").toString().toByteArray())
        }
        private const val CH = "phenix"
        private val queue = LinkedBlockingQueue<ByteArray>(256)
        private val pending = ConcurrentHashMap<String, Cmd>()   // команды без ответа «принято»
        private val wake = Object()
        @Volatile private var online = false

        class Cmd(val id: String, val a: String, var sentAt: Long = 0, var tries: Int = 0)

        fun isOnline() = online
        @Volatile private var reset = false
        /** Новое сопряжение: рвём текущую связь и подключаемся заново уже по новому коду. */
        fun reconnect() { reset = true; kick() }
        fun start(ctx: Context) { ctx.startForegroundService(Intent(ctx, SyncService::class.java)) }
        fun send(data: ByteArray) { queue.offer(data) }

        /** Отправить команду ПК. Возвращает id, по нему приходят шаги в ACTION_CMD. */
        fun command(a: String): String {
            val c = Cmd(UUID.randomUUID().toString().take(12), a)
            pending[c.id] = c
            if (online) push(c)
            return c.id
        }

        private fun push(c: Cmd) {
            c.sentAt = SystemClock.elapsedRealtime(); c.tries++
            queue.offer(JSONObject().put("t", "cmd").put("a", c.a).put("id", c.id).toString().toByteArray())
        }

        /** Разбудить цикл переподключения прямо сейчас (появилась сеть). */
        fun kick() { synchronized(wake) { wake.notifyAll() } }

        /** Файл открываем сразу (пока у нас есть доступ к нему — «Поделиться» даёт его ненадолго), копируем в фоне. */
        fun sendFile(ctx: Context, uri: Uri): Boolean {
            var size = 0L
            val name = runCatching { ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) { size = c.getLong(c.getColumnIndexOrThrow(OpenableColumns.SIZE)).coerceAtLeast(0); c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) } else null
            } }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
            val input = runCatching { ctx.contentResolver.openInputStream(uri) }.getOrNull() ?: return false
            Thread {
                queue.put(JSONObject().put("t", "file_start").put("name", name).put("size", size).toString().toByteArray())
                var done = 0L; var shown = -1
                input.use { s -> val buf = ByteArray(49152); while (true) { val n = s.read(buf); if (n <= 0) break; queue.put(byteArrayOf(1) + buf.copyOf(n)); done += n
                    val pc = if (size > 0) (done * 20 / size).toInt() else 0
                    if (pc != shown) { shown = pc; Island.progress("up", "Отправляю на ПК", name, if (size > 0) done.toFloat() / size else 0f) } } }
                queue.put(JSONObject().put("t", "file_end").toString().toByteArray())
                Island.show("ok", "Отправлено на ПК", name)
            }.start()
            return true
        }
    }

    private lateinit var net: ConnectivityManager.NetworkCallback

    override fun onCreate() {
        super.onCreate()
        app = applicationContext
        Island.refresh(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Phenix", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, NotificationCompat.Builder(this, CH).setContentTitle("Phenix")
            .setContentText("Связь с компьютером").setSmallIcon(android.R.drawable.stat_notify_sync).setOngoing(true).build())
        // Сеть появилась или сменилась — пробуем сразу, не дожидаясь паузы
        net = object : ConnectivityManager.NetworkCallback() { override fun onAvailable(n: Network) { kick() } }
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(net)
        Thread(::loop, "phenix-loop").apply { isDaemon = true; start() }
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int) = START_STICKY   // система перезапустит сервис, если убьёт
    override fun onDestroy() { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(net) }; super.onDestroy() }
    override fun onBind(i: Intent?): IBinder? = null

    private fun identity(): Identity {
        val prefs = getSharedPreferences("phonesync", MODE_PRIVATE)
        val raw = prefs.getString("identity", null)
        if (raw == null) {
            val id = Identity.create()
            prefs.edit().putString("identity", Base64.encodeToString(id.priv.encoded, Base64.NO_WRAP) + ":" + Base64.encodeToString(id.pub, Base64.NO_WRAP)).apply()
            return id
        }
        val (k, p) = raw.split(":")
        val pk = java.security.KeyFactory.getInstance("Ed25519").generatePrivate(java.security.spec.PKCS8EncodedKeySpec(Base64.decode(k, Base64.DEFAULT)))
        return Identity(pk, Base64.decode(p, Base64.DEFAULT))
    }

    /** ПК сообщает адрес сервера для связи вне дома: телефон запоминает его, даже если сопрягался до появления сервера. */
    private fun saveRelay(m: JSONObject) {
        if (!m.has("relay")) return
        val prefs = getSharedPreferences("phonesync", MODE_PRIVATE)
        val p = JSONObject(prefs.getString("pairing", null) ?: return)
        val url = m.optString("relay"); val rt = m.optString("rt")
        if (url.isNotEmpty() && !url.startsWith("wss://") && !url.startsWith("ws://")) return
        if (p.optString("relay") != url || p.optString("rt") != rt) prefs.edit().putString("pairing", p.put("relay", url).put("rt", rt).toString()).apply()
    }

    private fun pairing(): Pairing? {
        val raw = getSharedPreferences("phonesync", MODE_PRIVATE).getString("pairing", null) ?: return null
        val p = JSONObject(raw)
        val b = { s: String -> Base64.decode(s, Base64.DEFAULT) }
        return Pairing(b(p.getString("pc")), b(p.getString("room")), p.optString("psk").takeIf { it.isNotEmpty() }?.let(b), p.optString("relay"), p.optString("rt"))
    }

    private fun loop() {
        var pause = 1000L
        while (true) {
            try {
                val p = pairing()
                if (p == null) { sleep(2000); continue }
                val s = connect(applicationContext, identity(), p)
                if (p.psk != null) {   // одноразовый код сопряжения больше не нужен
                    val prefs = getSharedPreferences("phonesync", MODE_PRIVATE)
                    prefs.edit().putString("pairing", JSONObject(prefs.getString("pairing", "{}")!!).put("psk", "").toString()).apply()
                }
                online = true; pause = 1000L; reset = false; gotB = 0; gotS = 0
                pending.values.forEach { it.tries = 0; push(it) }   // всё, что не дошло до обрыва, — отправить снова
                val writer = Thread { writeLoop(s) }.apply { isDaemon = true; start() }
                try { readLoop(s) } finally { online = false; Island.online(false); writer.interrupt(); broadcastStatus(false); screenFrame = null; audio.clear(); media.clear() }
            } catch (e: NotPaired) {   // ПК забыл телефон: сказать об этом, а не искать молча вечно
                online = false
                event("link", JSONObject().put("err", "notpaired"))
                sleep(30_000)
            } catch (e: Exception) {
                online = false
            }
            sleep(pause); pause = (pause * 2).coerceAtMost(30_000L)   // 1, 2, 4… до 30 с; появление сети будит раньше
        }
    }

    private fun sleep(ms: Long) { synchronized(wake) { runCatching { wake.wait(ms) } } }

    /** Сколько байт файла и экрана ПК уже получено за эту связь: ПК по ним не шлёт лишнего вперёд. */
    @Volatile private var gotB = 0L
    @Volatile private var gotS = 0L

    private fun writeLoop(s: Session) {
        try {
            var lastPing = 0L; var lastPhone = 0L; var ackB = -1L; var ackS = -1L
            while (!Thread.currentThread().isInterrupted) {
                if (reset) { reset = false; s.wire.close(); return }
                var busy = false
                val b = gotB; val sc = gotS
                if (ackB < 0 || b - ackB >= 128 * 1024 || sc != ackS) { ackB = b; ackS = sc; s.send('J', "{\"t\":\"got\",\"b\":$b,\"s\":$sc}".toByteArray()) }
                audio.poll()?.let { s.send('A', it); busy = true }
                media.poll()?.let { s.send(it.first, it.second); busy = true }
                val item = if (busy) queue.poll() else queue.poll(15, TimeUnit.MILLISECONDS)
                if (item != null) { if (item[0] == 1.toByte()) s.send('B', item.copyOfRange(1, item.size)) else s.send('J', item) }
                val now = SystemClock.elapsedRealtime()
                if (now - lastPhone > 10_000) { lastPhone = now; runCatching { s.send('J', Phone.status(this).toString().toByteArray()) } }
                if (now - lastPing > 5_000) { s.send('J', """{"t":"ping"}""".toByteArray()); lastPing = now }
                // нет ответа «принято» 3 секунды — повторяем, до 5 раз
                pending.values.filter { now - it.sentAt > 3000 }.forEach {
                    if (it.tries >= 5) { pending.remove(it.id); cmdEvent(it.id, it.a, "failed", "ПК не ответил") } else push(it)
                }
            }
        } catch (_: Exception) {
            runCatching { s.wire.close() }   // запись не прошла — связь мертва: будим чтение, чтобы сразу переподключиться
        }
    }

    private fun readLoop(s: Session) {
        var out: FileOutputStream? = null; var name = ""; var size = 0L; var got = 0L; var shown = -1
        try {
            while (true) {
                val (kind, data) = s.recv()
                if (kind == 'B') {
                    out?.write(data); got += data.size; gotB += data.size
                    val pc = if (size > 0) (got * 20 / size).toInt() else 0
                    if (pc != shown) { shown = pc; Island.progress("down", "Файл с компьютера", name, if (size > 0) got.toFloat() / size else 0f) }
                    continue
                }
                if (kind == 'S') { screenFrame = data; screenSeq++; gotS += data.size; continue }
                val m = JSONObject(String(data))
                when (m.optString("t")) {
                    "hello" -> { saveRelay(m); Island.online(true, m.optString("host", "Компьютер")); sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra("online", true).putExtra("hello", true).putExtra("host", m.optString("host", "Компьютер"))) }
                    "status" -> Island.status(m).let { sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra("online", true)
                        .putExtra("host", m.optString("host", "Компьютер")).putExtra("json", m.toString())) }
                    "ack" -> {
                        val id = m.optString("id"); val stage = m.optString("stage")
                        pending.remove(id)   // любой ответ = команда дошла
                        cmdEvent(id, m.optString("a"), stage, m.optString("err"))
                        if (stage == "done" && m.optString("a") == "restart") send(JSONObject().put("t", "seen").put("id", id).toString().toByteArray())
                    }
                    "phone_cmd" -> when (m.optString("a")) { "ring" -> Phone.ring(this); "silent" -> Phone.silent(this); "stop" -> Phone.stopRing() }
                    "tap" -> PhenixAccess.tap(m.optDouble("x"), m.optDouble("y"))
                    "nav" -> PhenixAccess.nav(m.optString("k"))
                    "req" -> Remote.request(this, m.optString("what"), m.optBoolean("on"))
                    "cam", "mic", "pad_err", "pad_has", "audio_devs", "update" -> event(m.optString("t"), m)
                    "clip" -> {
                        val text = m.optString("text")
                        // текст с ПК сразу в буфер телефона
                        Handler(Looper.getMainLooper()).post { runCatching { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Phenix", text)) } }
                        Island.show("clip", "Скопировано с компьютера", text.replace('\n', ' ').take(60))
                        sendBroadcast(Intent(ACTION_CLIP).setPackage(packageName).putExtra("text", text))
                    }
                    "file_start" -> { runCatching { out?.close() }; name = File(m.optString("name", "file")).name; size = m.optLong("size"); got = 0; shown = -1; out = FileOutputStream(File(getExternalFilesDir(null), name)) }
                    "file_end" -> {
                        out?.close(); out = null
                        val f = File(getExternalFilesDir(null), name)
                        Island.show("ok", "Файл получен", name, 3000)
                        sendBroadcast(Intent(ACTION_FILE).setPackage(packageName).putExtra("name", name).putExtra("path", f.absolutePath).putExtra("size", f.length()))
                    }
                }
            }
        } finally {   // связь оборвалась посреди файла: закрыть и удалить недокачанный
            out?.let { o -> runCatching { o.close() }; runCatching { File(getExternalFilesDir(null), name).delete() } }
        }
    }

    private fun event(type: String, m: JSONObject) =
        sendBroadcast(Intent(ACTION_EVENT).setPackage(packageName).putExtra("type", type).putExtra("json", m.toString()))

    private fun cmdEvent(id: String, a: String, stage: String, err: String) {
        Island.cmd(a, stage, err)
        sendBroadcast(Intent(ACTION_CMD).setPackage(packageName).putExtra("id", id).putExtra("a", a).putExtra("stage", stage).putExtra("err", err))
    }

    private fun broadcastStatus(online: Boolean, host: String = "Компьютер") =
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra("online", online).putExtra("host", host))
}

/** Запускает связь после перезагрузки телефона. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED &&
            ctx.getSharedPreferences("phonesync", Context.MODE_PRIVATE).contains("pairing")) SyncService.start(ctx)
    }
}
