package app.sync

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import org.json.JSONObject

/**
 * «Поделиться → Phenix» из любого приложения: файлы и фото уходят на ПК, ссылка открывается
 * в браузере компьютера, обычный текст попадает в буфер обмена ПК. Своего окна нет.
 */
class ShareActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val prefs = getSharedPreferences("phonesync", MODE_PRIVATE)
        if (!prefs.contains("pairing")) {
            Toast.makeText(this, "Сначала подключите компьютер в Phenix", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java)); finish(); return
        }
        runCatching { SyncService.start(this) }
        val uris = streams(intent)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        val on = SyncService.isOnline(); val later = "Компьютер не на связи. "
        val msg = when {
            uris.isNotEmpty() -> {
                val n = uris.count { SyncService.sendFile(this, it) }
                if (n == 0) "Не удалось открыть файл" else (if (on) "Отправляю на компьютер" else later + "Отправлю, когда он появится") + if (n > 1) ", файлов: $n" else ""
            }
            text.isNotEmpty() -> {
                val url = Regex("""https?://\S+""").find(text)?.value
                if (url != null) { SyncService.json(JSONObject().put("t", "open_url").put("url", url)); if (on) "Ссылка откроется на компьютере" else later + "Ссылка откроется, когда он появится" }
                else { SyncService.json(JSONObject().put("t", "clip").put("text", text.take(20000))); if (on) "Текст отправлен на компьютер" else later + "Текст уйдёт, когда он появится" }
            }
            else -> "Нечего отправлять"
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        finish()
    }

    @Suppress("DEPRECATION")
    private fun streams(i: Intent): List<Uri> = when (i.action) {
        Intent.ACTION_SEND -> listOfNotNull(if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra(Intent.EXTRA_STREAM))
        Intent.ACTION_SEND_MULTIPLE -> (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()
        else -> emptyList()
    }
}
