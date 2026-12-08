package app.sync

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.pm.PackageInstaller
import android.os.Build
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Облачное обновление приложения из GitHub Releases: latest.json → APK → проверка SHA-256 → установка через PackageInstaller.
 *  Phenix ставит обновление сам; Android может один раз спросить «Обновить?» (дальше Phenix — «установщик» самого себя
 *  и вопросов нет). Новая версия должна быть подписана тем же ключом. */
object Updater {
    private const val REPO = "rasp3062-design/phenix"
    private const val LATEST = "https://github.com/$REPO/releases/latest/download/latest.json"
    private val http by lazy { OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build() }

    fun current(c: Context): String = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull() ?: "0.0.0"

    private fun v(s: String) = s.trimStart('v').split('.').map { it.toIntOrNull() ?: 0 } + listOf(0, 0, 0)
    fun newer(remote: String, local: String): Boolean {
        val r = v(remote); val l = v(local)
        if (l.take(3) == listOf(0, 0, 0)) return false      // своя сборка без версии не обновляется
        for (i in 0 until 3) if (r[i] != l[i]) return r[i] > l[i]
        return false
    }

    /** Сведения о новой версии или null. Вызывать не из главного потока. */
    fun check(c: Context): JSONObject? {
        http.newCall(Request.Builder().url(LATEST).header("User-Agent", "Phenix-updater").build()).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            val j = JSONObject(r.body!!.string())
            return if (newer(j.optString("version"), current(c))) j else null
        }
    }

    /** Скачать APK (проверка размера и SHA-256) и открыть окно установки. progress — 0…1. */
    fun install(c: Context, apk: JSONObject, progress: (Float) -> Unit) {
        val url = apk.getString("url"); val size = apk.getLong("size"); val want = apk.getString("sha256").lowercase()
        require(url.startsWith("https://github.com/$REPO/releases/download/")) { "чужая ссылка" }
        val dir = File(c.getExternalFilesDir(null), "update").apply { mkdirs() }
        val out = File(dir, "Phenix.apk"); val part = File(dir, "Phenix.apk.part")
        val md = MessageDigest.getInstance("SHA-256"); var got = 0L; var shown = -1
        http.newCall(Request.Builder().url(url).header("User-Agent", "Phenix-updater").build()).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            r.body!!.byteStream().use { inp -> part.outputStream().use { o ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = inp.read(buf); if (n < 0) break
                    o.write(buf, 0, n); md.update(buf, 0, n); got += n
                    val p = (got * 50 / size).toInt(); if (p != shown) { shown = p; progress(got.toFloat() / size) }
                }
            } }
        }
        val hex = md.digest().joinToString("") { "%02x".format(it) }
        if (got != size || hex != want) { part.delete(); throw java.io.IOException("файл обновления повреждён — попробуйте ещё раз") }
        out.delete(); part.renameTo(out)
        open(c, out)
    }

    private fun open(c: Context, f: File) {
        if (!c.packageManager.canRequestPackageInstalls()) {   // один раз: «Разрешить установку из этого источника»
            c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            pending = f; return
        }
        runCatching { session(c, f) }.onFailure {   // запасной путь — обычное окно установки
            val uri = FileProvider.getUriForFile(c, "${c.packageName}.provider", f)
            c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Установка «изнутри»: без лишних окон, если Android разрешает (Phenix обновляет сам себя). */
    private fun session(c: Context, f: File) {
        val pi = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(c.packageName); setSize(f.length())
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            if (Build.VERSION.SDK_INT >= 34) setRequestUpdateOwnership(true)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("Phenix.apk", 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o) }; s.fsync(o) }
            val back = PendingIntent.getBroadcast(c, id, Intent(c, UpdateDone::class.java).setPackage(c.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            s.commit(back.intentSender)
        }
    }

    /** APK, ждущий разрешения «Установка из этого источника»: после возврата в приложение откроем установку. */
    @Volatile var pending: File? = null
    fun resume(c: Context) { val f = pending ?: return; if (c.packageManager.canRequestPackageInstalls()) { pending = null; open(c, f) } }
}

/** Ответ PackageInstaller: нужно подтверждение — показываем окно Android; ошибка — сообщаем в интерфейс. */
class UpdateDone : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        fun ui(j: org.json.JSONObject) = c.sendBroadcast(Intent(SyncService.ACTION_EVENT).setPackage(c.packageName).putExtra("type", "update_prog").putExtra("json", j.toString()))
        when (st) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                confirm?.let { runCatching { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit   // приложение уже заменено и перезапустится
            else -> ui(org.json.JSONObject().put("err", when (st) {
                PackageInstaller.STATUS_FAILURE_ABORTED -> "Установка отменена"
                PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "Обновление подписано другим ключом — удалите Phenix и поставьте новую версию вручную"
                PackageInstaller.STATUS_FAILURE_STORAGE -> "Не хватает места на телефоне"
                else -> "Не установилось: " + (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "ошибка Android")
            }))
        }
    }
}

/** После обновления: Phenix снова на связи с компьютером, даже если приложение не открывали. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED &&
            c.getSharedPreferences("phonesync", Context.MODE_PRIVATE).contains("pairing")) runCatching { SyncService.start(c) }
    }
}
