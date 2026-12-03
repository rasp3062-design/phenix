package app.sync

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.json.JSONObject

/**
 * Сопряжение с ПК: сразу открывает камеру и сканирует QR-код с экрана компьютера.
 * Если камера недоступна — можно вставить текст QR-кода вручную.
 */
class QrScanActivity : AppCompatActivity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(Screen.fit(base))

    private val scanner = registerForActivityResult(ScanContract()) { result ->
        val text = result.contents
        if (text == null) return@registerForActivityResult          // закрыли камеру — остаёмся на экране с выбором
        if (!accept(text)) Toast.makeText(this, "Это не QR-код Phenix. Наведите камеру на код на экране компьютера", Toast.LENGTH_LONG).show()
    }

    private fun scan() = scanner.launch(ScanOptions().apply {
        setDesiredBarcodeFormats(ScanOptions.QR_CODE)
        setPrompt("Наведите камеру на QR-код на экране компьютера")
        setBeepEnabled(false)
        setOrientationLocked(true)   // только вертикально
    })

    /** Проверяем, что это код Phenix, и возвращаем его в главный экран. */
    private fun accept(text: String): Boolean {
        val ok = runCatching { JSONObject(text).run { has("pc") && has("room") } }.getOrDefault(false)
        if (ok) { setResult(Activity.RESULT_OK, Intent().putExtra("pairing", text.trim())); finish() }
        return ok
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, pad * 3, pad, pad); setBackgroundColor(Color.BLACK)
        }
        val title = TextView(this).apply { text = "Подключение к компьютеру"; textSize = 24f; setTextColor(Color.WHITE) }
        val sub = TextView(this).apply {
            text = "На компьютере откройте Phenix → «Подключить телефон (QR)» и отсканируйте код."
            textSize = 15f; setTextColor(Color.parseColor("#A3A3AA")); setPadding(0, pad / 2, 0, pad)
        }
        val scanBtn = Button(this).apply { text = "Сканировать QR-код"; setOnClickListener { scan() } }
        val manual = TextView(this).apply {
            text = "Камера не работает? Вставьте текст из QR-кода:"
            setTextColor(Color.parseColor("#A3A3AA")); setPadding(0, pad, 0, pad / 3)
        }
        val et = EditText(this).apply { hint = "{\"v\":1,\"pc\":…}"; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); minLines = 3 }
        val ok = Button(this).apply {
            text = "Подключить"
            setOnClickListener { if (!accept(et.text.toString())) Toast.makeText(this@QrScanActivity, "Текст не похож на код Phenix", Toast.LENGTH_SHORT).show() }
        }
        listOf(title, sub, scanBtn, manual, et, ok).forEach { root.addView(it, LinearLayout.LayoutParams(-1, -2)) }
        setContentView(root)
        if (savedInstanceState == null) scan()   // камера открывается сразу
    }
}
