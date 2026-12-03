package app.sync

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

/** Экран «Phenix закрылся из-за ошибки»: текст ошибки можно скопировать и прислать. */
class CrashActivity : Activity() {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun pill(c: Int, r: Int) = GradientDrawable().apply { setColor(c); cornerRadius = dp(r).toFloat() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF121214.toInt(); window.navigationBarColor = 0xFF121214.toInt()
        val f = File(filesDir, "crash.txt")
        val report = if (f.exists()) f.readText() else "Текст ошибки не сохранился"
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(56), dp(20), dp(24)); setBackgroundColor(0xFF121214.toInt()) }

        root.addView(TextView(this).apply {
            text = "!"; textSize = 26f; gravity = Gravity.CENTER; setTextColor(0xFF121214.toInt())
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFFF9F0A.toInt()) }
        }, LinearLayout.LayoutParams(dp(56), dp(56)))
        root.addView(TextView(this).apply { text = "Phenix закрылся из-за ошибки"; textSize = 24f; setTextColor(0xFFF5F5F7.toInt()); typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); setPadding(0, dp(18), 0, dp(6)) })
        root.addView(TextView(this).apply { text = "Скопируйте текст ошибки и пришлите разработчику — так её быстро исправят."; textSize = 15f; setTextColor(0xFFA3A3AA.toInt()); setPadding(0, 0, 0, dp(16)) })

        val card = ScrollView(this).apply { background = pill(0xFF1E1E21.toInt(), 22); setPadding(dp(14), dp(14), dp(14), dp(14)) }
        card.addView(TextView(this).apply { text = report; textSize = 11f; setTextColor(0xFF7CF29A.toInt()); typeface = Typeface.MONOSPACE; setTextIsSelectable(true) })
        root.addView(card, LinearLayout.LayoutParams(-1, 0, 1f))

        fun button(label: String, bg: Int, fg: Int, onClick: (TextView) -> Unit) = TextView(this).apply {
            text = label; textSize = 16f; gravity = Gravity.CENTER; setTextColor(fg); typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            background = pill(bg, 18); setOnClickListener { onClick(this) }
        }
        root.addView(button("Скопировать текст ошибки", 0xFF2BD96B.toInt(), 0xFF0B0B0C.toInt()) { b ->
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Phenix", report)); b.text = "Скопировано"
        }, LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(16) })
        root.addView(button("Открыть Phenix снова", 0xFF2A2A2E.toInt(), 0xFFF5F5F7.toInt()) {
            f.delete(); startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)); finish()
        }, LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(10) })
        setContentView(root)
    }
}
