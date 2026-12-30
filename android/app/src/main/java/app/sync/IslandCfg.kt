package app.sync

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

/** Настройки острова из «Оформление → Изменить остров»: название, цвет, что показывать в маленьком острове и какие кнопки. */
object IslandCfg {
    val ALL = linkedMapOf("lock" to "Блок", "sleep" to "Сон", "screen" to "Экран", "open" to "Phenix", "play" to "Пауза", "next" to "Дальше", "mute" to "Звук", "pad" to "Звуки")
    @Volatile private var cache: JSONObject? = null

    private fun prefs(c: Context) = c.getSharedPreferences("phonesync", Context.MODE_PRIVATE)
    fun json(c: Context): JSONObject = cache ?: runCatching { JSONObject(prefs(c).getString("island_cfg", "{}")!!) }.getOrDefault(JSONObject()).also { cache = it }
    fun save(c: Context, s: String) { val o = JSONObject(s); prefs(c).edit().putString("island_cfg", o.toString()).apply(); cache = o }

    fun color(c: Context): Int = runCatching { android.graphics.Color.parseColor(json(c).optString("color", "#2BD96B")) }.getOrDefault(0xFF2BD96B.toInt())
    fun hex(c: Context): String = String.format("#%06X", color(c) and 0xFFFFFF)
    /** Своё название или имя компьютера. */
    fun name(c: Context, pc: String): String = json(c).optString("name", "").trim().ifEmpty { pc }
    /** cpu | ram | temp | bat | time | none */
    fun show(c: Context): String = json(c).optString("show", "cpu")
    fun buttons(c: Context): List<String> {
        val a = json(c).optJSONArray("buttons") ?: JSONArray(listOf("lock", "sleep", "screen", "open"))
        return (0 until a.length()).map { a.optString(it) }.filter { it in ALL }.take(4)
    }

    /** Текст маленького острова. */
    fun compact(c: Context, online: Boolean, m: JSONObject): String {
        if (!online) return "ПК"
        fun v(k: String) = m.optDouble(k, -1.0).let { if (it < 0) null else it.toInt() }
        return when (show(c)) {
            "ram" -> v("ram")?.let { "$it%" }
            "temp" -> v("temp")?.let { "$it°" }
            "time" -> java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
            "none" -> ""
            else -> v("cpu")?.let { "$it%" }
        } ?: "ПК"
    }

    /** Нажатие кнопки острова. true — команда ушла на ПК. */
    fun run(c: Context, key: String) {
        when (key) {
            "lock", "sleep" -> SyncService.command(key)
            "play", "next", "mute" -> SyncService.json(JSONObject().put("t", "input").put("k", "key").put("key", key))
            "screen" -> open(c, "pcscreen")
            "pad" -> open(c, "pad")
            else -> open(c, null)
        }
    }
    fun open(c: Context, view: String?) {
        c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).apply { if (view != null) putExtra("open", view) })
    }
}
