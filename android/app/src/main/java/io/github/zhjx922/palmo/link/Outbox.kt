package io.github.zhjx922.palmo.link

import java.io.ByteArrayOutputStream
import java.util.ArrayDeque
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 待发送队列。相邻的 MOVE（或相邻的同类 SCROLL）合并成一帧，
 * 所以电脑端读得慢时只会让单帧位移变大，延迟不会越积越多。按键等其他帧保持原有顺序。
 */
internal class Outbox(private val maxQueued: Int = 512) {
    private val lock = ReentrantLock()
    private val notEmpty = lock.newCondition()
    private val queue = ArrayDeque<Frame>()
    private var closed = false

    fun offer(frame: Frame) = lock.withLock {
        if (closed) return@withLock
        val merged = queue.peekLast()?.let { merge(it, frame) }
        if (merged != null) {
            queue.removeLast()
            queue.addLast(merged)
        } else {
            queue.addLast(frame)
        }
        if (queue.size > maxQueued) {
            // 对端长时间不读，再攒下去没有意义：关掉队列，写线程随之结束并断开连接
            closed = true
            queue.clear()
            notEmpty.signalAll()
        } else {
            notEmpty.signal()
        }
    }

    /** 阻塞到有帧可发，把队列里所有帧编码写进 [out]。队列已关闭时返回 false。 */
    fun drainTo(out: ByteArrayOutputStream): Boolean = lock.withLock {
        while (queue.isEmpty() && !closed) notEmpty.await()
        if (closed) return@withLock false
        while (true) {
            val frame = queue.pollFirst() ?: break
            out.write(Protocol.encode(frame))
        }
        true
    }

    fun close() = lock.withLock {
        closed = true
        queue.clear()
        notEmpty.signalAll()
    }

    /** 测试用：当前排队的帧。 */
    internal fun snapshot(): List<Frame> = lock.withLock { queue.toList() }

    private fun merge(last: Frame, next: Frame): Frame? = when {
        last is Frame.Move && next is Frame.Move -> {
            val dx = last.dx + next.dx
            val dy = last.dy + next.dy
            if (fitsI16(dx) && fitsI16(dy)) Frame.Move(dx, dy) else null
        }
        last is Frame.Scroll && next is Frame.Scroll && last.notch == next.notch -> {
            val dx = last.dx + next.dx
            val dy = last.dy + next.dy
            if (fitsI16(dx) && fitsI16(dy)) Frame.Scroll(dx, dy, last.notch) else null
        }
        else -> null
    }

    private fun fitsI16(v: Int) = v in Short.MIN_VALUE..Short.MAX_VALUE
}
