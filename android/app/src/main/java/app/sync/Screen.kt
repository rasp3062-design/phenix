package app.sync

import android.content.Context
import android.content.res.Configuration

/**
 * Подстройка под любой экран: интерфейс рассчитан на ширину 392 dp, а на телефоне
 * с другой плотностью точек (DPI) или «размером экрана» в настройках масштабируется так,
 * чтобы занимать ту же долю ширины. Крупный шрифт из настроек учитывается, но не ломает вёрстку.
 */
object Screen {
    private const val DESIGN_WIDTH_DP = 392f

    fun fit(base: Context): Context {
        val dm = base.resources.displayMetrics
        val conf = Configuration(base.resources.configuration)
        val shortSide = minOf(dm.widthPixels, dm.heightPixels)
        conf.densityDpi = (shortSide * 160f / DESIGN_WIDTH_DP).toInt().coerceIn(120, 640)
        conf.fontScale = conf.fontScale.coerceIn(0.85f, 1.15f)
        return base.createConfigurationContext(conf)
    }
}
