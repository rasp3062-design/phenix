package app.sync

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/** Телефон как веб-камера: картинка идёт в «Phenix Camera» на компьютере. */
class CameraActivity : AppCompatActivity() {
    companion object { @Volatile var instance: CameraActivity? = null }

    private lateinit var preview: PreviewView
    private lateinit var chip: TextView
    private var front = false
    private var sentW = 0; private var sentH = 0
    private var last = 0L
    private val worker = Executors.newSingleThreadExecutor()
    private val out = ByteArrayOutputStream()

    private val askCam = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) bind() else finish() }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        instance = this; Island.live(cam = true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val d = resources.displayMetrics.density
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FIT_CENTER }
        root.addView(preview, FrameLayout.LayoutParams(-1, -1))

        chip = TextView(this).apply {
            text = "Подключаю камеру…"; setTextColor(Color.WHITE); textSize = 14f
            setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
            background = GradientDrawable().apply { cornerRadius = 40 * d; setColor(0xCC000000.toInt()) }
            setCompoundDrawablesRelativeWithIntrinsicBounds(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF2BD96B.toInt()); setSize((8 * d).toInt(), (8 * d).toInt()) }, null, null, null)
            compoundDrawablePadding = (10 * d).toInt()
        }
        root.addView(chip, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins((20 * d).toInt(), (20 * d).toInt(), 0, 0) })

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding((8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt())
            background = GradientDrawable().apply { cornerRadius = 40 * d; setColor(0xD9282830.toInt()) }
        }
        fun btn(icon: Int, bg: Int, desc: String, on: () -> Unit) = ImageButton(this).apply {
            setImageResource(icon); setColorFilter(Color.WHITE); contentDescription = desc
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
            setOnClickListener { on() }
            bar.addView(this, LinearLayout.LayoutParams((56 * d).toInt(), (56 * d).toInt()).apply { setMargins((4 * d).toInt(), 0, (4 * d).toInt(), 0) })
        }
        btn(android.R.drawable.ic_popup_sync, 0xFF3A3A40.toInt(), "Сменить камеру") { front = !front; bind() }
        btn(android.R.drawable.ic_menu_close_clear_cancel, 0xFFFF5A5F.toInt(), "Выключить камеру") { finish() }
        root.addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (24 * d).toInt() })
        setContentView(root)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) bind()
        else askCam.launch(Manifest.permission.CAMERA)
    }

    private fun bind() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            val cp = f.get(); cp.unbindAll()
            val sel = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()
            val pv = Preview.Builder().setResolutionSelector(sel).build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            val an = ImageAnalysis.Builder().setResolutionSelector(sel).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888).build()
            an.setAnalyzer(worker) { img -> img.use { frame(it) } }
            runCatching {
                cp.bindToLifecycle(this, if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, pv, an)
                chip.text = if (SyncService.isOnline()) "Камера для компьютера · «Phenix Camera»" else "Нет связи с компьютером"
            }.onFailure { chip.text = "Камера недоступна: ${it.message}" }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun frame(img: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        if (now - last < 45) return          // до ~22 кадров в секунду
        last = now
        var bmp = img.toBitmap()
        val rot = img.imageInfo.rotationDegrees
        if (rot != 0) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot.toFloat()) }, true)
        if (bmp.width != sentW || bmp.height != sentH) {   // размер поменялся (повернули телефон) — пересоздаём камеру на ПК
            sentW = bmp.width; sentH = bmp.height
            SyncService.json(JSONObject().put("t", "cam_start").put("w", sentW).put("h", sentH))
        }
        out.reset(); bmp.compress(Bitmap.CompressFormat.JPEG, 70, out)
        SyncService.sendMedia('V', out.toByteArray())
    }

    override fun onDestroy() {
        if (instance === this) { instance = null; Island.live(cam = false) }
        SyncService.json(JSONObject().put("t", "cam_stop"))
        worker.shutdown()
        super.onDestroy()
    }
}
