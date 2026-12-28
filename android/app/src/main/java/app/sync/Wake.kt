package app.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Включение компьютера (Wake-on-LAN): «магический пакет» в домашнюю сеть с MAC-адресом ПК.
 * Адреса ПК сам присылает при каждой связи (hello.wol); храним их вместе с сопряжением — у нового ПК они свои.
 * Не из дома: тот же пакет уходит на адрес роутера (home), а роутер по правилу проброса порта отдаёт его ПК.
 * Через сервер Phenix нельзя: выключенный компьютер к нему не подключён.
 */
object Wake {
    private const val TRY_MS = 120_000L
    @Volatile private var until = 0L
    private var worker: Thread? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("phonesync", Context.MODE_PRIVATE)
    private fun targets(ctx: Context): JSONArray? = runCatching {
        JSONObject(prefs(ctx).getString("pairing", null) ?: return null).optJSONArray("wol")
    }.getOrNull()?.takeIf { it.length() > 0 }

    fun known(ctx: Context) = targets(ctx) != null

    /** Запомнить адреса из hello. Пустой список (старый Phenix на ПК, сбой) прежние не стирает. */
    fun save(ctx: Context, hello: JSONObject) {
        val w = hello.optJSONArray("wol")?.takeIf { it.length() > 0 } ?: return
        val p = JSONObject(prefs(ctx).getString("pairing", null) ?: return)
        if (p.optJSONArray("wol")?.toString() != w.toString()) prefs(ctx).edit().putString("pairing", p.put("wol", w).toString()).apply()
    }

    /** Домашний адрес из настроек: «имя[:порт]», порт по умолчанию 9. null — не похоже на адрес. */
    fun parseHome(s: String): Pair<String, Int>? {
        val m = Regex("""([A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?)(?::(\d{1,5}))?""").matchEntire(s.trim().substringAfter("://").trimEnd('/')) ?: return null
        val port = m.groupValues[2].ifEmpty { "9" }.toInt()
        return if ('.' in m.groupValues[1] && port in 1..65535) m.groupValues[1] to port else null
    }
    fun home(ctx: Context): String = prefs(ctx).getString("wake_home", "") ?: ""
    /** Пустая строка — включать только из дома. false — адрес не подошёл, прежний остался. */
    fun setHome(ctx: Context, s: String): Boolean {
        val v = if (s.isBlank()) "" else parseHome(s)?.let { "${it.first}:${it.second}" } ?: return false
        prefs(ctx).edit().putString("wake_home", v).apply(); return true
    }

    /** Пакеты на роутер через любой интернет. false — адрес не задан или не найден. */
    private fun sendHome(ctx: Context, list: JSONArray): Boolean = runCatching {
        val (host, port) = parseHome(home(ctx)) ?: return false
        val a = InetAddress.getAllByName(host).firstOrNull { it is Inet4Address } ?: return false   // каждый раз заново: домашний IP меняется
        var sent = false
        DatagramSocket().use { s ->
            for (i in 0 until list.length()) packet(list.optJSONObject(i)?.optString("mac") ?: "")?.let { s.send(DatagramPacket(it, it.size, a, port)); sent = true }
        }
        sent
    }.getOrDefault(false)

    /** 6 байт FF и 16 раз MAC. */
    fun packet(mac: String): ByteArray? {
        val m = mac.split(":", "-").mapNotNull { it.toIntOrNull(16)?.toByte() }.toByteArray()
        if (m.size != 6) return null
        return ByteArray(102) { if (it < 6) 0xFF.toByte() else m[it % 6] }
    }

    fun broadcast(ip: ByteArray, prefix: Int) = ByteArray(4) { i ->
        val host = (8 - (prefix - i * 8).coerceIn(0, 8))              // сколько бит этого байта — номер устройства
        (ip[i].toInt() or ((1 shl host) - 1)).toByte()
    }

    /** Домашние сети телефона. Мобильный интернет и VPN не годятся: пакет не дойдёт до ПК. */
    @Suppress("DEPRECATION")
    private fun networks(ctx: Context): List<Pair<Network, List<InetAddress>>> {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks.mapNotNull { n ->
            val c = cm.getNetworkCapabilities(n) ?: return@mapNotNull null
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
            if (!c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return@mapNotNull null
            n to cm.getLinkProperties(n)?.linkAddresses.orEmpty().filter { it.address is Inet4Address }
                .map { InetAddress.getByAddress(broadcast(it.address.address, it.prefixLength)) }
        }
    }

    /** Разослать пакеты один раз. false — ни один не ушёл. */
    private fun send(ctx: Context, list: JSONArray): Boolean {
        var sent = false
        for ((net, own) in networks(ctx)) runCatching {
            DatagramSocket().use { s ->
                s.broadcast = true; net.bindSocket(s)
                for (i in 0 until list.length()) {
                    val t = list.optJSONObject(i) ?: continue
                    val data = packet(t.optString("mac")) ?: continue
                    val to = own + listOfNotNull(InetAddress.getByName("255.255.255.255"), ip(t.optString("bc")))
                    for (a in to.distinct()) for (port in intArrayOf(9, 7))
                        runCatching { s.send(DatagramPacket(data, data.size, a, port)); sent = true }
                }
            }
        }
        return sent
    }

    /** Только цифровой адрес: имя ушло бы в DNS. */
    private fun ip(s: String) = s.takeIf { Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(it) }?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }

    /** Включить ПК. Две минуты повторяем пакет и ищем компьютер. Ответ: sent · remote (только через интернет) · nohome (домашний адрес не найден) · nowifi · unknown. Не из главного потока. */
    @Synchronized fun start(ctx: Context): String {
        val c = ctx.applicationContext
        val list = targets(c) ?: return "unknown"
        val lan = send(c, list); val far = sendHome(c, list)
        if (!lan && !far) return if (home(c).isEmpty()) "nowifi" else "nohome"
        until = SystemClock.elapsedRealtime() + TRY_MS
        if (worker?.isAlive != true) worker = Thread({
            while (!SyncService.isOnline() && SystemClock.elapsedRealtime() < until) {
                SyncService.kick()                                  // не ждать паузу до 30 с: ПК может появиться в любой момент
                runCatching { Thread.sleep(4000) }
                if (!SyncService.isOnline()) runCatching { val t = targets(c) ?: list; send(c, t); sendHome(c, t) }
            }
        }, "phenix-wake").apply { isDaemon = true; start() }
        return if (lan) "sent" else "remote"
    }
}
