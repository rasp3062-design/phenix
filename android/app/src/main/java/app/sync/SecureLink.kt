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

interface Wire { fun send(b: ByteArray); fun recv(): ByteArray; fun close() }

class TcpWire(host: String, port: Int) : Wire {
    private val s = Socket().apply { connect(InetSocketAddress(host, port), 2500) }
    private val i = DataInputStream(s.getInputStream().buffered()); private val o = DataOutputStream(s.getOutputStream().buffered())
    override fun send(b: ByteArray) = synchronized(o) { o.writeInt(b.size); o.write(b); o.flush() }
    override fun recv(): ByteArray { val n = i.readInt(); require(n in 1..(1 shl 20)); return ByteArray(n).also { i.readFully(it) } }
    override fun close() = s.close()
}

class WsWire(url: String) : Wire {
    private val q = LinkedBlockingQueue<ByteArray>()
    private val ws = OkHttpClient().newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
        override fun onMessage(w: WebSocket, bytes: ByteString) { q.put(bytes.toByteArray()) }   // текстовые «presence» игнорируем
        override fun onFailure(w: WebSocket, t: Throwable, r: Response?) { q.put(ByteArray(0)) }
        override fun onClosed(w: WebSocket, code: Int, reason: String) { q.put(ByteArray(0)) }
    })
    override fun send(b: ByteArray) { ws.send(b.toByteString()) }
    override fun recv(): ByteArray = (q.poll(10, TimeUnit.SECONDS) ?: error("timeout")).also { check(it.isNotEmpty()) { "closed" } }
    override fun close() { ws.close(1000, null) }
}

/** Вы — инициатор: шлёте hello первым. Ключи сессии одноразовые (прямая секретность). */
fun handshake(id: Identity, p: Pairing, wire: Wire): Session {
    val e = KeyPairGenerator.getInstance("X25519").generateKeyPair(); val ep = raw(e.public)
    val sig = Signature.getInstance("Ed25519").run { initSign(id.priv); update("phenix1P".toByteArray() + ep + p.room); sign() }
    var hello = byteArrayOf('H'.code.toByte()) + ep + id.pub + sig
    if (p.psk != null) hello += hmac(p.psk, id.pub + ep)   // только при первом сопряжении
    wire.send(hello)
    val r = wire.recv(); require(r[0] == 'H'.code.toByte() && r.size >= 129)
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

/** Сначала локальная сеть, при неудаче — реле. Вызывать не из главного потока. */
fun connect(ctx: Context, id: Identity, p: Pairing): Session {
    runCatching { findPc(ctx, p.room)?.let { (h, port) -> val w = TcpWire(h, port); return handshake(id, p, w) } }
    if (p.relay.isBlank()) throw IOException("компьютер не найден в сети Wi‑Fi")   // сервер для связи издалека не задан
    var last: Throwable? = null
    repeat(3) {
        val room = sha256(p.room).joinToString("") { "%02x".format(it) }   // сервер видит только хеш комнаты
        val w = WsWire("${p.relay}/ws?role=phone&room=$room&token=${p.relayToken}")
        runCatching { return handshake(id, p, w) }.onFailure { last = it; w.close(); Thread.sleep(1500) }
    }
    throw IOException("нет связи ни по сети, ни через реле", last)
}
