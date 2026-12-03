package app.sync

import android.app.Application
import android.content.Intent
import android.os.Process
import java.io.File
import kotlin.system.exitProcess

/** Если приложение падает — сохраняем причину и показываем её, а не просто закрываемся. */
class PhenixApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Thread.setDefaultUncaughtExceptionHandler { _, e ->
            runCatching {
                val text = "Phenix ${packageManager.getPackageInfo(packageName, 0).versionName}, Android ${android.os.Build.VERSION.RELEASE}, " +
                    "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n\n" + e.stackTraceToString()
                File(filesDir, "crash.txt").writeText(text)
                startActivity(Intent(this, CrashActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            }
            Process.killProcess(Process.myPid()); exitProcess(10)
        }
    }
}
