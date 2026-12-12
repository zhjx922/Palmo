package io.github.zhjx922.palmo.mouse

import android.content.Context
import android.os.Build
import android.util.Log
import io.github.zhjx922.palmo.core.MotionSource
import io.github.zhjx922.palmo.core.PointerAction
import io.github.zhjx922.palmo.core.PointerSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * 标准鼠标模式的位移部分：把传感器、惯性追踪算法和录制工具接在一起。
 * 只在鼠标模式显示在前台时运行，其余时间传感器是关着的。
 */
class DeskMouse(context: Context, private val sink: PointerSink) {
    enum class Status {
        /** 这台手机没有所需的传感器。 */
        UNSUPPORTED,
        STOPPED,
        CALIBRATING,
        NOT_FLAT,
        READY,
        LIFTED,
    }

    private val appContext = context.applicationContext

    // 传感器线程和主线程（按键、撤销位移）都会用到追踪器，统一用这把锁
    private val lock = Any()
    private val tracker = DeskMotionTracker { dx, dy, dt ->
        sink.send(PointerAction.Move(dx, dy, dt, MotionSource.DESK))
    }

    /** 录制文件放在应用自己的外部目录里，用 adb pull 就能取出来，不需要存储权限。 */
    val recordingDirectory = File(appContext.getExternalFilesDir(null) ?: appContext.filesDir, "recordings")
    private val recorder = ImuRecorder(recordingDirectory)

    @Volatile
    private var running = false

    private val _status = MutableStateFlow(Status.STOPPED)
    val status: StateFlow<Status> = _status

    private val source: ImuSource = ImuSource(appContext, object : ImuSource.Listener {
        override fun onAccel(tNs: Long, x: Float, y: Float, z: Float) {
            if (!running) return
            recorder.accel(tNs, x, y, z)
            val now = synchronized(lock) {
                tracker.onAccel(tNs, x, y, z)
                when (tracker.state) {
                    DeskMotionTracker.State.CALIBRATING -> if (tracker.notFlat) Status.NOT_FLAT else Status.CALIBRATING
                    DeskMotionTracker.State.LIFTED -> Status.LIFTED
                    else -> Status.READY
                }
            }
            if (running && _status.value != now) _status.value = now
        }

        override fun onGyro(tNs: Long, x: Float, y: Float, z: Float) {
            if (!running) return
            recorder.gyro(tNs, x, y, z)
            synchronized(lock) { tracker.onGyro(x, y, z) }
        }
    })

    init {
        if (!source.available) _status.value = Status.UNSUPPORTED
    }

    private val _recordingEnabled = MutableStateFlow(false)

    /** 打开后，鼠标模式每次运行都把原始传感器数据录成一个文件。只在内存里，重启应用后恢复为关。 */
    val recordingEnabled: StateFlow<Boolean> = _recordingEnabled

    /** 进入鼠标模式时调用。 */
    fun start() {
        if (!source.available || running) return
        synchronized(lock) { tracker.recalibrate() }
        running = true
        if (source.start()) {
            _status.value = Status.CALIBRATING
            if (_recordingEnabled.value) beginRecording()
        } else {
            running = false
            _status.value = Status.UNSUPPORTED
        }
    }

    /** 离开鼠标模式或应用退到后台时调用。 */
    fun stop() {
        if (!running) return
        running = false
        source.stop()
        endRecording()
        _status.value = Status.STOPPED
    }

    fun recalibrate() {
        synchronized(lock) { tracker.recalibrate() }
    }

    /**
     * 屏幕按键即将按下或松开。必须在按键事件发出之前调用：
     * 这里会撤销手指冲击带出的那一点位移，点击才会落在原来的位置。
     */
    fun impact(event: String) {
        recorder.event(event)
        synchronized(lock) { tracker.onTouch() }
    }

    /** 只在录制文件里记一笔，不影响追踪。 */
    fun note(event: String) = recorder.event(event)

    fun setRecordingEnabled(enabled: Boolean) {
        if (_recordingEnabled.value == enabled) return
        _recordingEnabled.value = enabled
        if (!running) return
        if (enabled) beginRecording() else endRecording()
    }

    /** 已经录了多少个文件。 */
    fun recordingCount(): Int = recordingDirectory.listFiles { f -> f.name.endsWith(".csv") }?.size ?: 0

    private fun beginRecording() {
        val file = recorder.start(
            listOf(
                "virtual-mouse imu recording v1",
                "device=${Build.MANUFACTURER} ${Build.MODEL} android=${Build.VERSION.RELEASE}",
                "sensors=${source.description}",
            )
        )
        Log.i(TAG, if (file != null) "开始录制：${file.path}" else "无法创建录制文件")
    }

    private fun endRecording() {
        recorder.stop()?.let { Log.i(TAG, "录制结束：${it.path}（${it.length() / 1024} KB）") }
    }

    private companion object {
        const val TAG = "DeskMouse"
    }
}
