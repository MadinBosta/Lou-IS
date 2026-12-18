package br.louis.app

import java.nio.ByteBuffer

const val PORT = 47800
const val SERVICE_TYPE = "_louis._tcp."

/** Mensagens (dentro do canal cifrado): 1 byte de tipo + carga. */
object Proto {
    // host -> controlador
    const val PING = 0
    const val FRAME = 1
    const val INFO = 2
    // controlador -> host (PING também)
    const val GLOBAL = 3
    const val TEXT = 4
    const val TOUCH = 5
    // resposta ao pareamento
    const val DENY = 0
    const val GRANT = 1

    val READY = byteArrayOf(0x52)
    val PING_MSG = byteArrayOf(PING.toByte())

    fun frame(jpeg: ByteArray): ByteArray =
        ByteBuffer.allocate(1 + jpeg.size).put(FRAME.toByte()).put(jpeg).array()

    fun info(sharing: Boolean, control: Boolean, w: Int, h: Int): ByteArray =
        ByteBuffer.allocate(11).put(INFO.toByte())
            .put((if (sharing) 1 else 0).toByte()).put((if (control) 1 else 0).toByte())
            .putInt(w).putInt(h).array()

    fun touch(action: Int, x: Float, y: Float): ByteArray =
        ByteBuffer.allocate(10).put(TOUCH.toByte()).put(action.toByte()).putFloat(x).putFloat(y).array()

    fun global(action: Int): ByteArray = byteArrayOf(GLOBAL.toByte(), action.toByte())
}
