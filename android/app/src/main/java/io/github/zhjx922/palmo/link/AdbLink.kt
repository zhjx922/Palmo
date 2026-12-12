package io.github.zhjx922.palmo.link

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.system.Os
import android.system.OsConstants
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * 数据线链路：在手机上监听一个抽象命名空间的本地 socket，Mac 助手经 adb 连进来。
 *
 * 只在 App 位于前台时监听。退到后台就关掉 socket，助手那边的连接会立刻失败并每秒重试，
 * 不会在 adbd 里堆积挂起的连接。
 */
class AdbLink(private val localName: String, private val socketName: String = SOCKET_NAME) {

    sealed interface State {
        data object Stopped : State
        data object Listening : State
        data class Connected(val peerName: String) : State
        data class Failed(val reason: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Stopped)
    val state: StateFlow<State> = _state

    private val lock = Any()
    private var listener: Listener? = null
    @Volatile private var session: Session? = null

    private val sendLock = Any()
    private var moveRemX = 0f
    private var moveRemY = 0f
    private var scrollRemX = 0f
    private var scrollRemY = 0f

    val isConnected: Boolean get() = session?.ready == true

    fun start() {
        synchronized(lock) {
            if (listener != null) return
            listener = Listener().also { it.start() }
        }
    }

    fun stop() {
        val (oldListener, oldSession) = synchronized(lock) {
            val l = listener ?: return
            listener = null
            val s = session
            session = null
            l to s
        }
        oldListener.stop()
        oldSession?.close()
        _state.value = State.Stopped
    }

    /** 移动光标，单位 pt。不足 1/16 pt 的零头留到下一次，慢速移动不会被吞掉。 */
    fun sendMove(dxPt: Float, dyPt: Float) {
        if (!dxPt.isFinite() || !dyPt.isFinite()) return
        val s = session?.takeIf { it.ready } ?: return
        synchronized(sendLock) {
            moveRemX += dxPt * UNITS_PER_PT
            moveRemY += dyPt * UNITS_PER_PT
            val ix = wholeUnits(moveRemX)
            val iy = wholeUnits(moveRemY)
            moveRemX -= ix
            moveRemY -= iy
            if (ix != 0 || iy != 0) s.outbox.offer(Frame.Move(ix, iy))
        }
    }

    fun sendButton(button: Int, down: Boolean) {
        val s = session?.takeIf { it.ready } ?: return
        s.outbox.offer(Frame.Button(button, down))
    }

    /** 平滑滚动，内容位移，单位 pt。 */
    fun sendScroll(dxPt: Float, dyPt: Float) {
        if (!dxPt.isFinite() || !dyPt.isFinite()) return
        val s = session?.takeIf { it.ready } ?: return
        synchronized(sendLock) {
            scrollRemX += dxPt * UNITS_PER_PT
            scrollRemY += dyPt * UNITS_PER_PT
            val ix = wholeUnits(scrollRemX)
            val iy = wholeUnits(scrollRemY)
            scrollRemX -= ix
            scrollRemY -= iy
            if (ix != 0 || iy != 0) s.outbox.offer(Frame.Scroll(ix, iy, notch = false))
        }
    }

    /** 滚轮整格。 */
    fun sendWheel(dx: Int, dy: Int) {
        if (dx == 0 && dy == 0) return
        val s = session?.takeIf { it.ready } ?: return
        s.outbox.offer(Frame.Scroll(dx, dy, notch = true))
    }

    private fun wholeUnits(v: Float): Int =
        v.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())

    private fun resetRemainders() = synchronized(sendLock) {
        moveRemX = 0f
        moveRemY = 0f
        scrollRemX = 0f
        scrollRemY = 0f
    }

    /** 一次前台周期内的监听。每次 [start] 都新建一个，[stop] 之后不再复用。 */
    private inner class Listener {
        @Volatile private var stopped = false
        @Volatile private var server: LocalServerSocket? = null
        private var acceptThread: Thread? = null

        fun start() {
            acceptThread = thread(name = "vm-adb-accept") { run() }
        }

        fun stop() {
            stopped = true
            server?.let(::closeServer)
            acceptThread?.join(JOIN_TIMEOUT_MS)
        }

        private fun run() {
            val srv = open() ?: return
            try {
                while (!stopped) {
                    val sock = try {
                        srv.accept()
                    } catch (e: IOException) {
                        if (!stopped) Log.w(TAG, "accept 失败：${e.message}")
                        break
                    }
                    if (stopped) {
                        closeQuietly(sock)
                        break
                    }
                    if (!isFromAdb(sock)) {
                        Log.w(TAG, "拒绝了一个不是来自 adb 的连接")
                        closeQuietly(sock)
                        continue
                    }
                    adopt(Session(sock))
                }
            } finally {
                closeServer(srv)
            }
        }

        /** 上一个监听刚关掉时名字可能还没释放，所以重试几次。 */
        private fun open(): LocalServerSocket? {
            var lastError: IOException? = null
            repeat(BIND_ATTEMPTS) {
                if (stopped) return null
                try {
                    val srv = LocalServerSocket(socketName)
                    server = srv
                    if (stopped) {
                        closeServer(srv)
                        return null
                    }
                    _state.value = State.Listening
                    return srv
                } catch (e: IOException) {
                    lastError = e
                    Thread.sleep(BIND_RETRY_DELAY_MS)
                }
            }
            Log.e(TAG, "无法监听 $socketName", lastError)
            if (!stopped) _state.value = State.Failed(lastError?.message ?: "无法监听本地 socket")
            return null
        }

        /** 新连接顶替旧连接：助手重启后旧连接可能还没被发现断开。 */
        private fun adopt(s: Session) {
            val old = synchronized(lock) {
                if (listener !== this) {
                    s.close()
                    return
                }
                val previous = session
                session = s
                previous
            }
            old?.close()
            thread(name = "vm-adb-session") { runSession(s) }
        }
    }

    private fun runSession(s: Session) {
        var writer: Thread? = null
        try {
            val out = s.socket.outputStream
            val reader = FrameReader(s.socket.inputStream)

            s.socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            out.write(Protocol.encode(Frame.Hello(Protocol.VERSION, Protocol.ROLE_PHONE, localName)))
            out.flush()
            val hello = reader.next()
            if (hello !is Frame.Hello || hello.ver != Protocol.VERSION || hello.role != Protocol.ROLE_DESKTOP) {
                throw IOException("握手失败，收到 $hello")
            }

            // 助手每秒发一次 PING，超过这个时间没动静就认为断了
            s.socket.soTimeout = HEARTBEAT_TIMEOUT_MS
            writer = thread(name = "vm-adb-writer") { writeLoop(s, out) }
            resetRemainders()
            synchronized(lock) {
                if (session !== s) throw IOException("已被新连接顶替")
                s.ready = true
                _state.value = State.Connected(hello.name)
            }
            Log.i(TAG, "数据线已连接：${hello.name}")

            while (true) {
                val frame = reader.next()
                if (frame is Frame.Ping) s.outbox.offer(Frame.Pong(frame.seq))
            }
        } catch (e: IOException) {
            Log.i(TAG, "数据线连接结束：${e.message ?: e.javaClass.simpleName}")
        } finally {
            s.close()
            writer?.join(JOIN_TIMEOUT_MS)
            synchronized(lock) {
                if (session === s) {
                    session = null
                    _state.value = State.Listening
                }
            }
        }
    }

    private fun writeLoop(s: Session, out: OutputStream) {
        val batch = ByteArrayOutputStream(256)
        try {
            while (s.outbox.drainTo(batch)) {
                batch.writeTo(out)
                out.flush()
                batch.reset()
            }
        } catch (e: IOException) {
            Log.i(TAG, "写入失败：${e.message}")
        } finally {
            s.close()
        }
    }

    private class Session(val socket: LocalSocket) {
        val outbox = Outbox()
        @Volatile var ready = false
        private val closed = AtomicBoolean(false)

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            ready = false
            outbox.close()
            // 先 shutdown 才能叫醒阻塞在读写里的线程
            try { socket.shutdownInput() } catch (_: IOException) {}
            try { socket.shutdownOutput() } catch (_: IOException) {}
            closeQuietly(socket)
        }
    }

    companion object {
        const val SOCKET_NAME = "palmo"

        private const val TAG = "AdbLink"
        private const val UNITS_PER_PT = 16f
        private const val HANDSHAKE_TIMEOUT_MS = 2000
        private const val HEARTBEAT_TIMEOUT_MS = 3000
        private const val JOIN_TIMEOUT_MS = 500L
        private const val BIND_ATTEMPTS = 10
        private const val BIND_RETRY_DELAY_MS = 100L

        // android.os.Process 里的同名常量要到 API 29 才有，这里自己定义
        private const val UID_ROOT = 0
        private const val UID_SHELL = 2000

        /** adbd 在正式版系统上以 shell 身份运行，在 userdebug 上可能是 root。别的 App 连进来一律拒绝。 */
        private fun isFromAdb(sock: LocalSocket): Boolean = try {
            val uid = sock.peerCredentials.uid
            uid == UID_SHELL || uid == UID_ROOT
        } catch (e: IOException) {
            false
        }

        private fun closeServer(srv: LocalServerSocket) {
            // 只 close 叫不醒阻塞在 accept() 里的线程，名字也不会释放，必须先 shutdown
            try { Os.shutdown(srv.fileDescriptor, OsConstants.SHUT_RDWR) } catch (_: Exception) {}
            try { srv.close() } catch (_: IOException) {}
        }

        private fun closeQuietly(sock: LocalSocket) {
            try { sock.close() } catch (_: IOException) {}
        }
    }
}
