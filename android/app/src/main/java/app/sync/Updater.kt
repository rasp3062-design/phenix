package app.sync

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Облачное обновление приложения из GitHub Releases: latest.json → APK → проверка SHA-256 → окно установки Android.
 *  Без магазина Android всегда сам спрашивает «Обновить?», а новая версия должна быть подписана тем же ключом. */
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
        val uri = FileProvider.getUriForFile(c, "${c.packageName}.provider", f)
        c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** APK, ждущий разрешения «Установка из этого источника»: после возврата в приложение откроем установку. */
    @Volatile var pending: File? = null
    fun resume(c: Context) { val f = pending ?: return; if (c.packageManager.canRequestPackageInstalls()) { pending = null; open(c, f) } }
}
