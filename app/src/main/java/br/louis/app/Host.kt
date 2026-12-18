package br.louis.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Pedido de pareamento que o dono do aparelho precisa aprovar na tela. */
class PairRequest(val name: String, val cid: String, val ip: String, val sas: String) {
    val result = CompletableFuture<Boolean>()
}

class Client(
    val cid: String, val name: String,
    private val sock: Socket, val ch: SecureChannel,
) {
    private val q = ArrayBlockingQueue<ByteArray>(4)
    @Volatile private var alive = true

    /** Fila curta: se o cliente é lento, descarta o quadro mais antigo (nada de atraso acumulado). */
    fun enqueue(m: ByteArray) {
        if (!alive) return
        if (!q.offer(m)) { q.poll(); q.offer(m) }
    }

    fun startWriter() {
        Thread({
            try {
                while (alive) {
                    val m = q.poll(1, TimeUnit.SECONDS) ?: continue
                    ch.send(m)
                }
            } catch (_: Exception) {
            } finally {
                Host.drop(this)
            }
        }, "host-writer").start()
    }

    fun close() { alive = false; runCatching { sock.close() } }
}

/** Lado "controlado": aceita conexões cifradas, mostra a tela e injeta toques. */
object Host {
    private const val MAX_CLIENTS = 8
    private var app: Context? = null
    private var server: ServerSocket? = null
    private var discovery: Discovery? = null
    private var timer: Timer? = null
    private val clients = CopyOnWriteArrayList<Client>()
    private val fails = ConcurrentHashMap<String, LongArray>()
    private val handshakes = AtomicInteger()
    private val codeFails = AtomicInteger()
    @Volatile private var lastFrame: ByteArray? = null
    @Volatile var controlAllowed = false

    var sharing by mutableStateOf(false); private set
    var code by mutableStateOf(""); private set
    var request by mutableStateOf<PairRequest?>(null); private set
    var trusted by mutableStateOf(0); private set
    val connected = mutableStateListOf<String>()

    @Synchronized
    fun start(ctx: Context) {
        if (server != null) return
        val a = ctx.applicationContext
        app = a
        Prefs.init(a)
        trusted = Prefs.trustedCount()
        rotateCode()
        val s = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(PORT)) }
        server = s
        Thread({
            while (!s.isClosed) {
                try {
                    val c = s.accept()
                    Thread({ handle(c) }, "host-conn").start()
                } catch (_: Exception) { }
            }
        }, "host-accept").start()
        timer = Timer("host-timer", true).also { t ->
            t.schedule(object : TimerTask() {
                override fun run() { clients.forEach { it.enqueue(Proto.PING_MSG) } }
            }, 2_000, 2_000)
            t.schedule(object : TimerTask() {
                override fun run() { rotateCode() }
            }, 120_000, 120_000)
        }
        discovery = Discovery(a).also { it.advertise(Prefs.myId, Prefs.deviceName(), PORT) }
    }

    @Synchronized
    fun stop() {
        server?.close(); server = null
        timer?.cancel(); timer = null
        discovery?.stop(); discovery = null
        request?.result?.complete(false)
        clients.forEach { it.close() }
        clients.clear(); connected.clear()
        lastFrame = null; sharing = false; controlAllowed = false
    }

    /** Código novo a cada 2 min, ou depois de 5 tentativas erradas, ou depois de um pareamento. */
    private fun rotateCode() { code = Crypto.newPairingCode(); codeFails.set(0) }

    fun hasClients() = clients.isNotEmpty()

    fun setSharing(v: Boolean, control: Boolean = false) {
        sharing = v
        controlAllowed = v && control
        if (!v) lastFrame = null
        broadcastInfo()
    }

    fun refreshInfo() = broadcastInfo()

    fun publishFrame(j: ByteArray) {
        lastFrame = j
        val m = Proto.frame(j)
        clients.forEach { it.enqueue(m) }
    }

    fun revokeAll() {
        Prefs.clearTrusted(); trusted = 0
        clients.forEach { drop(it) }
    }

    fun drop(c: Client) {
        if (clients.remove(c)) connected.remove(c.name)
        c.close()
    }

    private fun broadcastInfo() {
        val m = infoMsg()
        clients.forEach { it.enqueue(m) }
    }

    private fun infoMsg(): ByteArray {
        val a = app ?: return Proto.PING_MSG
        val (w, h) = captureSize(a)
        return Proto.info(sharing, controlAllowed && ControlService.instance != null, w, h)
    }

    private fun fail(ip: String) {
        val now = System.currentTimeMillis()
        if (fails.size > 1000) fails.entries.removeIf { now - it.value[1] > 60_000 }
        val f = fails.getOrPut(ip) { longArrayOf(0, now) }
        synchronized(f) {
            if (now - f[1] > 60_000) { f[0] = 0; f[1] = now }
            f[0]++
        }
    }

    private fun blocked(ip: String): Boolean {
        val f = fails[ip] ?: return false
        synchronized(f) { return System.currentTimeMillis() - f[1] <= 60_000 && f[0] >= 5 }
    }

    private fun approve(name: String, cid: String, ip: String, sas: String): Boolean {
        val req = PairRequest(name, cid, ip, sas)
        synchronized(this) {
            if (request != null) return false
            request = req
        }
        return try {
            req.result.get(30, TimeUnit.SECONDS)
        } catch (_: Exception) {
            false
        } finally {
            request = null
        }
    }

    private class Authed(val ch: SecureChannel, val cid: String, val name: String)

    private fun authenticate(s: Socket, ip: String, verified: AtomicBoolean): Authed? {
        if (blocked(ip)) return null
        if (handshakes.incrementAndGet() > 6) { handshakes.decrementAndGet(); return null }
        try {
            s.soTimeout = 5_000
            val inp = DataInputStream(BufferedInputStream(s.getInputStream()))
            val out = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
            val hello = try { Handshake.serverRead(inp) } catch (_: Exception) { fail(ip); return null }
            val pair = hello.mode == Handshake.MODE_PAIR
            val currentCode = code
            val psk = if (pair) currentCode.toByteArray() else Prefs.trustedKey(hello.id)
            if (psk == null || (pair && codeFails.get() >= 5)) { fail(ip); return null }
            val ch = Handshake.serverFinish(inp, out, hello, Prefs.myId, Prefs.deviceName(), psk)
            val ready = try {
                ch.recv()
            } catch (_: Exception) {
                fail(ip)
                if (pair && codeFails.incrementAndGet() >= 5) rotateCode()
                return null
            }
            if (!ready.contentEquals(Proto.READY)) { fail(ip); return null }
            verified.set(true)
            if (pair) {
                if (!approve(hello.name, hello.id, ip, ch.sas)) {
                    ch.send(byteArrayOf(Proto.DENY.toByte()))
                    return null
                }
                val k = Crypto.random(32)
                Prefs.trust(hello.id, k)
                trusted = Prefs.trustedCount()
                rotateCode()
                ch.send(byteArrayOf(Proto.GRANT.toByte()) + k)
            } else {
                ch.send(byteArrayOf(Proto.GRANT.toByte()))
            }
            s.soTimeout = 8_000
            return Authed(ch, hello.id, hello.name)
        } finally {
            handshakes.decrementAndGet()
        }
    }

    private fun handle(s: Socket) {
        var client: Client? = null
        val verified = AtomicBoolean(false)
        // quem não terminar o aperto de mão em 10 s é cortado (evita ocupar as vagas devagar)
        val watchdog = object : TimerTask() {
            override fun run() { if (!verified.get()) runCatching { s.close() } }
        }
        runCatching { timer?.schedule(watchdog, 10_000) }
        try {
            s.tcpNoDelay = true
            s.keepAlive = true
            if (!LanGuard.isLocalPeer(s.inetAddress)) return
            val ip = s.inetAddress.hostAddress ?: return
            val a = authenticate(s, ip, verified) ?: return
            if (clients.size >= MAX_CLIENTS) return
            val c = Client(a.cid, a.name, s, a.ch)
            client = c
            clients.filter { it.cid == a.cid }.forEach { drop(it) }
            c.enqueue(infoMsg())
            lastFrame?.let { c.enqueue(Proto.frame(it)) }
            clients.add(c)
            connected.add(c.name)
            c.startWriter()
            while (true) command(a.ch.recv())
        } catch (_: Exception) {
        } finally {
            watchdog.cancel()
            client?.let { drop(it) }
            runCatching { s.close() }
        }
    }

    private fun command(m: ByteArray) {
        if (m.isEmpty()) return
        val d = DataInputStream(ByteArrayInputStream(m, 1, m.size - 1))
        when (m[0].toInt()) {
            Proto.PING -> {}
            Proto.TOUCH -> {
                val a = d.readUnsignedByte(); val x = d.readFloat(); val y = d.readFloat()
                if (controlAllowed && a in 0..2 && x.isFinite() && y.isFinite()) ControlService.instance?.touch(a, x, y)
            }
            Proto.GLOBAL -> {
                val a = d.readUnsignedByte()
                if (controlAllowed && a in 0..2) ControlService.instance?.global(a)
            }
            Proto.TEXT -> {
                val t = d.readUTF()
                if (controlAllowed && t.length <= 500) ControlService.instance?.setText(t)
            }
            else -> throw IOException("comando inválido")
        }
    }
}
