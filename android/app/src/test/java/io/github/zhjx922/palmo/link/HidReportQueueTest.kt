package io.github.zhjx922.palmo.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HidReportQueueTest {
    private val queue = HidReportQueue(intervalMs = 8)
    private val out = ByteArray(HidReport.SIZE)

    /** 取出一份报告并解码成 (按键, dx, dy, 滚轮, 横向滚轮)；没有可发的返回 null。 */
    private fun poll(nowMs: Long): List<Int>? {
        if (!queue.poll(nowMs, out)) return null
        fun i16(at: Int) = ((out[at].toInt() and 0xFF) or (out[at + 1].toInt() shl 8)).toShort().toInt()
        return listOf(out[0].toInt(), i16(1), i16(3), out[5].toInt(), out[6].toInt())
    }

    @Test
    fun nothingToSendWhenIdle() {
        assertEquals(HidReportQueue.NEVER, queue.nextPollMs(100))
        assertEquals(null, poll(100))
    }

    @Test
    fun fractionsOfACountAreCarriedOver() {
        queue.move(0.4f, -0.4f)
        assertEquals(null, poll(0))
        assertEquals(HidReportQueue.NEVER, queue.nextPollMs(0))
        queue.move(0.4f, -0.4f)
        queue.move(0.4f, -0.4f)
        assertEquals(listOf(0, 1, -1, 0, 0), poll(0))
        // 剩下的 0.2 没有丢：再来 0.8 就又够一个计数
        queue.move(0.8f, -0.8f)
        assertEquals(listOf(0, 1, -1, 0, 0), poll(8))
        assertEquals(null, poll(16))
    }

    @Test
    fun motionIsBatchedAtTheReportInterval() {
        queue.move(5f, 0f)
        assertEquals(0L, queue.nextPollMs(0))
        assertEquals(listOf(0, 5, 0, 0, 0), poll(0))
        queue.move(3f, 1f)
        queue.move(4f, 1f)
        assertEquals("间隔没到不发", null, poll(3))
        assertEquals(8L, queue.nextPollMs(3))
        assertEquals(listOf(0, 7, 2, 0, 0), poll(8))
    }

    @Test
    fun aPressAndReleaseInTheSameInstantAreTwoReports() {
        queue.button(HidReport.BUTTON_MIDDLE, true)
        queue.button(HidReport.BUTTON_MIDDLE, false)
        assertEquals(listOf(HidReport.BUTTON_MIDDLE, 0, 0, 0, 0), poll(0))
        assertEquals("松开要等一个间隔", null, poll(1))
        assertEquals(8L, queue.nextPollMs(1))
        assertEquals(listOf(0, 0, 0, 0, 0), poll(8))
        assertEquals(HidReportQueue.NEVER, queue.nextPollMs(9))
    }

    @Test
    fun buttonChangesKeepTheirOrder() {
        queue.button(HidReport.BUTTON_LEFT, true)
        queue.button(HidReport.BUTTON_RIGHT, true)
        queue.button(HidReport.BUTTON_LEFT, false)
        queue.button(HidReport.BUTTON_RIGHT, false)
        val states = listOf(0L, 8L, 16L, 24L).map { poll(it)!![0] }
        assertEquals(listOf(0x01, 0x03, 0x02, 0x00), states)
        assertEquals(0, queue.reportedButtons)
    }

    @Test
    fun aButtonChangeDoesNotWaitForTheMotionInterval() {
        queue.move(5f, 0f)
        assertEquals(listOf(0, 5, 0, 0, 0), poll(0))
        queue.button(HidReport.BUTTON_LEFT, true)
        assertEquals(1L, queue.nextPollMs(1))
        assertEquals(listOf(HidReport.BUTTON_LEFT, 0, 0, 0, 0), poll(1))
        assertEquals(HidReport.BUTTON_LEFT, queue.reportedButtons)
    }

    @Test
    fun motionBeforeAClickTravelsWithIt() {
        queue.move(5f, 0f)
        assertEquals(listOf(0, 5, 0, 0, 0), poll(0))
        // 位移的间隔还没到，但按键要立刻发：之前攒的位移跟着走，点击落在移动之后的位置
        queue.move(10f, -4f)
        queue.button(HidReport.BUTTON_LEFT, true)
        assertEquals(listOf(HidReport.BUTTON_LEFT, 10, -4, 0, 0), poll(2))
    }

    @Test
    fun aHeldButtonIsRepeatedInMotionReports() {
        queue.button(HidReport.BUTTON_LEFT, true)
        assertEquals(listOf(HidReport.BUTTON_LEFT, 0, 0, 0, 0), poll(0))
        queue.move(6f, 0f)
        assertEquals(listOf(HidReport.BUTTON_LEFT, 6, 0, 0, 0), poll(8))
    }

    @Test
    fun repeatedButtonStatesAreIgnored() {
        queue.button(HidReport.BUTTON_LEFT, true)
        queue.button(HidReport.BUTTON_LEFT, true)
        queue.button(HidReport.BUTTON_RIGHT, false)
        assertEquals(listOf(HidReport.BUTTON_LEFT, 0, 0, 0, 0), poll(0))
        assertEquals(HidReportQueue.NEVER, queue.nextPollMs(100))
    }

    @Test
    fun aHugeMoveIsSplitAcrossReports() {
        queue.move(70000f, -70000f)
        assertEquals(listOf(0, 32767, -32767, 0, 0), poll(0))
        assertEquals(listOf(0, 32767, -32767, 0, 0), poll(8))
        assertEquals(listOf(0, 4466, -4466, 0, 0), poll(16))
        assertEquals(null, poll(24))
    }

    @Test
    fun scrollingAccumulatesToWholeNotches() {
        queue.scroll(0f, 0.5f)
        assertEquals(null, poll(0))
        queue.scroll(-0.25f, 0.75f)
        assertEquals(listOf(0, 0, 0, 1, 0), poll(0))
        queue.scroll(-0.8f, 0f)
        assertEquals(listOf(0, 0, 0, 0, -1), poll(8))
    }

    @Test
    fun aReportCarriesAtMost127Notches() {
        queue.scroll(0f, -300f)
        assertEquals(listOf(0, 0, 0, -127, 0), poll(0))
        assertEquals(listOf(0, 0, 0, -127, 0), poll(8))
        assertEquals(listOf(0, 0, 0, -46, 0), poll(16))
        assertEquals(null, poll(24))
    }

    @Test
    fun clearDropsEverythingAndReleasesButtons() {
        queue.button(HidReport.BUTTON_LEFT, true)
        assertTrue(queue.poll(0, out))
        queue.move(50f, 50f)
        queue.button(HidReport.BUTTON_RIGHT, true)
        queue.clear()
        assertEquals(0, queue.reportedButtons)
        assertFalse(queue.poll(100, out))
        assertEquals(HidReportQueue.NEVER, queue.nextPollMs(100))
        // 断开前按着的键不会带到下一次连接里
        queue.button(HidReport.BUTTON_RIGHT, true)
        assertEquals(listOf(HidReport.BUTTON_RIGHT, 0, 0, 0, 0), poll(200))
    }
}
