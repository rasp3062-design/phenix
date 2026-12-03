package app.sync

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import org.json.JSONObject

/**
 * Сопряжение с ПК: камера на весь экран, рамка с бегущей линией, фонарик и ввод вручную.
 * Только вертикально (задано в манифесте).
 */
class QrScanActivity : AppCompatActivity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(Screen.fit(base))

    private lateinit var camera: BarcodeView
    private lateinit var overlay: ScanOverlayView
    private lateinit var hint: TextView
    private lateinit var torchBtn: TextView
    private var torch = false
    private var handled = false
    private val accent by lazy {
        listOf(0xFF2BD96B, 0xFF0A84FF, 0xFFFF9F0A, 0xFFBF5AF2, 0xFFFF375F)[getSharedPreferences("ui", MODE_PRIVATE).getInt("accent", 0).coerceIn(0, 4)].toInt()
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun pill(color: Int, r: Int = 26) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) camera.resume() else showNoCamera()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT; window.navigationBarColor = Color.TRANSPARENT
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = false

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        camera = BarcodeView(this).apply {
            decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
            decodeContinuous(BarcodeCallback { r -> r.text?.let { onCode(it) } })
        }
        overlay = ScanOverlayView(this, accent)
        root.addView(camera, FrameLayout.LayoutParams(-1, -1))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))

        // Верх: закрыть + заголовок
        val top = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        top.addView(TextView(this).apply {
            text = "✕"; textSize = 18f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = pill(0x33FFFFFF, 22); contentDescription = "Закрыть"
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        top.addView(TextView(this).apply {
            text = "Наведите камеру на QR-код"; textSize = 24f; setTextColor(Color.WHITE)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); setPadding(0, dp(18), 0, dp(6))
        })
        hint = TextView(this).apply {
            text = "На компьютере: значок Phenix у часов → «Подключить телефон (QR)»"
            textSize = 15f; setTextColor(0xFFC7C7CC.toInt()); setLineSpacing(0f, 1.15f)
        }
        top.addView(hint)
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // Низ: фонарик и ввод вручную
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(dp(20), 0, dp(20), dp(24)) }
        fun btn(label: String, onClick: () -> Unit) = TextView(this).apply {
            text = label; textSize = 15f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            background = pill(0x33FFFFFF); setOnClickListener { onClick() }
        }
        torchBtn = btn("Фонарик") { toggleTorch() }
        bottom.addView(torchBtn, LinearLayout.LayoutParams(0, dp(54), 1f).apply { marginEnd = dp(10) })
        bottom.addView(btn("Ввести вручную") { manual() }, LinearLayout.LayoutParams(0, dp(54), 1f))
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, ins ->
            val b = ins.getInsets(WindowInsetsCompat.Type.systemBars())
            top.setPadding(dp(20), b.top + dp(8), dp(20), 0)
            bottom.setPadding(dp(20), 0, dp(20), b.bottom + dp(24))
            ins
        }
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) camera.resume()
        else askCamera.launch(Manifest.permission.CAMERA)
    }
    override fun onPause() { camera.pause(); super.onPause() }

    private fun toggleTorch() {
        torch = !torch; camera.setTorch(torch)
        torchBtn.background = pill(if (torch) accent else 0x33FFFFFF)
        torchBtn.setTextColor(if (torch) 0xFF0B0B0C.toInt() else Color.WHITE)
    }

    private fun isPhenix(text: String) = runCatching { JSONObject(text).run { has("pc") && has("room") } }.getOrDefault(false)

    private fun onCode(text: String) {
        if (handled) return
        if (!isPhenix(text)) { hint.text = "Это не QR-код Phenix. Наведите на код на экране компьютера"; hint.setTextColor(0xFFFF8A8A.toInt()); return }
        handled = true
        camera.pause()
        overlay.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        overlay.found { setResult(Activity.RESULT_OK, Intent().putExtra("pairing", text.trim())); finish(); overridePendingTransition(0, android.R.anim.fade_out) }
    }

    /** Ввод текста QR-кода вручную — в выдвижной панели снизу. */
    private fun manual() {
        val sheet = BottomSheetDialog(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(14), dp(20), dp(28))
            background = GradientDrawable().apply { setColor(0xFF1E1E21.toInt()); cornerRadii = FloatArray(8) { if (it < 4) dp(28).toFloat() else 0f } }
        }
        box.addView(View(this).apply { background = pill(0xFF3A3A3F.toInt(), 3) }, LinearLayout.LayoutParams(dp(40), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(16) })
        box.addView(TextView(this).apply { text = "Ввести код вручную"; textSize = 20f; setTextColor(Color.WHITE); typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) })
        box.addView(TextView(this).apply {
            text = "Если камера не видит код: на компьютере откройте файл pair-code.txt в папке .phenix (в папке пользователя), скопируйте текст и вставьте сюда."
            textSize = 14f; setTextColor(0xFFA3A3AA.toInt()); setPadding(0, dp(6), 0, dp(14))
        })
        val field = EditText(this).apply {
            hint = "{\"v\":1,\"pc\":\"…\"}"; setHintTextColor(0xFF6E6E76.toInt()); setTextColor(Color.WHITE); textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE; minLines = 3; gravity = Gravity.TOP
            background = pill(0xFF2A2A2E.toInt(), 16); setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        box.addView(field)
        val err = TextView(this).apply { textSize = 13f; setTextColor(0xFFFF8A8A.toInt()); setPadding(dp(4), dp(6), 0, 0); visibility = View.GONE }
        box.addView(err)
        box.addView(TextView(this).apply {
            text = "Подключить"; textSize = 16f; gravity = Gravity.CENTER; setTextColor(0xFF0B0B0C.toInt())
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); background = pill(accent, 18)
            setOnClickListener {
                val t = field.text.toString().trim()
                if (isPhenix(t)) { sheet.dismiss(); handled = true; setResult(Activity.RESULT_OK, Intent().putExtra("pairing", t)); finish() }
                else { err.text = "Это не похоже на код Phenix. Скопируйте текст целиком, вместе с { }"; err.visibility = View.VISIBLE }
            }
        }, LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(14) })
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { err.visibility = View.GONE }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        sheet.setContentView(box)
        (box.parent as? View)?.setBackgroundColor(Color.TRANSPARENT)
        sheet.show()
    }

    private fun showNoCamera() {
        hint.text = "Нет доступа к камере. Нажмите здесь, чтобы разрешить его в настройках, или введите код вручную."
        hint.setTextColor(0xFFFFC56B.toInt())
        hint.setOnClickListener { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
    }
}
