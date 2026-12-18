package br.louis.app

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/** Só aceita peers na mesma sub-rede IPv4 de uma interface local. */
object LanGuard {
    /** Pura e testável: `a` e `b` estão na mesma sub-rede de tamanho `prefix`? */
    fun sameSubnet(a: ByteArray, b: ByteArray, prefix: Int): Boolean {
        if (a.size != 4 || b.size != 4 || prefix !in 1..32) return false
        val mask = if (prefix == 32) -1 else -1 shl (32 - prefix)
        return (toInt(a) and mask) == (toInt(b) and mask)
    }

    fun isLocalPeer(remote: InetAddress): Boolean {
        if (remote !is Inet4Address) return false
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return false
        return interfaces.asSequence().filter { it.isUp && !it.isLoopback }
            .flatMap { it.interfaceAddresses.asSequence() }
            .any { ia ->
                val local = ia.address
                local is Inet4Address &&
                    sameSubnet(local.address, remote.address, ia.networkPrefixLength.toInt())
            }
    }

    private fun toInt(b: ByteArray) =
        ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
}
