package io.github.zhjx922.palmo.link

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class HidReportTest {
    /** 描述符里的一个输入字段：用途页、用途、位数、取值范围、是不是相对量。 */
    private data class Field(
        val usagePage: Int, val usage: Int, val bits: Int,
        val min: Int, val max: Int, val constant: Boolean, val relative: Boolean,
    )

    /**
     * 按 HID 规范逐项解析描述符，只处理这里用到的项。
     * 用独立的解析结果去核对编码，而不是把同一张表抄两遍。
     */
    private fun parse(descriptor: ByteArray): List<Field> {
        val fields = mutableListOf<Field>()
        var usagePage = 0
        var logicalMin = 0
        var logicalMax = 0
        var reportSize = 0
        var reportCount = 0
        var depth = 0
        val usages = mutableListOf<Int>()
        var usageMin = -1
        var usageMax = -1
        var i = 0
        while (i < descriptor.size) {
            val prefix = descriptor[i].toInt() and 0xFF
            val size = when (prefix and 0x03) { 3 -> 4; else -> prefix and 0x03 }
            var unsigned = 0
            for (b in 0 until size) unsigned = unsigned or ((descriptor[i + 1 + b].toInt() and 0xFF) shl (8 * b))
            val signed = when (size) {
                1 -> unsigned.toByte().toInt()
                2 -> unsigned.toShort().toInt()
                else -> unsigned
            }
            when (prefix and 0xFC) {
                0x04 -> usagePage = unsigned
                0x14 -> logicalMin = signed
                0x24 -> logicalMax = signed
                0x74 -> reportSize = unsigned
                0x94 -> reportCount = unsigned
                0x08 -> usages += unsigned
                0x18 -> usageMin = unsigned
                0x28 -> usageMax = unsigned
                0xA0 -> { depth++; usages.clear() }
                0xC0 -> depth--
                0x80 -> {
                    val list = if (usageMin >= 0) (usageMin..usageMax).toList() else usages.toList()
                    for (n in 0 until reportCount) {
                        fields += Field(
                            usagePage = usagePage,
                            usage = list.getOrElse(n) { list.lastOrNull() ?: 0 },
                            bits = reportSize,
                            min = logicalMin,
                            max = logicalMax,
                            constant = unsigned and 0x01 != 0,
                            relative = unsigned and 0x04 != 0,
                        )
                    }
                    usages.clear()
                    usageMin = -1
                    usageMax = -1
                }
                else -> error("描述符里有没处理的项：0x${prefix.toString(16)}")
            }
            i += 1 + size
        }
        assertEquals("集合没有配对关闭", 0, depth)
        return fields
    }

    @Test
    fun descriptorDescribesExactlyTheReportWeSend() {
        val fields = parse(HidReport.DESCRIPTOR)
        assertEquals(HidReport.SIZE * 8, fields.sumOf { it.bits })

        val data = fields.filter { !it.constant }
        // 三个按键，各占一位
        assertEquals(listOf(1, 2, 3), data.take(3).map { it.usage })
        assertEquals(setOf(0x09), data.take(3).map { it.usagePage }.toSet())
        assertEquals(setOf(1), data.take(3).map { it.bits }.toSet())

        // X、Y：通用桌面页的 0x30、0x31，16 位相对量
        val (x, y, wheel, pan) = data.drop(3)
        assertEquals(Field(0x01, 0x30, 16, -32767, 32767, constant = false, relative = true), x)
        assertEquals(Field(0x01, 0x31, 16, -32767, 32767, constant = false, relative = true), y)
        // 滚轮：通用桌面页的 0x38；横向滚轮：消费类页的 AC Pan
        assertEquals(Field(0x01, 0x38, 8, -127, 127, constant = false, relative = true), wheel)
        assertEquals(Field(0x0C, 0x238, 8, -127, 127, constant = false, relative = true), pan)

        // 字段的先后顺序就是字节顺序：按键、补位、X、Y、滚轮、横向滚轮
        assertEquals(listOf(1, 1, 1, 5, 16, 16, 8, 8), fields.map { it.bits })
    }

    @Test
    fun encodesLittleEndianRelativeMotion() {
        assertArrayEquals(
            byteArrayOf(0x01, 0x10, 0x00, 0xE0.toByte(), 0xFF.toByte(), 0x00, 0x00),
            HidReport.encode(HidReport.BUTTON_LEFT, dx = 16, dy = -32, wheel = 0, pan = 0),
        )
        assertArrayEquals(
            byteArrayOf(0x06, 0x00, 0x00, 0x00, 0x00, 0xFF.toByte(), 0x02),
            HidReport.encode(HidReport.BUTTON_RIGHT or HidReport.BUTTON_MIDDLE, 0, 0, wheel = -1, pan = 2),
        )
        assertArrayEquals(
            byteArrayOf(0x00, 0x34, 0x12, 0xCC.toByte(), 0xED.toByte(), 0x00, 0x00),
            HidReport.encode(0, dx = 0x1234, dy = -0x1234, wheel = 0, pan = 0),
        )
    }

    @Test
    fun clampsValuesToTheDeclaredRange() {
        val report = HidReport.encode(0xFF, dx = 100_000, dy = -100_000, wheel = 500, pan = -500)
        assertArrayEquals(
            byteArrayOf(0x07, 0xFF.toByte(), 0x7F, 0x01, 0x80.toByte(), 0x7F, 0x81.toByte()),
            report,
        )
    }

    @Test
    fun mapsProtocolButtonsToBits() {
        assertEquals(HidReport.BUTTON_LEFT, HidReport.buttonMask(0))
        assertEquals(HidReport.BUTTON_RIGHT, HidReport.buttonMask(1))
        assertEquals(HidReport.BUTTON_MIDDLE, HidReport.buttonMask(2))
        assertEquals(0, HidReport.buttonMask(9))
    }

    @Test
    fun reusesTheCallersBuffer() {
        val buffer = ByteArray(HidReport.SIZE) { 0x55 }
        val result = HidReport.encode(0, 0, 0, 0, 0, buffer)
        assertEquals(buffer, result)
        assertArrayEquals(ByteArray(HidReport.SIZE), buffer)
    }
}
