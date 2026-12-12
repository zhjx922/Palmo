package io.github.zhjx922.palmo.link

/**
 * 蓝牙模式下手机向电脑自称的那只鼠标：HID 报告描述符和报告的编码。
 *
 * 一份报告 7 个字节：按键位图、16 位的相对 X 和 Y、纵向滚轮、横向滚轮。
 * X/Y 用 16 位是为了快速移动时一份报告装得下；滚轮沿用最普通的 8 位整格，各系统都认。
 */
object HidReport {
    const val SIZE = 7

    const val BUTTON_LEFT = 0x01
    const val BUTTON_RIGHT = 0x02
    const val BUTTON_MIDDLE = 0x04

    const val MAX_MOVE = 32767
    const val MAX_WHEEL = 127

    val DESCRIPTOR: ByteArray = bytes(
        0x05, 0x01,       // Usage Page (Generic Desktop)
        0x09, 0x02,       // Usage (Mouse)
        0xA1, 0x01,       // Collection (Application)
        0x09, 0x01,       //   Usage (Pointer)
        0xA1, 0x00,       //   Collection (Physical)
        0x05, 0x09,       //     Usage Page (Button)
        0x19, 0x01,       //     Usage Minimum (1)
        0x29, 0x03,       //     Usage Maximum (3)
        0x15, 0x00,       //     Logical Minimum (0)
        0x25, 0x01,       //     Logical Maximum (1)
        0x95, 0x03,       //     Report Count (3)
        0x75, 0x01,       //     Report Size (1)
        0x81, 0x02,       //     Input (Data, Variable, Absolute)：三个按键
        0x95, 0x01,       //     Report Count (1)
        0x75, 0x05,       //     Report Size (5)
        0x81, 0x03,       //     Input (Constant)：补齐一个字节
        0x05, 0x01,       //     Usage Page (Generic Desktop)
        0x09, 0x30,       //     Usage (X)
        0x09, 0x31,       //     Usage (Y)
        0x16, 0x01, 0x80, //     Logical Minimum (-32767)
        0x26, 0xFF, 0x7F, //     Logical Maximum (32767)
        0x75, 0x10,       //     Report Size (16)
        0x95, 0x02,       //     Report Count (2)
        0x81, 0x06,       //     Input (Data, Variable, Relative)：X、Y
        0x09, 0x38,       //     Usage (Wheel)
        0x15, 0x81,       //     Logical Minimum (-127)
        0x25, 0x7F,       //     Logical Maximum (127)
        0x75, 0x08,       //     Report Size (8)
        0x95, 0x01,       //     Report Count (1)
        0x81, 0x06,       //     Input (Data, Variable, Relative)：纵向滚轮
        0x05, 0x0C,       //     Usage Page (Consumer)
        0x0A, 0x38, 0x02, //     Usage (AC Pan)
        0x15, 0x81,       //     Logical Minimum (-127)
        0x25, 0x7F,       //     Logical Maximum (127)
        0x75, 0x08,       //     Report Size (8)
        0x95, 0x01,       //     Report Count (1)
        0x81, 0x06,       //     Input (Data, Variable, Relative)：横向滚轮
        0xC0,             //   End Collection
        0xC0,             // End Collection
    )

    /** 协议里的按键编号（0 左、1 右、2 中）对应的位。未知编号返回 0。 */
    fun buttonMask(button: Int): Int = when (button) {
        0 -> BUTTON_LEFT
        1 -> BUTTON_RIGHT
        2 -> BUTTON_MIDDLE
        else -> 0
    }

    /**
     * 编码一份报告。[dx]、[dy] 向右、向下为正；[wheel] 为正是滚轮往前滚，[pan] 为正是向右。
     * 超出范围的值会被截断，调用方应该先自己拆成多份。
     */
    fun encode(buttons: Int, dx: Int, dy: Int, wheel: Int, pan: Int, out: ByteArray = ByteArray(SIZE)): ByteArray {
        val x = dx.coerceIn(-MAX_MOVE, MAX_MOVE)
        val y = dy.coerceIn(-MAX_MOVE, MAX_MOVE)
        out[0] = (buttons and 0x07).toByte()
        out[1] = x.toByte()
        out[2] = (x shr 8).toByte()
        out[3] = y.toByte()
        out[4] = (y shr 8).toByte()
        out[5] = wheel.coerceIn(-MAX_WHEEL, MAX_WHEEL).toByte()
        out[6] = pan.coerceIn(-MAX_WHEEL, MAX_WHEEL).toByte()
        return out
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
}
