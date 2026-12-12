package io.github.zhjx922.palmo.mouse

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log

/**
 * 以传感器支持的最高频率读取加速度计和陀螺仪。
 *
 * 优先用未校准的数据：系统的在线校准会在使用过程中突然修正零偏，读数上表现为一个小台阶，
 * 积分时会被当成一次移动。零偏由 [DeskMotionTracker] 自己在静止时估计。
 */
class ImuSource(context: Context, private val listener: Listener) {
    interface Listener {
        /** 加速度，单位 m/s²，含重力。[tNs] 是传感器硬件时间戳。 */
        fun onAccel(tNs: Long, x: Float, y: Float, z: Float)

        /** 角速度，单位 rad/s。 */
        fun onGyro(tNs: Long, x: Float, y: Float, z: Float)
    }

    private val manager: SensorManager? = context.getSystemService(SensorManager::class.java)
    private val accel: Sensor? = pick(Sensor.TYPE_ACCELEROMETER_UNCALIBRATED, Sensor.TYPE_ACCELEROMETER)
    private val gyro: Sensor? = pick(Sensor.TYPE_GYROSCOPE_UNCALIBRATED, Sensor.TYPE_GYROSCOPE)

    private var thread: HandlerThread? = null

    /** 这台手机有没有推算位移所需的两个传感器。 */
    val available: Boolean get() = accel != null && gyro != null

    /** 传感器型号和最高频率，写进录制文件头，方便事后核对。 */
    val description: String
        get() = listOfNotNull(accel, gyro).joinToString("; ") { s ->
            val hz = if (s.minDelay > 0) 1_000_000f / s.minDelay else 0f
            "${s.name} (${s.stringType}) max ${"%.1f".format(hz)} Hz"
        }

    private val callback = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val v = event.values
            when (event.sensor.type) {
                Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_ACCELEROMETER_UNCALIBRATED ->
                    listener.onAccel(event.timestamp, v[0], v[1], v[2])
                Sensor.TYPE_GYROSCOPE, Sensor.TYPE_GYROSCOPE_UNCALIBRATED ->
                    listener.onGyro(event.timestamp, v[0], v[1], v[2])
            }
        }

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
    }

    /** 开始采样。回调在专用线程上，不占主线程。返回是否成功。 */
    @Synchronized
    fun start(): Boolean {
        val m = manager ?: return false
        val a = accel ?: return false
        val g = gyro ?: return false
        if (thread != null) return true
        val t = HandlerThread("imu", Process.THREAD_PRIORITY_DISPLAY).also { it.start() }
        val handler = Handler(t.looper)
        // 采样周期填 0（最快）、上报延迟填 0（不攒批），否则系统会把几十个采样攒在一起再送来
        val ok = try {
            m.registerListener(callback, a, SensorManager.SENSOR_DELAY_FASTEST, 0, handler) &&
                m.registerListener(callback, g, SensorManager.SENSOR_DELAY_FASTEST, 0, handler)
        } catch (e: SecurityException) {
            Log.w(TAG, "没有高频采样权限", e)
            false
        }
        if (!ok) {
            m.unregisterListener(callback)
            t.quitSafely()
            return false
        }
        thread = t
        return true
    }

    @Synchronized
    fun stop() {
        val t = thread ?: return
        thread = null
        manager?.unregisterListener(callback)
        t.quitSafely()
    }

    private fun pick(vararg types: Int): Sensor? {
        val m = manager ?: return null
        for (type in types) m.getDefaultSensor(type)?.let { return it }
        return null
    }

    private companion object {
        const val TAG = "ImuSource"
    }
}
