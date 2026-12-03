package app.sync

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/** Экран «Phenix закрылся из-за ошибки» с текстом ошибки, который можно скопировать и прислать. */
class CrashActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val f = File(filesDir, "crash.txt")
        val report = if (f.exists()) f.readText() else "Текст ошибки не сохранился"
        val pad = (20 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad * 2, pad, pad); setBackgroundColor(Color.BLACK) }
        root.addView(TextView(this).apply { text = "Phenix закрылся из-за ошибки"; textSize = 22f; setTextColor(Color.WHITE) })
        root.addView(TextView(this).apply { text = "Скопируйте текст ниже и пришлите разработчику — так ошибку быстро исправят."; setTextColor(Color.parseColor("#A3A3AA")); setPadding(0, pad / 2, 0, pad / 2) })
        root.addView(Button(this).apply {
            text = "Скопировать текст ошибки"
            setOnClickListener {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Phenix", report))
                Toast.makeText(this@CrashActivity, "Скопировано", Toast.LENGTH_SHORT).show()
            }
        })
        root.addView(Button(this).apply {
            text = "Открыть Phenix снова"
            setOnClickListener { f.delete(); startActivity(Intent(this@CrashActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)); finish() }
        })
        root.addView(ScrollView(this).apply { addView(TextView(this@CrashActivity).apply { text = report; textSize = 11f; setTextColor(Color.parseColor("#7CF29A")); setTextIsSelectable(true) }) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }
}
