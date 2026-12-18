package br.louis.app

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object Crypto {
    private val rnd = SecureRandom()

    fun random(n: Int): ByteArray = ByteArray(n).also { rnd.nextBytes(it) }
    fun newPairingCode(): String = "%06d".format(rnd.nextInt(1_000_000))
    fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, len: Int): ByteArray {
        val prk = hmac(salt, ikm)
        val out = ByteArrayOutputStream()
        var t = ByteArray(0)
        var i = 1
        while (out.size() < len) {
            t = hmac(prk, t + info + byteArrayOf(i.toByte()))
            out.write(t)
            i++
        }
        return out.toByteArray().copyOf(len)
    }

    fun newEcKey(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    fun ecdh(priv: PrivateKey, peerPub: ByteArray): ByteArray {
        val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(peerPub))
        return KeyAgreement.getInstance("ECDH").apply { init(priv); doPhase(pub, true) }.generateSecret()
    }
}

/** Registros AES-256-GCM: [int tamanho][cifrado+tag]. Nonce = contador por direção (nunca repete). */
class SecureChannel(
    private val inp: DataInputStream,
    private val out: DataOutputStream,
    sendKey: ByteArray,
    recvKey: ByteArray,
    private val maxRecv: Int,
    /** Número de 4 dígitos que os dois aparelhos mostram: se um MITM estiver no meio, eles diferem. */
    val sas: String = "",
) {
    private val enc = SecretKeySpec(sendKey, "AES")
    private val dec = SecretKeySpec(recvKey, "AES")
    private var sCtr = 0L
    private var rCtr = 0L

    private fun nonce(c: Long) = ByteBuffer.allocate(12).putInt(0).putLong(c).array()

    @Synchronized
    fun send(msg: ByteArray) {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, enc, GCMParameterSpec(128, nonce(sCtr++)))
        val ct = c.doFinal(msg)
        out.writeInt(ct.size)
        out.write(ct)
        out.flush()
    }

    /** Lança exceção se o registro for adulterado, repetido ou grande demais. */
    fun recv(): ByteArray {
        val n = inp.readInt()
        if (n < 16 || n > maxRecv + 16) throw IOException("registro inválido")
        val ct = ByteArray(n)
        inp.readFully(ct)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, dec, GCMParameterSpec(128, nonce(rCtr++)))
        return c.doFinal(ct)
    }
}

class Hello(val mode: Int, val id: String, val name: String, val pub: ByteArray, val nonce: ByteArray) {
    fun encode(): ByteArray {
        val b = ByteArrayOutputStream()
        DataOutputStream(b).apply {
            writeInt(Handshake.MAGIC); writeByte(mode); writeUTF(id); writeUTF(name)
            writeShort(pub.size); write(pub); write(nonce)
        }
        return b.toByteArray()
    }

    companion object {
        private val ID = Regex("[A-Za-z0-9-]{1,64}")

        fun read(i: DataInputStream): Hello {
            if (i.readInt() != Handshake.MAGIC) throw IOException("magic")
            val mode = i.readUnsignedByte()
            if (mode != Handshake.MODE_PAIR && mode != Handshake.MODE_AUTH) throw IOException("mode")
            val id = i.readUTF()
            val name = i.readUTF()
            if (!ID.matches(id) || name.length > 40 || name.any { it < ' ' }) throw IOException("campos")
            val pl = i.readUnsignedShort()
            if (pl !in 1..200) throw IOException("chave")
            val pub = ByteArray(pl).also { i.readFully(it) }
            val nonce = ByteArray(16).also { i.readFully(it) }
            return Hello(mode, id, name, pub, nonce)
        }
    }
}

/**
 * ECDH efêmero (P-256) + segredo pré-compartilhado (código de pareamento ou chave do dispositivo)
 * misturado no HKDF. Sem o segredo certo as chaves divergem e o primeiro registro falha.
 */
object Handshake {
    const val MAGIC = 0x4C4F5531
    const val MODE_PAIR = 0
    const val MODE_AUTH = 1

    class ClientResult(val ch: SecureChannel, val hostId: String, val hostName: String)

    fun client(
        inp: DataInputStream, out: DataOutputStream, mode: Int, id: String, name: String, psk: ByteArray,
    ): ClientResult {
        val kp = Crypto.newEcKey()
        val mineRaw = Hello(mode, id, name, kp.public.encoded, Crypto.random(16)).encode()
        out.write(mineRaw); out.flush()
        val theirs = Hello.read(inp)
        if (theirs.mode != mode) throw IOException("mode")
        val ch = derive(inp, out, kp.private, theirs.pub, psk, mineRaw, theirs.encode(), true, 4_000_000)
        return ClientResult(ch, theirs.id, theirs.name)
    }

    fun serverRead(inp: DataInputStream): Hello = Hello.read(inp)

    fun serverFinish(
        inp: DataInputStream, out: DataOutputStream, theirs: Hello, id: String, name: String, psk: ByteArray,
    ): SecureChannel {
        val kp = Crypto.newEcKey()
        val mineRaw = Hello(theirs.mode, id, name, kp.public.encoded, Crypto.random(16)).encode()
        out.write(mineRaw); out.flush()
        return derive(inp, out, kp.private, theirs.pub, psk, theirs.encode(), mineRaw, false, 4096)
    }

    private fun derive(
        inp: DataInputStream, out: DataOutputStream, priv: PrivateKey, peerPub: ByteArray, psk: ByteArray,
        clientRaw: ByteArray, serverRaw: ByteArray, isClient: Boolean, maxRecv: Int,
    ): SecureChannel {
        val secret = Crypto.ecdh(priv, peerPub)
        val okm = Crypto.hkdf(secret + psk, Crypto.sha256(clientRaw + serverRaw), "lou-is v1".toByteArray(), 66)
        val c2s = okm.copyOfRange(0, 32)
        val s2c = okm.copyOfRange(32, 64)
        val sas = "%04d".format((((okm[64].toInt() and 0xFF) shl 8) or (okm[65].toInt() and 0xFF)) % 10000)
        return if (isClient) SecureChannel(inp, out, c2s, s2c, maxRecv, sas) else SecureChannel(inp, out, s2c, c2s, maxRecv, sas)
    }
}
