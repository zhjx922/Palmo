package io.github.zhjx922.palmo.link

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class OutboxTest {
    @Test
    fun consecutiveMovesMergeIntoOne() {
        val box = Outbox()
        box.offer(Frame.Move(3, -1))
        box.offer(Frame.Move(4, -2))
        box.offer(Frame.Move(-1, 10))
        assertEquals(listOf(Frame.Move(6, 7)), box.snapshot())
    }

    @Test
    fun buttonKeepsItsPlaceBetweenMoves() {
        val box = Outbox()
        box.offer(Frame.Move(1, 1))
        box.offer(Frame.Button(0, true))
        box.offer(Frame.Move(2, 2))
        box.offer(Frame.Move(3, 3))
        box.offer(Frame.Button(0, false))
        assertEquals(
            listOf(Frame.Move(1, 1), Frame.Button(0, true), Frame.Move(5, 5), Frame.Button(0, false)),
            box.snapshot(),
        )
    }

    @Test
    fun moveThatWouldOverflowStartsANewFrame() {
        val box = Outbox()
        box.offer(Frame.Move(30000, 0))
        box.offer(Frame.Move(5000, 0))
        assertEquals(listOf(Frame.Move(30000, 0), Frame.Move(5000, 0)), box.snapshot())
    }

    @Test
    fun smoothAndNotchScrollDoNotMix() {
        val box = Outbox()
        box.offer(Frame.Scroll(0, 16, notch = false))
        box.offer(Frame.Scroll(0, 16, notch = false))
        box.offer(Frame.Scroll(0, 1, notch = true))
        box.offer(Frame.Scroll(0, 1, notch = true))
        assertEquals(
            listOf(Frame.Scroll(0, 32, notch = false), Frame.Scroll(0, 2, notch = true)),
            box.snapshot(),
        )
    }

    @Test
    fun drainEncodesEverythingInOrder() {
        val box = Outbox()
        box.offer(Frame.Move(1, 2))
        box.offer(Frame.Button(2, true))
        val out = ByteArrayOutputStream()
        assertTrue(box.drainTo(out))
        assertArrayEquals(
            Protocol.encode(Frame.Move(1, 2)) + Protocol.encode(Frame.Button(2, true)),
            out.toByteArray(),
        )
        assertTrue(box.snapshot().isEmpty())
    }

    @Test
    fun closedOutboxStopsTheWriter() {
        val box = Outbox()
        box.offer(Frame.Move(1, 2))
        box.close()
        assertFalse(box.drainTo(ByteArrayOutputStream()))
    }

    @Test
    fun overflowingQueueClosesItself() {
        val box = Outbox(maxQueued = 4)
        // 按下和松开交替，互相不会合并
        repeat(6) { box.offer(Frame.Button(0, it % 2 == 0)) }
        assertFalse(box.drainTo(ByteArrayOutputStream()))
    }
}
