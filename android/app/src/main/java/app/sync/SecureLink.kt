package app.sync
// Ядро Android-клиента. minSdk 33 (HyperOS 3 = Android 16): Ed25519/X25519/ChaCha20 есть в системе, без сторонних библиотек.
// Зависимость для реле: com.squareup.okhttp3:okhttp. Разрешения: INTERNET, ACCESS_NETWORK_STATE, CHANGE_WIFI_MULTICAST_STATE.
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.*
import java.net.*
import java.nio.ByteBuffer
import java.security.*
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.*
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
private val ED_PFX = hex("302a300506032b6570032100"); private val X_PFX = hex("302a300506032b656e032100")
private fun raw(k: PublicKey) = k.encoded.takeLast(32).toByteArray()
private fun edPub(r: ByteArray) = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(ED_PFX + r))
private fun xPub(r: ByteArray) = KeyFactory.getInstance("XDH").generatePublic(X509EncodedKeySpec(X_PFX + r))
private fun hmac(k: ByteArray, d: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(k, "HmacSHA256")); doFinal(d) }
private fun sha256(d: ByteArray) = MessageDigest.getInstance("SHA-256").digest(d)
private fun hkdf64(ikm: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
    val prk = hmac(salt, ikm); val t1 = hmac(prk, info + 1); return t1 + hmac(prk, t1 + info + 2)
}

/** Долговременный ключ телефона. Сохраните priv.encoded (PKCS8) в зашифрованном виде через Android Keystore (AES-GCM). */
class Identity(val priv: PrivateKey, val pub: ByteArray) {
    companion object { fun create(): Identity { val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); return Identity(kp.private, raw(kp.public)) } }
}

/** Данные из QR, который показывает агент на ПК. */
class Pairing(val pcPub: ByteArray, val room: ByteArray, val psk: ByteArray?, val relay: String, val relayToken: String)

class Session(private val sk: ByteArray, private val rk: ByteArray, val wire: Wire) {
    private var sn = 0L; private var rn = 0L
    private fun nonce(n: Long) = ByteArray(12).also { ByteBuffer.wrap(it).putLong(4, n) }
    private fun run(mode: Int, key: ByteArray, n: Long, d: ByteArray) = Cipher.getInstance("ChaCha20-Poly1305")
        .run { init(mode, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce(n))); doFinal(d) }
    @Synchronized fun send(kind: Char, data: ByteArray) = wire.send(run(Cipher.ENCRYPT_MODE, sk, sn++, byteArrayOf(kind.code.toByte()) + data))
    fun recv(): Pair<Char, ByteArray> { val p = run(Cipher.DECRYPT_MODE, rk, rn++, wire.recv()); return p[0].toInt().toChar() to p.copyOfRange(1, p.size) }
}

interface Wire { fun send(b: ByteArray); fun recv(): ByteArray; fun close(); fun patience(ms: Int) {} }

/** Текущая попытка подключения: её можно прервать, если сменилась сеть или отсканировали новый код. */
object Attempt {
    @Volatile private var wire: Wire? = null
    @Volatile var stopped = false; private set
    fun begin() { stopped = false; wire = null }
    fun use(w: Wire) { wire = w; check() }
    fun check() { if (stopped) { runCatching { wire?.close() }; throw IOException("прервано") } }
    fun end() { wire = null }
    fun stop() { stopped = true; runCatching { wire?.close() } }
}

class TcpWire(host: String, port: Int, readTimeout: Int = 0) : Wire {
    private val s = Socket().apply { connect(InetSocketAddress(host, port), 2500); soTimeout = readTimeout }
    private val i = DataInputStream(s.getInputStream().buffered()); private val o = DataOutputStream(s.getOutputStream().buffered())
    override fun send(b: ByteArray) = synchronized(o) { o.writeInt(b.size); o.write(b); o.flush() }
    override fun recv(): ByteArray { val n = i.readInt(); require(n in 1..(1 shl 20)); return ByteArray(n).also { i.readFully(it) } }
    override fun close() = s.close()
    override fun patience(ms: Int) { s.soTimeout = ms }
}

class WsWire(url: String) : Wire {
    private val q = LinkedBlockingQueue<ByteArray>()
    @Volatile private var dead = false
    /** Приветствие: сервер не хранит его, поэтому, если ПК вошёл в комнату позже телефона, повторяем. */
    @Volatile var hello: ByteArray? = null
    @Volatile var pcHere: Boolean? = null; private set
    private fun end() { dead = true; q.put(ByteArray(0)) }
    private val ws = OkHttpClient().newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
        override fun onMessage(w: WebSocket, bytes: ByteString) { q.put(bytes.toByteArray()) }
        override fun onMessage(w: WebSocket, text: String) {   // «presence»: кто сейчас в комнате
            val m = runCatching { org.json.JSONObject(text) }.getOrNull() ?: return
            if (!m.has("pc")) return
            val here = m.optBoolean("pc"); val was = pcHere; pcHere = here
            if (here && was == false) hello?.let { w.send(it.toByteString()) }
        }
        override fun onFailure(w: WebSocket, t: Throwable, r: Response?) = end()
        override fun onClosing(w: WebSocket, code: Int, reason: String) { w.close(1000, null); end() }
        override fun onClosed(w: WebSocket, code: Int, reason: String) = end()
    })
    /** Ждём, пока уйдёт уже набранное: если накопится 16 МБ (большой файл, слабый интернет), OkHttp сам рвёт связь. */
    override fun send(b: ByteArray) {
        while (!dead && ws.queueSize() > 512 * 1024) Thread.sleep(5)
        if (dead || !ws.send(b.toByteString())) throw IOException("closed")
    }
    override fun recv(): ByteArray = (q.poll(10, TimeUnit.SECONDS) ?: error("timeout")).also { check(it.isNotEmpty()) { "closed" } }
    override fun close() { ws.close(1000, null); end() }
}

/** Вы — инициатор: шлёте hello первым. Ключи сессии одноразовые (прямая секретность). */
fun handshake(id: Identity, p: Pairing, wire: Wire): Session {
    val e = KeyPairGenerator.getInstance("X25519").generateKeyPair(); val ep = raw(e.public)
    val sig = Signature.getInstance("Ed25519").run { initSign(id.priv); update("phenix1P".toByteArray() + ep + p.room); sign() }
    var hello = byteArrayOf('H'.code.toByte()) + ep + id.pub + sig
    if (p.psk != null) hello += hmac(p.psk, id.pub + ep)   // только при первом сопряжении
    wire.send(hello); (wire as? WsWire)?.hello = hello
    val r = try { wire.recv() } finally { (wire as? WsWire)?.hello = null }
    if (r.size == 1 && r[0] == 'R'.code.toByte()) throw NotPaired()
    require(r[0] == 'H'.code.toByte() && r.size >= 129)
    val pep = r.copyOfRange(1, 33); val psp = r.copyOfRange(33, 65)
    require(MessageDigest.isEqual(psp, p.pcPub)) { "ключ ПК не совпал с QR" }     // защита от подмены
    Signature.getInstance("Ed25519").run { initVerify(edPub(psp)); update("phenix1C".toByteArray() + pep + p.room); require(verify(r.copyOfRange(65, 129))) }
    val shared = KeyAgreement.getInstance("XDH").run { init(e.private); doPhase(xPub(pep), true); generateSecret() }
    val okm = hkdf64(shared, sha256(ep + pep), "phenix1".toByteArray())
    return Session(okm.copyOfRange(0, 32), okm.copyOfRange(32, 64), wire)
}

/** Ищет ПК в локальной сети (mDNS). Имя службы содержит 2 байта комнаты, чужие ПК игнорируются. */
fun findPc(ctx: Context, room: ByteArray, ms: Long = 2500): Pair<String, Int>? {
    val nsd = ctx.getSystemService(NsdManager::class.java); val latch = CountDownLatch(1); var res: Pair<String, Int>? = null
    val name = "Phenix-" + room.take(2).joinToString("") { "%02x".format(it) }
    val l = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(i: NsdServiceInfo) { if (i.serviceName == name) nsd.resolveService(i, object : NsdManager.ResolveListener {
            override fun onServiceResolved(r: NsdServiceInfo) { res = r.host.hostAddress!! to r.port; latch.countDown() }
            override fun onResolveFailed(i: NsdServiceInfo, c: Int) {} }) }
        override fun onServiceLost(i: NsdServiceInfo) {}
        override fun onDiscoveryStarted(t: String) {}; override fun onDiscoveryStopped(t: String) {}
        override fun onStartDiscoveryFailed(t: String, c: Int) { latch.countDown() }; override fun onStopDiscoveryFailed(t: String, c: Int) {}
    }
    nsd.discoverServices("_phenix._tcp", NsdManager.PROTOCOL_DNS_SD, l)
    latch.await(ms, TimeUnit.MILLISECONDS); runCatching { nsd.stopServiceDiscovery(l) }
    return res
}

/** ПК ответил, что не помнит этот телефон (его «забыли» или у телефона сменился ключ). */
class NotPaired : IOException("компьютер не узнаёт этот телефон")

/** Последний адрес ПК: после обрыва сначала стучимся туда — mDNS в некоторых сетях отвечает через раз. */
private fun lastHost(ctx: Context) = ctx.getSharedPreferences("phonesync", Context.MODE_PRIVATE).getString("last_host", null)
    ?.split("|")?.takeIf { it.size == 2 }?.let { it[0] to it[1].toInt() }
private fun saveHost(ctx: Context, h: String, port: Int) =
    ctx.getSharedPreferences("phonesync", Context.MODE_PRIVATE).edit().putString("last_host", "$h|$port").apply()

private fun lanTry(ctx: Context, id: Identity, p: Pairing, h: String, port: Int): Session {
    Attempt.check()
    val w = TcpWire(h, port, 8_000)        // на приветствие ПК отвечает сразу
    // дальше он шлёт состояние каждые 5 с: 40 с тишины = связь мертва, переподключаемся
    try { Attempt.use(w); return handshake(id, p, w).also { saveHost(ctx, h, port); w.patience(40_000) } } catch (e: Exception) { runCatching { w.close() }; throw e }
}

/** Сначала локальная сеть (последний адрес, потом поиск mDNS), при неудаче — реле. Вызывать не из главного потока. */
fun connect(ctx: Context, id: Identity, p: Pairing): Session {
    Attempt.begin()
    try { return connectAny(ctx, id, p) } finally { Attempt.end() }
}

private fun connectAny(ctx: Context, id: Identity, p: Pairing): Session {
    // по старому адресу мог оказаться другой компьютер, поэтому его отказ ещё ничего не значит
    lastHost(ctx)?.let { (h, port) -> runCatching { return lanTry(ctx, id, p, h, port) } }
    try { findPc(ctx, p.room, 4000)?.let { (h, port) -> return lanTry(ctx, id, p, h, port) } } catch (e: NotPaired) { throw e } catch (_: Exception) {}
    Attempt.check()
    if (p.relay.isBlank()) throw IOException("компьютер не найден в сети Wi‑Fi")   // сервер для связи издалека не задан
    var last: Throwable? = null
    for (i in 1..3) {
        val room = sha256(p.room).joinToString("") { "%02x".format(it) }   // сервер видит только хеш комнаты
        val w = WsWire("${p.relay}/ws?role=phone&room=$room&token=${p.relayToken}")
        try { Attempt.use(w); return handshake(id, p, w) } catch (e: Exception) { last = e; runCatching { w.close() } }
        Attempt.check()
        if (w.pcHere == false) break       // ПК не подключён к серверу: лучше снова поискать его в домашней сети
        if (i < 3) Thread.sleep(1500)
    }
    throw IOException("нет связи ни по сети, ни через реле", last)
}

/** Все ПК с Phenix в этой сети Wi‑Fi (mDNS). */
fun findAllPcs(ctx: Context, ms: Long = 3000): List<Pair<String, Int>> {
    val nsd = ctx.getSystemService(NsdManager::class.java)
    val found = java.util.Collections.synchronizedList(mutableListOf<NsdServiceInfo>())
    val l = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(i: NsdServiceInfo) { if (i.serviceName.startsWith("Phenix-") && found.none { it.serviceName == i.serviceName }) found += i }
        override fun onServiceLost(i: NsdServiceInfo) {}
        override fun onDiscoveryStarted(t: String) {}; override fun onDiscoveryStopped(t: String) {}
        override fun onStartDiscoveryFailed(t: String, c: Int) {}; override fun onStopDiscoveryFailed(t: String, c: Int) {}
    }
    nsd.discoverServices("_phenix._tcp", NsdManager.PROTOCOL_DNS_SD, l)
    Thread.sleep(ms); runCatching { nsd.stopServiceDiscovery(l) }
    val out = mutableListOf<Pair<String, Int>>()
    for (i in found.toList()) {      // по одному: одновременно Android разрешает только один поиск адреса
        val latch = CountDownLatch(1)
        nsd.resolveService(i, object : NsdManager.ResolveListener {
            override fun onServiceResolved(r: NsdServiceInfo) { r.host?.hostAddress?.let { out += it to r.port }; latch.countDown() }
            override fun onResolveFailed(i: NsdServiceInfo, c: Int) { latch.countDown() }
        })
        latch.await(2500, TimeUnit.MILLISECONDS)
    }
    return out
}

private fun chacha(mode: Int, key: ByteArray, nonce: ByteArray, d: ByteArray, aad: ByteArray) = Cipher.getInstance("ChaCha20-Poly1305")
    .run { init(mode, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce)); updateAAD(aad); doFinal(d) }

/**
 * Вход по коду из 6 цифр, который показывает Phenix на ПК. Возвращает те же данные, что в QR.
 * Обмен ключами X25519, код подтверждает его: без кода ПК ничего не отдаст, а подслушавший сеть не узнает данных.
 * Вызывать не из главного потока.
 */
fun pairByCode(ctx: Context, code: String): String {
    val pcs = findAllPcs(ctx)
    if (pcs.isEmpty()) throw IOException("Компьютер не найден. Проверьте, что Phenix запущен и телефон в той же сети Wi‑Fi")
    val aad = "phenix-code".toByteArray()
    for ((h, port) in pcs) {
        val w = runCatching { TcpWire(h, port, 15_000) }.getOrNull() ?: continue
        try {
            val e = KeyPairGenerator.getInstance("X25519").generateKeyPair(); val ep = raw(e.public)
            w.send(byteArrayOf('C'.code.toByte()) + ep)
            val r = w.recv(); if (r.size != 33 || r[0] != 'C'.code.toByte()) continue   // этот ПК сейчас не ждёт телефон
            val pep = r.copyOfRange(1, 33)
            val shared = KeyAgreement.getInstance("XDH").run { init(e.private); doPhase(xPub(pep), true); generateSecret() }
            val key = hkdf64(shared, sha256(ep + pep), "phenix-code1".toByteArray() + code.toByteArray()).copyOf(32)
            w.send(byteArrayOf('P'.code.toByte()) + chacha(Cipher.ENCRYPT_MODE, key, ByteArray(12), "ok".toByteArray(), aad))
            val r2 = w.recv(); if (r2.isEmpty() || r2[0] != 'P'.code.toByte()) continue   // код не подошёл этому ПК
            val nonce = ByteArray(12).also { it[11] = 1 }
            return String(chacha(Cipher.DECRYPT_MODE, key, nonce, r2.copyOfRange(1, r2.size), aad))
        } catch (_: Exception) {
        } finally { runCatching { w.close() } }
    }
    throw IOException("Код не подошёл. Проверьте цифры или нажмите «Новый код» на компьютере")
}
