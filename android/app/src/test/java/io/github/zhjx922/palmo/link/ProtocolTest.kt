package io.github.zhjx922.palmo.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream

class ProtocolTest {
    private class Vector(val name: String, val bytes: ByteArray, val frame: Frame)

    /** 和 Mac 助手共用的同一份向量，Gradle 跑单元测试时的工作目录是 android/app。 */
    private fun vectors(): List<Vector> {
        val root = Json.parseToJsonElement(File("../../protocol/vectors.json").readText()).jsonObject
        return root.getValue("frames").jsonArray.map { item ->
            val o = item.jsonObject
            Vector(o.str("name"), hex(o.str("hex")), frameOf(o.getValue("msg").jsonObject))
        }
    }

    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int

    private fun frameOf(msg: JsonObject): Frame = when (val type = msg.str("type")) {
        "hello" -> Frame.Hello(msg.int("ver"), msg.int("role"), msg.str("name"))
        "ping" -> Frame.Ping(msg.getValue("seq").jsonPrimitive.long)
        "pong" -> Frame.Pong(msg.getValue("seq").jsonPrimitive.long)
        "move" -> Frame.Move(msg.int("dx"), msg.int("dy"))
        "button" -> Frame.Button(msg.int("button"), msg.getValue("down").jsonPrimitive.boolean)
        "scroll" -> Frame.Scroll(msg.int("dx"), msg.int("dy"), msg.getValue("notch").jsonPrimitive.boolean)
        else -> error("向量里有不认识的类型 $type")
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test
    fun encodeMatchesSharedVectors() {
        val all = vectors()
        assertTrue(all.size >= 10)
        for (v in all) assertArrayEquals(v.name, v.bytes, Protocol.encode(v.frame))
    }

    @Test
    fun decodeMatchesSharedVectors() {
        for (v in vectors()) assertEquals(v.name, v.frame, FrameReader(ByteArrayInputStream(v.bytes)).next())
    }

    @Test
    fun readerCopesWithOneByteReadsAndSkipsUnknownTypes() {
        val unknown = byteArrayOf(0x03, 0x7F, 0x01, 0x02)
        val stream = Protocol.encode(Frame.Move(1, 2)) + unknown + Protocol.encode(Frame.Button(1, true))
        val reader = FrameReader(OneByteAtATime(stream))
        assertEquals(Frame.Move(1, 2), reader.next())
        assertEquals(Frame.Button(1, true), reader.next())
        assertThrows(EOFException::class.java) { reader.next() }
    }

    @Test
    fun truncatedFrameIsEndOfStream() {
        val cut = Protocol.encode(Frame.Move(1, 2)).copyOf(4)
        assertThrows(EOFException::class.java) { FrameReader(ByteArrayInputStream(cut)).next() }
    }

    @Test
    fun knownTypeWithWrongLengthIsAnError() {
        val bad = byteArrayOf(0x02, 0x10, 0x01)
        assertThrows(IOException::class.java) { FrameReader(ByteArrayInputStream(bad)).next() }
    }

    @Test
    fun longNameIsCutOnACharacterBoundary() {
        val encoded = Protocol.encode(Frame.Hello(1, 1, "鼠".repeat(40)))
        val decoded = FrameReader(ByteArrayInputStream(encoded)).next() as Frame.Hello
        // 每个汉字 3 字节，64 字节以内最多放 21 个完整的字
        assertEquals("鼠".repeat(21), decoded.name)
    }

    private class OneByteAtATime(bytes: ByteArray) : InputStream() {
        private val inner = ByteArrayInputStream(bytes)
        override fun read(): Int = inner.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, minOf(len, 1))
    }
}
