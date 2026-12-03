package app.sync

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** Простой экран ввода QR-данных вручную (вставить JSON из QR-считывателя).
 *  Для полноценного сканирования подключите https://github.com/journeyapps/zxing-android-embedded */
class QrScanActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL; setPadding(48, 80, 48, 48)
        }
        val hintView = TextView(this).apply { text = "Нажмите «Сканировать» в камере или вставьте JSON из QR вручную:" }
        val et = EditText(this).apply { hint = "{ \"v\":1, \"pc\":\"...\", ... }"; minHeight = 160 }
        val btn = Button(this).apply { text = "Подтвердить" }
        root.addView(hintView); root.addView(et); root.addView(btn)
        setContentView(root)
        btn.setOnClickListener {
            val json = et.text.toString().trim()
            if (json.startsWith("{")) {
                setResult(Activity.RESULT_OK, Intent().putExtra("pairing", json)); finish()
            }
        }
    }
}
