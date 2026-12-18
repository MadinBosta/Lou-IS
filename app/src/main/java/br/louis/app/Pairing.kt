package br.louis.app

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom

const val PAIRING_PORT = 47800
const val SERVICE_TYPE = "_louis._tcp."

fun newPairingCode(): String = "%06d".format(SecureRandom().nextInt(1_000_000))

/**
 * Lado "controlado". Protocolo: cliente envia "PAIR <codigo> <nome>\n", servidor responde "OK\n" ou "DENY\n".
 * Conexões fora da sub-rede local são fechadas sem resposta.
 * shortcut: TCP sem TLS, só pareamento; criptografar antes de enviar tela/controle (passos 2-3).
 */
class PairingServer(
    private val code: String,
    private val onPaired: (name: String) -> Unit,
) {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var attempts = 0

    fun start(): Int {
        val s = ServerSocket(PAIRING_PORT)
        server = s
        Thread({
            while (!s.isClosed) {
                try { handle(s.accept()) } catch (_: Exception) { }
            }
        }, "pairing-server").start()
        return s.localPort
    }

    fun stop() { server?.close() }

    private fun handle(c: Socket) = c.use {
        if (!LanGuard.isLocalPeer(c.inetAddress)) return
        c.soTimeout = 5_000
        val line = c.getInputStream().bufferedReader().readLine() ?: return
        val parts = line.split(" ", limit = 3)
        val ok = attempts < 5 && parts.size == 3 && parts[0] == "PAIR" && parts[1] == code
        if (!ok) attempts++
        c.getOutputStream().write((if (ok) "OK\n" else "DENY\n").toByteArray())
        if (ok) onPaired(parts[2].take(40))
    }
}

/** Lado "controlador". */
object PairingClient {
    fun pair(host: InetAddress, code: String, myName: String): Boolean {
        if (!LanGuard.isLocalPeer(host)) return false
        Socket().use { s ->
            s.connect(InetSocketAddress(host, PAIRING_PORT), 5_000)
            s.soTimeout = 5_000
            s.getOutputStream().write("PAIR $code $myName\n".toByteArray())
            return s.getInputStream().bufferedReader().readLine() == "OK"
        }
    }
}
