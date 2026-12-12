package io.github.zhjx922.palmo.link

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/**
 * 数据线模式的线上帧，格式 `[长度 u8][类型 u8][负载]`，小端。
 * 长度是长度字节之后的字节数。两端共用的测试向量在 protocol/vectors.json。
 */
sealed interface Frame {
    data class Hello(val ver: Int, val role: Int, val name: String) : Frame
    data class Ping(val seq: Long) : Frame
    data class Pong(val seq: Long) : Frame

    /** 单位 1/16 pt，+x 向右，+y 向下。 */
    data class Move(val dx: Int, val dy: Int) : Frame

    data class Button(val button: Int, val down: Boolean) : Frame

    /** 内容位移。[notch] 为 false 时单位 1/16 pt，为 true 时是滚轮格数。 */
    data class Scroll(val dx: Int, val dy: Int, val notch: Boolean) : Frame
}

object Protocol {
    const val VERSION = 1
    const val ROLE_PHONE = 1
    const val ROLE_DESKTOP = 2
    const val MAX_NAME_BYTES = 64

    private const val T_HELLO = 0x01
    private const val T_PING = 0x02
    private const val T_PONG = 0x03
    private const val T_MOVE = 0x10
    private const val T_BUTTON = 0x11
    private const val T_SCROLL = 0x12

    fun encode(frame: Frame): ByteArray = when (frame) {
        is Frame.Hello -> {
            val name = truncateUtf8(frame.name, MAX_NAME_BYTES)
            alloc(T_HELLO, 2 + name.size).also {
                it[2] = frame.ver.toByte()
                it[3] = frame.role.toByte()
                name.copyInto(it, 4)
            }
        }
        is Frame.Ping -> alloc(T_PING, 4).also { putU32(it, 2, frame.seq) }
        is Frame.Pong -> alloc(T_PONG, 4).also { putU32(it, 2, frame.seq) }
        is Frame.Move -> alloc(T_MOVE, 4).also {
            putI16(it, 2, frame.dx)
            putI16(it, 4, frame.dy)
        }
        is Frame.Button -> alloc(T_BUTTON, 2).also {
            it[2] = frame.button.toByte()
            it[3] = if (frame.down) 1 else 0
        }
        is Frame.Scroll -> alloc(T_SCROLL, 5).also {
            putI16(it, 2, frame.dx)
            putI16(it, 4, frame.dy)
            it[6] = if (frame.notch) 1 else 0
        }
    }

    /**
     * 解析帧体，即 [body] 的前 [len] 字节：类型字节加负载，不含长度字节。
     * 不认识的类型返回 null，调用方跳过即可；认识的类型长度不对说明两端已经错位，抛 [IOException]。
     */
    fun decodeBody(body: ByteArray, len: Int): Frame? {
        if (len < 1) return null
        val payload = len - 1
        return when (body[0].toInt() and 0xFF) {
            T_HELLO -> {
                need(payload >= 2, "HELLO")
                Frame.Hello(
                    ver = body[1].toInt() and 0xFF,
                    role = body[2].toInt() and 0xFF,
                    name = String(body, 3, payload - 2, Charsets.UTF_8),
                )
            }
            T_PING -> { need(payload == 4, "PING"); Frame.Ping(getU32(body, 1)) }
            T_PONG -> { need(payload == 4, "PONG"); Frame.Pong(getU32(body, 1)) }
            T_MOVE -> { need(payload == 4, "MOVE"); Frame.Move(getI16(body, 1), getI16(body, 3)) }
            T_BUTTON -> {
                need(payload == 2, "BUTTON")
                Frame.Button(body[1].toInt() and 0xFF, body[2].toInt() != 0)
            }
            T_SCROLL -> {
                need(payload == 5, "SCROLL")
                Frame.Scroll(getI16(body, 1), getI16(body, 3), (body[5].toInt() and 1) != 0)
            }
            else -> null
        }
    }

    private fun need(ok: Boolean, what: String) {
        if (!ok) throw IOException("$what 帧长度不对")
    }

    private fun alloc(type: Int, payloadSize: Int): ByteArray {
        val out = ByteArray(2 + payloadSize)
        out[0] = (1 + payloadSize).toByte()
        out[1] = type.toByte()
        return out
    }

    private fun putI16(b: ByteArray, at: Int, v: Int) {
        b[at] = v.toByte()
        b[at + 1] = (v shr 8).toByte()
    }

    private fun getI16(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xFF) or (b[at + 1].toInt() shl 8)).toShort().toInt()

    private fun putU32(b: ByteArray, at: Int, v: Long) {
        for (i in 0 until 4) b[at + i] = (v shr (8 * i)).toByte()
    }

    private fun getU32(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 0 until 4) v = v or ((b[at + i].toLong() and 0xFF) shl (8 * i))
        return v
    }

    /** 按完整字符截断，保证编码后不超过 [maxBytes]，不会切出半个汉字。 */
    private fun truncateUtf8(s: String, maxBytes: Int): ByteArray {
        var end = s.length
        while (true) {
            val bytes = s.substring(0, end).toByteArray(Charsets.UTF_8)
            if (bytes.size <= maxBytes) return bytes
            end = s.offsetByCodePoints(end, -1)
        }
    }
}

/** 从字节流里逐帧读取，自动跳过不认识的类型。 */
class FrameReader(private val input: InputStream) {
    private val buf = ByteArray(255)

    /** 读下一帧。流结束抛 [EOFException]。 */
    fun next(): Frame {
        while (true) {
            val len = input.read()
            if (len < 0) throw EOFException()
            var got = 0
            while (got < len) {
                val n = input.read(buf, got, len - got)
                if (n < 0) throw EOFException()
                got += n
            }
            Protocol.decodeBody(buf, len)?.let { return it }
        }
    }
}
