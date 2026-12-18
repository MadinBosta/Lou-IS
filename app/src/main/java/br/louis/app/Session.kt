package br.louis.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class RemoteInfo(val sharing: Boolean, val control: Boolean, val w: Int, val h: Int)

private class Denied : Exception()
private class HandshakeFailed : Exception()

/**
 * Lado "controlador": conecta, autentica, recebe quadros e envia toques.
 * Reconecta sozinho (espera 0,4 s até 3 s) até alguém chamar [stop].
 * Estados: ok, reconnecting, denied, pairfailed, authfailed.
 */
class RemoteSession(
    private val host: InetAddress,
    private val myId: String,
    private val myName: String,
    private var key: ByteArray?,
    private val code: String?,
    private val onAccepted: (hostId: String, hostName: String, newKey: ByteArray?) -> Unit,
    private val onFrame: (Bitmap) -> Unit,
    private val onInfo: (RemoteInfo) -> Unit,
    private val onSas: (String) -> Unit,
    private val onState: (String) -> Unit,
) {
    @Volatile private var running = true
    @Volatile private var socket: Socket? = null
    @Volatile private var channel: SecureChannel? = null
    @Volatile private var backoff = 400L
    @Volatile private var hsFails = 0
    private val sender = Executors.newSingleThreadExecutor { r -> Thread(r, "session-send").apply { isDaemon = true } }
    private val frames = LinkedBlockingQueue<ByteArray>(1)

    fun start() {
        Thread({
            while (running) {
                val b = frames.poll(500, TimeUnit.MILLISECONDS) ?: continue
                // um host malicioso poderia mandar um JPEG gigante para estourar a memória
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(b, 0, b.size, o)
                if (o.outWidth !in 1..4096 || o.outHeight !in 1..4096 || o.outWidth.toLong() * o.outHeight > 8_000_000L) continue
                BitmapFactory.decodeByteArray(b, 0, b.size)?.let(onFrame)
            }
        }, "session-decode").apply { isDaemon = true; start() }
        Thread({ loop() }, "session").start()
    }

    private fun loop() {
        while (running) {
            try {
                runOnce()
            } catch (_: Denied) {
                end("denied"); return
            } catch (_: HandshakeFailed) {
                hsFails++
                if (key == null || hsFails >= 3) { end(if (key == null) "pairfailed" else "authfailed"); return }
            } catch (_: Exception) {
            }
            if (!running) return
            onState("reconnecting")
            try { Thread.sleep(backoff) } catch (_: InterruptedException) { }
            backoff = (backoff * 2).coerceAtMost(3_000)
        }
    }

    private fun end(state: String) { running = false; onState(state) }

    private fun runOnce() {
        val s = Socket()
        socket = s
        s.tcpNoDelay = true
        s.keepAlive = true
        s.connect(InetSocketAddress(host, PORT), 4_000)
        s.soTimeout = 40_000 // cobre os 30 s de aprovação no outro aparelho
        val inp = DataInputStream(BufferedInputStream(s.getInputStream()))
        val out = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
        val pairing = key == null
        val psk = key ?: (code ?: throw HandshakeFailed()).toByteArray()
        val ch: SecureChannel
        val hostId: String
        val hostName: String
        val newKey: ByteArray?
        try {
            val r = Handshake.client(inp, out, if (pairing) Handshake.MODE_PAIR else Handshake.MODE_AUTH, myId, myName, psk)
            ch = r.ch; hostId = r.hostId; hostName = r.hostName
            if (pairing) onSas(ch.sas)
            ch.send(Proto.READY)
            val reply = ch.recv()
            if (reply.isEmpty()) throw HandshakeFailed()
            if (reply[0].toInt() != Proto.GRANT) throw Denied()
            if (pairing) {
                if (reply.size != 33) throw HandshakeFailed()
                newKey = reply.copyOfRange(1, 33)
            } else newKey = null
        } catch (e: Denied) {
            throw e
        } catch (e: Exception) {
            throw HandshakeFailed()
        }
        if (newKey != null) key = newKey
        onAccepted(hostId, hostName, newKey)
        channel = ch
        s.soTimeout = 7_000
        backoff = 400; hsFails = 0
        onState("ok")
        Thread({
            while (running && socket === s && !s.isClosed) {
                send(Proto.PING_MSG)
                try { Thread.sleep(2_000) } catch (_: InterruptedException) { return@Thread }
            }
        }, "session-ping").apply { isDaemon = true; start() }
        try {
            while (true) {
                val m = ch.recv()
                if (m.isEmpty()) continue
                when (m[0].toInt()) {
                    Proto.PING -> {}
                    Proto.FRAME -> { frames.clear(); frames.offer(m.copyOfRange(1, m.size)) }
                    Proto.INFO -> {
                        val d = DataInputStream(ByteArrayInputStream(m, 1, m.size - 1))
                        onInfo(RemoteInfo(d.readUnsignedByte() == 1, d.readUnsignedByte() == 1, d.readInt(), d.readInt()))
                    }
                    else -> throw IOException("mensagem inválida")
                }
            }
        } finally {
            channel = null
            runCatching { s.close() }
        }
    }

    private fun send(msg: ByteArray) {
        sender.execute {
            try { channel?.send(msg) } catch (_: Exception) { runCatching { socket?.close() } }
        }
    }

    fun touch(action: Int, x: Float, y: Float) = send(Proto.touch(action, x, y))
    fun global(action: Int) = send(Proto.global(action))
    fun text(t: String) {
        val b = ByteArrayOutputStream()
        DataOutputStream(b).apply { writeByte(Proto.TEXT); writeUTF(t.take(500)) }
        send(b.toByteArray())
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        sender.shutdown()
    }
}
