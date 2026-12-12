package io.github.zhjx922.palmo.mouse

import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 把原始传感器数据录成 CSV，拿到电脑上回放，用真实数据调试惯性追踪算法。
 *
 * 每行一条记录，按到达顺序写：
 * ```
 * # 说明文字
 * A,<时间戳 ns>,<x>,<y>,<z>      加速度 m/s²
 * G,<时间戳 ns>,<x>,<y>,<z>      角速度 rad/s
 * E,<时间戳 ns>,<事件名>          触摸、震动等事件，时间戳取最近一个采样的
 * ```
 * 回放时照原顺序喂给算法，得到的结果和真机上当时完全一样。
 */
class ImuRecorder(private val directory: File) {
    private var writer: BufferedWriter? = null
    private var file: File? = null
    private var lastT = 0L
    private val line = StringBuilder(64)

    val isRecording: Boolean
        @Synchronized get() = writer != null

    /** 开始录制，返回文件；已经在录就返回当前文件。目录不可写时返回 null。 */
    @Synchronized
    fun start(header: List<String>): File? {
        file?.let { if (writer != null) return it }
        return try {
            directory.mkdirs()
            val name = "imu-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".csv"
            val f = File(directory, name)
            val w = f.bufferedWriter(Charsets.UTF_8, BUFFER_BYTES)
            for (h in header) {
                w.write("# ")
                w.write(h)
                w.newLine()
            }
            writer = w
            file = f
            f
        } catch (e: IOException) {
            null
        }
    }

    /** 停止录制并返回文件。 */
    @Synchronized
    fun stop(): File? {
        val w = writer ?: return null
        writer = null
        try {
            w.close()
        } catch (e: IOException) {
            // 最后一小段没写进去，文件前面的内容仍然可用
        }
        return file
    }

    @Synchronized
    fun accel(tNs: Long, x: Float, y: Float, z: Float) = sample('A', tNs, x, y, z)

    @Synchronized
    fun gyro(tNs: Long, x: Float, y: Float, z: Float) = sample('G', tNs, x, y, z)

    /** 记一条事件，比如按键按下。可以从任意线程调用。 */
    @Synchronized
    fun event(name: String) {
        if (writer == null) return
        line.setLength(0)
        line.append("E,").append(lastT).append(',').append(name).append('\n')
        write()
    }

    private fun sample(kind: Char, tNs: Long, x: Float, y: Float, z: Float) {
        lastT = tNs
        if (writer == null) return
        line.setLength(0)
        line.append(kind).append(',').append(tNs).append(',')
            .append(x).append(',').append(y).append(',').append(z).append('\n')
        write()
    }

    private fun write() {
        try {
            writer?.append(line)
        } catch (e: IOException) {
            // 磁盘满了之类：放弃这次录制，不影响鼠标本身
            stop()
        }
    }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
    }
}
