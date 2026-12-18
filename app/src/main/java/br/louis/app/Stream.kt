package br.louis.app

import android.graphics.BitmapFactory
import android.graphics.Bitmap
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

const val STREAM_PORT = 47801

/**
 * Lado "controlado": envia quadros JPEG (int tamanho + bytes) a quem mandar "VIEW <codigo>\n".
 * shortcut: TCP sem TLS e envio na thread de captura; criptografar e usar fila por cliente no passo 4.
 */
class StreamServer(private val code: String) {
    private val clients = CopyOnWriteArrayList<DataOutputStream>()
    @Volatile private var server: ServerSocket? = null

    fun hasClients() = clients.isNotEmpty()

    fun start() {
        val s = ServerSocket(STREAM_PORT)
        server = s
        Thread({
            while (!s.isClosed) {
                try { accept(s.accept()) } catch (_: Exception) { }
            }
        }, "stream-server").start()
    }

    private fun accept(c: Socket) {
        var keep = false
        try {
            if (!LanGuard.isLocalPeer(c.inetAddress)) return
            c.soTimeout = 5_000
            val line = c.getInputStream().bufferedReader().readLine() ?: return
            if (line != "VIEW $code") return
            c.soTimeout = 0
            c.tcpNoDelay = true
            clients.add(DataOutputStream(c.getOutputStream().buffered()))
            keep = true
        } finally {
            if (!keep) c.close()
        }
    }

    fun send(jpeg: ByteArray) {
        for (o in clients) {
            try { o.writeInt(jpeg.size); o.write(jpeg); o.flush() }
            catch (_: Exception) { clients.remove(o); runCatching { o.close() } }
        }
    }

    fun stop() {
        server?.close()
        clients.forEach { runCatching { it.close() } }
        clients.clear()
    }
}

/** Lado "controlador": recebe quadros e entrega bitmaps. */
class ScreenViewer(
    private val host: InetAddress,
    private val code: String,
    private val onFrame: (Bitmap) -> Unit,
    private val onClosed: () -> Unit,
) {
    @Volatile private var socket: Socket? = null

    fun start() {
        Thread({
            try {
                val s = Socket()
                socket = s
                s.connect(InetSocketAddress(host, STREAM_PORT), 5_000)
                s.getOutputStream().apply { write("VIEW $code\n".toByteArray()); flush() }
                val input = DataInputStream(s.getInputStream().buffered())
                while (true) {
                    val len = input.readInt()
                    if (len <= 0 || len > 8_000_000) break
                    val buf = ByteArray(len)
                    input.readFully(buf)
                    BitmapFactory.decodeByteArray(buf, 0, len)?.let(onFrame)
                }
            } catch (_: Exception) {
            } finally {
                stop()
                onClosed()
            }
        }, "screen-viewer").start()
    }

    fun stop() { runCatching { socket?.close() } }
}
