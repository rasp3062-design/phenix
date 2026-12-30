package app.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Файлы на ПК — строго по одному. Куски идут отдельной дорожкой, поэтому команды их не ждут.
 * «Отправлено» — только когда ПК ответил, что сохранил файл. Оборвалась связь — файл уйдёт заново, когда она вернётся.
 * Что не ушло сразу, копируется на диск: очередь переживает закрытие Phenix и перезагрузку телефона.
 */
object FileOut {
    private class Job(val id: String, val name: String, val size: Long, val ctx: Context?, val uri: Uri?, var fd: ParcelFileDescriptor?,
                      var stream: InputStream?, val bytes: ByteArray?, val after: ByteArray? = null) {
        val at = SystemClock.elapsedRealtime()
        var copy: File? = null; var meta: File? = null              // копия на диске и запись о ней
        @Volatile var done = false; var active = false              // всё это меняем под synchronized(job)
    }
    private class Chunk(val epoch: Int, val kind: Char, val data: ByteArray)
    private enum class End { OK, LOST, BAD }

    private val jobs = LinkedBlockingQueue<Job>()
    private val lane = LinkedBlockingQueue<Chunk>(32)              // ~1,5 МБ вперёд
    private val results = ConcurrentHashMap<String, Boolean>()     // ответы ПК: id файла → сохранён ли
    private val pads = AtomicInteger()                             // звуки саундпада, которые ещё не дошли
    @Volatile private var epoch = 0                                // номер связи: куски прошлой связи не попадут в новую
    @Volatile private var ready = -1                               // связь, в которой ПК уже представился
    @Volatile private var acks = false                             // ПК умеет подтверждать файлы
    private var worker: Thread? = null
    private val toKeep = LinkedBlockingQueue<Job>()
    private var keeper: Thread? = null
    private var restored = false
    private var seq = 0
    private val left = AtomicInteger()                             // файлы, которые ещё не дошли

    /** Сколько файлов ждут отправки или отправляются. */
    fun waiting() = left.get()

    // ---------- связь ----------
    @Synchronized fun connected(): Int { lane.clear(); return ++epoch }
    @Synchronized fun disconnected() { epoch++; lane.clear() }
    fun hello(e: Int, fack: Boolean) { acks = fack; ready = e }
    fun result(id: String, ok: Boolean) { results[id] = ok }
    /** Следующий кусок для этой связи: вид сообщения и данные. */
    fun next(e: Int): Pair<Char, ByteArray>? {
        while (epoch == e) { val c = lane.poll() ?: return null; if (c.epoch == e) return c.kind to c.data }
        return null
    }

    // ---------- очередь ----------
    /** Файл открываем сразу: «Поделиться» даёт доступ к нему ненадолго. false — открыть не удалось. */
    fun add(ctx: Context, uri: Uri): Boolean {
        val app = ctx.applicationContext; var size = 0L
        restore(app)
        val name = nameOf(ctx, uri) { size = it }
        val fd = runCatching { app.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        val st = if (fd == null) runCatching { app.contentResolver.openInputStream(uri) }.getOrNull() ?: return false else null
        val j = Job(newId(), name, size, app, uri, fd, st, null)
        left.incrementAndGet(); put(j); keepLater(j); return true
    }

    // ---------- очередь на диске ----------
    private fun dir(ctx: Context) = File(ctx.noBackupFilesDir, "outbox").apply { mkdirs() }

    /** Вернуть в очередь файлы, которые не успели уйти до закрытия Phenix. Один раз за запуск. */
    @Synchronized fun restore(ctx: Context) {
        if (restored) return
        restored = true
        runCatching {
            val all = dir(ctx.applicationContext).listFiles().orEmpty().sortedBy { it.name }
            val used = HashSet<String>()
            for (m in all.filter { it.name.endsWith(".json") }) {
                val bin = File(m.path.removeSuffix(".json") + ".bin")
                val o = runCatching { JSONObject(m.readText()) }.getOrNull()
                if (o == null || !bin.exists()) continue
                used += m.name; used += bin.name; left.incrementAndGet()
                put(Job(o.getString("id"), o.getString("name"), bin.length(), ctx.applicationContext, null, null, null, null).apply { copy = bin; meta = m })
            }
            all.filter { it.name !in used }.forEach { it.delete() }     // недописанные копии
        }
    }

    @Synchronized private fun keepLater(j: Job) {
        toKeep.put(j)
        if (keeper == null) keeper = Thread({ while (true) { val x = toKeep.take(); runCatching { keep(x) } } }, "phenix-keep").apply { isDaemon = true; start() }
    }

    /** Скопировать файл из очереди на диск. На связи маленькие файлы уходят за секунды — их не копируем. */
    private fun keep(j: Job) {
        while (!j.done && SyncService.isOnline() && SystemClock.elapsedRealtime() - j.at < 10_000) Thread.sleep(300)
        if (j.done) return
        val d = dir(j.ctx!!)
        if (d.usableSpace < j.size + 500L * 1024 * 1024) return            // места мало: файл останется только в памяти
        val key = "%015d-%05d-%s".format(System.currentTimeMillis(), seq++, j.id)
        val tmp = File(d, "$key.tmp"); val bin = File(d, "$key.bin"); val meta = File(d, "$key.json")
        val ok = runCatching { tmp.outputStream().use { copyTo(j, it) } }.getOrDefault(false)
        synchronized(j) {
            if (!ok || j.done || !tmp.renameTo(bin)) { tmp.delete(); return }
            val mt = File(d, "$key.meta.tmp")
            val saved = runCatching { mt.writeText(JSONObject().put("id", j.id).put("name", j.name).toString()); mt.renameTo(meta) }.getOrDefault(false)
            if (!saved) { mt.delete(); bin.delete(); return }
            j.copy = bin; j.meta = meta
            if (!j.active) { runCatching { j.fd?.close() }; j.fd = null; runCatching { j.stream?.close() }; j.stream = null }
        }
    }

    /** Файл в это же время может отправляться, поэтому читаем по смещению и общую позицию не двигаем. */
    private fun copyTo(j: Job, out: OutputStream): Boolean {
        val buf = java.nio.ByteBuffer.allocate(1 shl 18); var at = 0L
        fun part(): Int? = synchronized(j) {
            if (j.done) null else { buf.clear(); runCatching { FileInputStream(j.fd!!.fileDescriptor).channel.read(buf, at) }.getOrNull() }
        }
        var n = part()
        if (n == null) {                                                   // не обычный файл (например, облако): открываем его ещё раз
            if (j.done) return false
            j.ctx!!.contentResolver.openInputStream(j.uri!!)!!.use { s ->
                val b = ByteArray(1 shl 18)
                while (true) { if (j.done) return false; val k = s.read(b); if (k <= 0) return true; out.write(b, 0, k) }
            }
        }
        while (n != null && n > 0) { out.write(buf.array(), 0, n); at += n; n = part() }
        return n != null
    }
    fun addPad(name: String, data: ByteArray) { pads.incrementAndGet(); put(Job(newId(), name, data.size.toLong(), null, null, null, null, data)) }
    /** «Играй» должно прийти после самого звука. true — встало в очередь за ним. */
    fun afterPads(json: ByteArray): Boolean {
        if (pads.get() == 0) return false
        put(Job("", "", 0, null, null, null, null, null, json)); return true
    }
    private fun newId() = UUID.randomUUID().toString().take(12)
    @Synchronized private fun put(j: Job) {
        jobs.put(j)
        if (worker == null) worker = Thread(::loop, "phenix-files").apply { isDaemon = true; start() }
    }

    fun nameOf(ctx: Context, uri: Uri, size: (Long) -> Unit = {}): String = runCatching {
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            c.getColumnIndex(android.provider.OpenableColumns.SIZE).takeIf { it >= 0 }?.let { size(c.getLong(it).coerceAtLeast(0)) }
            c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { c.getString(it) }
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"

    // ---------- отправка ----------
    private fun loop() {
        while (true) {
            val j = jobs.take()
            if (j.after != null) { SyncService.send(j.after); continue }
            val ok = runCatching { deliver(j) }.getOrDefault(false)
            synchronized(j) {
                j.done = true
                runCatching { j.fd?.close() }; runCatching { j.stream?.close() }
                j.meta?.delete(); j.copy?.delete()                         // сначала запись: без неё копию уберёт следующий запуск
            }
            results.remove(j.id)
            if (j.bytes != null) { pads.decrementAndGet(); continue }
            left.decrementAndGet()
            if (ok) Island.show("ok", "Отправлено на компьютер", j.name) else Island.show("off", "Файл не отправлен", j.name, 4000)
            SyncService.event(if (ok) "sent" else "send_fail", JSONObject().put("name", j.name))
        }
    }

    private fun deliver(j: Job): Boolean {
        var bad = 0; var first = true
        while (true) {
            while (ready != epoch) Thread.sleep(200)            // ждём связь
            val e = epoch
            val src = open(j, first) ?: return false; first = false
            when (attempt(j, src, e)) {
                End.OK -> return true
                End.LOST -> {}                                  // связь оборвалась — всё сначала, когда вернётся
                End.BAD -> { if (++bad >= 3) return false; Thread.sleep(1000) }
            }
        }
    }

    /** Файл с начала. Второй раз поток можно только перемотать или открыть заново — если доступ ещё есть. */
    private fun open(j: Job, first: Boolean): InputStream? = synchronized(j) {
        j.active = true
        j.bytes?.let { return it.inputStream() }
        j.fd?.let { fd ->
            val s = FileInputStream(fd.fileDescriptor)
            if (runCatching { s.channel.position(0) }.isSuccess || (first && j.copy == null)) return s
        }
        j.copy?.let { c -> return runCatching { FileInputStream(c) }.getOrNull()?.also { runCatching { j.stream?.close() }; j.stream = it } }
        if (first) j.stream?.let { return it }
        return runCatching { j.ctx!!.contentResolver.openInputStream(j.uri!!) }.getOrNull()?.also { runCatching { j.stream?.close() }; j.stream = it }
    }

    private fun attempt(j: Job, src: InputStream, e: Int): End {
        results.remove(j.id)
        if (!put(e, 'J', JSONObject().put("t", "file_start").put("id", j.id).put("name", j.name).put("size", j.size))) return End.LOST
        val buf = ByteArray(49152); var done = 0L; var shown = -1
        while (true) {
            results[j.id]?.let { return if (it) End.OK else End.BAD }   // ПК уже принял этот файл или не смог записать
            val n = src.read(buf); if (n <= 0) break
            if (!put(e, 'B', buf.copyOf(n))) return End.LOST
            done += n
            val pc = if (j.size > 0) (done * 20 / j.size).toInt() else 0
            if (pc != shown && j.bytes == null) { shown = pc; Island.progress("up", "Отправляю на компьютер", j.name, if (j.size > 0) (done.toFloat() / j.size).coerceAtMost(1f) else 0f) }
        }
        if (!put(e, 'J', JSONObject().put("t", "file_end").put("id", j.id).put("size", done))) return End.LOST
        while (lane.isNotEmpty()) { if (epoch != e) return End.LOST; Thread.sleep(10) }
        if (epoch != e) return End.LOST
        if (!acks) return End.OK                                        // старый Phenix на ПК не отвечает
        val until = SystemClock.elapsedRealtime() + 60_000
        while (SystemClock.elapsedRealtime() < until) {
            results[j.id]?.let { return if (it) End.OK else End.BAD }
            if (epoch != e) return End.LOST
            Thread.sleep(20)
        }
        return End.BAD
    }

    private fun put(e: Int, kind: Char, o: JSONObject) = put(e, kind, o.toString().toByteArray())
    private fun put(e: Int, kind: Char, data: ByteArray): Boolean {
        val c = Chunk(e, kind, data)
        while (epoch == e) if (lane.offer(c, 200, TimeUnit.MILLISECONDS)) return true
        return false
    }
}

/** Файл с ПК: пишем сразу в «Загрузки/Phenix» — его видят галерея и проводник, и он останется, если удалить Phenix. */
class FileIn(private val ctx: Context, name: String, val size: Long, val id: String) {
    var name = File(name).name.ifEmpty { "file" }; private set
    var got = 0L; private set
    private var uri: Uri? = null
    private var file: File? = null
    private var out: OutputStream? = null

    init {
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(this.name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
        runCatching {
            val u = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, this@FileIn.name); put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Phenix"); put(MediaStore.MediaColumns.IS_PENDING, 1)
            })!!
            uri = u; out = ctx.contentResolver.openOutputStream(u)!!
        }.onFailure {   // «Загрузки» недоступны — в папку приложения, но не поверх старого файла
            abort()
            val dir = ctx.getExternalFilesDir(null)!!; var f = File(dir, this.name); var i = 1
            while (f.exists()) f = File(dir, "${this.name.substringBeforeLast('.')} (${i++})" + this.name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" })
            file = f; this.name = f.name; out = FileOutputStream(f)
        }
    }

    fun write(d: ByteArray) { out!!.write(d); got += d.size }

    /** Закончить приём. want — сколько байт отправил ПК (-1 — старый ПК, не сказал). false — файл не целый и удалён. */
    fun finish(want: Long): Boolean {
        if (want >= 0 && want != got) { abort(); return false }
        return runCatching {
            out!!.close(); out = null
            uri?.let { u ->
                ctx.contentResolver.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                name = FileOut.nameOf(ctx, u)      // если такое имя уже было, Android дописал номер
            }
        }.onFailure { abort() }.isSuccess
    }

    fun abort() {
        runCatching { out?.close() }; out = null
        uri?.let { u -> runCatching { ctx.contentResolver.delete(u, null, null) } }; uri = null
        file?.delete(); file = null
    }

    val path: String get() = uri?.toString() ?: file!!.absolutePath

    companion object {
        private const val CH = "phenix_files"
        private val fresh = ArrayList<String>()        // имена файлов в текущем уведомлении
        private fun prefs(ctx: Context) = ctx.getSharedPreferences("phonesync", Context.MODE_PRIVATE)

        fun viewIntent(ctx: Context, path: String): Intent {
            val u = if (path.startsWith("content://")) Uri.parse(path) else FileProvider.getUriForFile(ctx, "${ctx.packageName}.provider", File(path))
            return Intent(Intent.ACTION_VIEW).setDataAndType(u, ctx.contentResolver.getType(u) ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        /** Последние полученные файлы: экран «Файлы» узнаёт о них, даже если Phenix был закрыт. Новые — первыми. */
        fun recent(ctx: Context): String = prefs(ctx).getString("inbox", null) ?: "[]"
        private fun remember(ctx: Context, f: FileIn) {
            val old = runCatching { JSONArray(recent(ctx)) }.getOrDefault(JSONArray())
            val a = JSONArray().put(JSONObject().put("name", f.name).put("path", f.path).put("size", f.got))
            for (i in 0 until minOf(old.length(), 49)) a.put(old.get(i))
            prefs(ctx).edit().putString("inbox", a.toString()).apply()
        }

        /** Файл сохранён: запомнить и показать уведомление, по нажатию — открыть. */
        fun received(ctx: Context, f: FileIn) {
            remember(ctx, f)
            if (Remote.visible) return                 // Phenix открыт — скажет сам
            runCatching {
                val nm = ctx.getSystemService(NotificationManager::class.java)
                nm.createNotificationChannel(NotificationChannel(CH, "Файлы с компьютера", NotificationManager.IMPORTANCE_DEFAULT))
                val old = nm.activeNotifications.any { it.tag == "file" }
                val names = synchronized(fresh) { if (!old) fresh.clear(); fresh.add(f.name); fresh.toList() }
                val b = NotificationCompat.Builder(ctx, CH).setSmallIcon(android.R.drawable.stat_sys_download_done).setAutoCancel(true).setOnlyAlertOnce(true)
                val go = if (names.size == 1) {
                    b.setContentTitle(f.name).setContentText("Файл с компьютера. Нажмите, чтобы открыть")
                    viewIntent(ctx, f.path)
                } else {                               // много файлов — одно уведомление, а не десятки
                    b.setContentTitle("Файлы с компьютера: ${names.size}").setContentText("Последний: ${f.name}")
                        .setStyle(NotificationCompat.InboxStyle().also { s -> names.takeLast(6).reversed().forEach { s.addLine(it) } })
                    Intent(ctx, MainActivity::class.java).putExtra("open", "files").addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                val open = PendingIntent.getActivity(ctx, if (names.size == 1) f.path.hashCode() else 1, go.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                nm.notify("file", 1, b.setContentIntent(open).build())
            }
        }
    }
}
