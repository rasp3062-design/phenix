package app.sync

import android.app.*
import android.content.*
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.*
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

        fun json(o: JSONObject) {
            val b = o.toString().toByteArray()
            if (o.optString("t") == "pad_play" && FileOut.afterPads(b)) return
            queue.offer(b)
        }
        fun sendAudio(pcm: ByteArray) { if (online && !audio.offer(pcm)) { audio.poll(); audio.offer(pcm) } }
        fun sendMedia(kind: Char, jpeg: ByteArray) { if (online && !media.offer(kind to jpeg)) { media.poll(); media.offer(kind to jpeg) } }

        /** Звук саундпада: уходит той же дорожкой, что файлы, а «играй» — следом за ним. */
        fun sendBytes(name: String, data: ByteArray) = FileOut.addPad(name, data)
        fun event(type: String, m: JSONObject) {
            val c = app ?: return
            c.sendBroadcast(Intent(ACTION_EVENT).setPackage(c.packageName).putExtra("type", type).putExtra("json", m.toString()))
        }
        private const val CH = "phenix"
        private val queue = LinkedBlockingQueue<ByteArray>(256)
        private val pending = ConcurrentHashMap<String, Cmd>()   // команды без ответа «принято»
        private val wake = Object()
        @Volatile private var online = false

        class Cmd(val id: String, val a: String, var sentAt: Long = 0, var tries: Int = 0) { val born = SystemClock.elapsedRealtime() }

        fun isOnline() = online
        @Volatile private var reset = false
        /** Новое сопряжение: рвём текущую связь и подключаемся заново уже по новому коду. */
        fun reconnect() { reset = true; Attempt.stop(); kick() }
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

        /** Разбудить цикл переподключения прямо сейчас (появилась сеть). Если он занят попыткой, следующая начнётся без паузы. */
        fun kick() { synchronized(wake) { woken = true; wake.notifyAll() } }
        private var woken = false

        fun sendFile(ctx: Context, uri: Uri): Boolean = FileOut.add(ctx, uri)
    }

    private lateinit var net: ConnectivityManager.NetworkCallback

    override fun onCreate() {
        super.onCreate()
        app = applicationContext
        FileOut.restore(this)
        Island.refresh(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Phenix", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, NotificationCompat.Builder(this, CH).setContentTitle("Phenix")
            .setContentText("Связь с компьютером").setSmallIcon(android.R.drawable.stat_notify_sync).setOngoing(true).build())
        // Сеть появилась или сменилась — пробуем сразу, не дожидаясь паузы
        net = object : ConnectivityManager.NetworkCallback() {
            private var last: Network? = null
            override fun onAvailable(n: Network) {
                // другая сеть (дом ↔ мобильный интернет): прежняя связь уже не живая, не ждём, пока она замолчит
                if (last != null && last != n) reconnect() else kick()
                last = n
            }
        }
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
                reset = false
                val p = pairing()
                if (p == null) { sleep(2000); continue }
                val s = connect(applicationContext, identity(), p)
                if (reset) { s.wire.close(); pause = 1000L; continue }   // пока подключались, отсканировали другой код или сменилась сеть
                if (p.psk != null) {   // одноразовый код сопряжения больше не нужен
                    val prefs = getSharedPreferences("phonesync", MODE_PRIVATE)
                    val now = JSONObject(prefs.getString("pairing", "{}")!!)
                    if (Base64.decode(now.optString("psk"), Base64.DEFAULT).contentEquals(p.psk)) prefs.edit().putString("pairing", now.put("psk", "").toString()).apply()
                }
                online = true; pause = 1000L; gotB = 0; gotS = 0
                val epoch = FileOut.connected()
                pending.values.forEach {   // что не дошло до обрыва — отправить снова, но не старое: выключать ПК через час после нажатия нельзя
                    if (SystemClock.elapsedRealtime() - it.born > 60_000) { pending.remove(it.id); cmdEvent(it.id, it.a, "failed", "Не было связи с компьютером") } else { it.tries = 0; push(it) }
                }
                val writer = Thread { writeLoop(s, epoch) }.apply { isDaemon = true; start() }
                try { readLoop(s, epoch) } finally { online = false; FileOut.disconnected(); Island.online(false); writer.interrupt(); broadcastStatus(false); screenFrame = null; audio.clear(); media.clear() }
            } catch (e: NotPaired) {   // ПК забыл телефон: сказать об этом, а не искать молча вечно
                online = false
                event("link", JSONObject().put("err", "notpaired"))
                sleep(30_000)
            } catch (e: Exception) {
                online = false
                if (reset) pause = 1000L
            }
            sleep(pause); pause = (pause * 2).coerceAtMost(30_000L)   // 1, 2, 4… до 30 с; появление сети будит раньше
        }
    }

    private fun sleep(ms: Long) { synchronized(wake) { if (!woken) runCatching { wake.wait(ms) }; woken = false } }

    /** Сколько байт файла и экрана ПК уже получено за эту связь: ПК по ним не шлёт лишнего вперёд. */
    @Volatile private var gotB = 0L
    @Volatile private var gotS = 0L

    private fun writeLoop(s: Session, epoch: Int) {
        try {
            s.send('J', """{"t":"caps","fack":1}""".toByteArray())   // телефон подтверждает каждый сохранённый файл
            var lastPing = 0L; var lastPhone = 0L; var ackB = -1L; var ackS = -1L
            while (!Thread.currentThread().isInterrupted) {
                if (reset) { reset = false; s.wire.close(); return }
                var busy = false
                val b = gotB; val sc = gotS
                if (ackB < 0 || b - ackB >= 128 * 1024 || sc != ackS) { ackB = b; ackS = sc; s.send('J', "{\"t\":\"got\",\"b\":$b,\"s\":$sc}".toByteArray()) }
                audio.poll()?.let { s.send('A', it); busy = true }
                media.poll()?.let { s.send(it.first, it.second); busy = true }
                var item = queue.poll()                                       // команды — раньше кусков файла
                if (item == null) FileOut.next(epoch)?.let { s.send(it.first, it.second); busy = true }
                if (item == null && !busy) item = queue.poll(15, TimeUnit.MILLISECONDS)
                if (item != null) s.send('J', item)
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

    private fun readLoop(s: Session, epoch: Int) {
        var f: FileIn? = null; var shown = -1
        fun answer(id: String, ok: Boolean) { if (id.isNotEmpty()) json(JSONObject().put("t", "file_ok").put("id", id).put("ok", ok)) }
        fun failed(name: String) = Island.show("off", "Файл не сохранился", "$name: проверьте место на телефоне", 5000)
        try {
            while (true) {
                val (kind, data) = s.recv()
                if (kind == 'B') {
                    gotB += data.size
                    val c = f ?: continue
                    if (runCatching { c.write(data) }.isFailure) { c.abort(); f = null; failed(c.name); answer(c.id, false); continue }   // нет места — сказать ПК, а не рвать связь
                    val pc = if (c.size > 0) (c.got * 20 / c.size).toInt() else 0
                    if (pc != shown) { shown = pc; Island.progress("down", "Файл с компьютера", c.name, if (c.size > 0) c.got.toFloat() / c.size else 0f) }
                    continue
                }
                if (kind == 'S') { screenFrame = data; screenSeq++; gotS += data.size; continue }
                val m = JSONObject(String(data))
                when (m.optString("t")) {
                    "file_ok" -> FileOut.result(m.optString("id"), m.optBoolean("ok"))
                    "hello" -> { FileOut.hello(epoch, m.optInt("fack") == 1); saveRelay(m); Wake.save(this, m); Island.online(true, m.optString("host", "Компьютер")); sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra("online", true).putExtra("hello", true).putExtra("host", m.optString("host", "Компьютер"))) }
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
                    "file_start" -> {
                        f?.abort(); shown = -1
                        val n = m.optString("name", "file"); val id = m.optString("id")
                        f = runCatching { FileIn(this, n, m.optLong("size"), id) }.getOrNull()
                        if (f == null) { failed(n); answer(id, false) }
                    }
                    "file_end" -> f?.let { c ->
                        f = null
                        val ok = c.finish(m.optLong("size", -1)); answer(c.id, ok)
                        if (!ok) { failed(c.name); return@let }
                        FileIn.received(this, c)
                        Island.show("ok", "Файл в «Загрузках»", c.name, 3000)
                        sendBroadcast(Intent(ACTION_FILE).setPackage(packageName).putExtra("name", c.name).putExtra("path", c.path).putExtra("size", c.got))
                    }
                }
            }
        } finally {   // связь оборвалась посреди файла: закрыть и удалить недокачанный
            f?.abort()
        }
    }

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
