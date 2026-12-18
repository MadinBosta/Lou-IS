package br.louis.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.security.GeneralSecurityException

class CryptoTest {
    private var serverSas = ""

    private fun handshake(clientPsk: String, serverPsk: String): Pair<Handshake.ClientResult?, Exception?> {
        val c2sIn = PipedInputStream(1 shl 16); val c2sOut = PipedOutputStream(c2sIn)
        val s2cIn = PipedInputStream(1 shl 16); val s2cOut = PipedOutputStream(s2cIn)
        var serverErr: Exception? = null
        val t = Thread {
            try {
                val inp = DataInputStream(c2sIn); val out = DataOutputStream(s2cOut)
                val h = Handshake.serverRead(inp)
                val ch = Handshake.serverFinish(inp, out, h, "srv", "Host", serverPsk.toByteArray())
                serverSas = ch.sas
                val m = ch.recv()
                ch.send(m.reversedArray())
            } catch (e: Exception) { serverErr = e }
        }
        t.start()
        val r = Handshake.client(DataInputStream(s2cIn), DataOutputStream(c2sOut), Handshake.MODE_PAIR, "cli", "Ctl", clientPsk.toByteArray())
        r.ch.send(byteArrayOf(1, 2, 3))
        if (serverPsk == clientPsk) assertArrayEquals(byteArrayOf(3, 2, 1), r.ch.recv())
        t.join(5000)
        return r to serverErr
    }

    @Test fun rightSecretWorks() {
        val (r, err) = handshake("123456", "123456")
        assertEquals("srv", r!!.hostId)
        assertEquals(serverSas, r.ch.sas)
        assertEquals(4, r.ch.sas.length)
        assertEquals(null, err)
    }

    @Test fun wrongSecretFails() {
        val (r, err) = handshake("123456", "654321")
        assertTrue(r!!.ch.sas != serverSas || serverSas.isEmpty())
        assertTrue(err is GeneralSecurityException)
    }

    @Test fun tamperedRecordRejected() {
        val k1 = Crypto.random(32); val k2 = Crypto.random(32)
        val buf = ByteArrayOutputStream()
        val a = SecureChannel(DataInputStream(ByteArrayInputStream(ByteArray(0))), DataOutputStream(buf), k1, k2, 100)
        a.send(byteArrayOf(9, 9, 9))
        val bytes = buf.toByteArray()
        val ok = SecureChannel(DataInputStream(ByteArrayInputStream(bytes)), DataOutputStream(ByteArrayOutputStream()), k2, k1, 100)
        assertArrayEquals(byteArrayOf(9, 9, 9), ok.recv())
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        val bad = SecureChannel(DataInputStream(ByteArrayInputStream(bytes)), DataOutputStream(ByteArrayOutputStream()), k2, k1, 100)
        try { bad.recv(); fail() } catch (e: GeneralSecurityException) { assertNotNull(e) }
    }

    @Test fun oversizedRecordRejected() {
        val b = ByteArrayOutputStream(); DataOutputStream(b).writeInt(5_000_000)
        val ch = SecureChannel(DataInputStream(ByteArrayInputStream(b.toByteArray())), DataOutputStream(ByteArrayOutputStream()), Crypto.random(32), Crypto.random(32), 4096)
        try { ch.recv(); fail() } catch (e: java.io.IOException) { assertNotNull(e) }
    }
}
