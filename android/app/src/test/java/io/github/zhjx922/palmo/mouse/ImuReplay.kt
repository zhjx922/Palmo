package io.github.zhjx922.palmo.mouse

import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * 把 [ImuRecorder] 录下的数据按原来的顺序喂给 [DeskMotionTracker]，重现真机上当时的情形。
 */
object ImuReplay {
    class Result(val samples: Int, val seconds: Double, val events: List<String>)

    /** 读取测试资源里的录制文件，文件名以 .gz 结尾时先解压。 */
    fun open(resource: String): InputStream {
        val raw = checkNotNull(javaClass.classLoader?.getResourceAsStream(resource)) { "找不到测试资源 $resource" }
        return if (resource.endsWith(".gz")) GZIPInputStream(raw) else raw
    }

    /**
     * 回放一份录制。每条事件行先交给 [onEvent]，返回 true 的才当作按键通知追踪器，
     * 默认只有按键和滚轮过格算（震动本身那一行只是记录）。
     * [onAccel] 在每个加速度计采样喂给追踪器之前调用，参数是它距第一个采样的秒数。
     */
    fun run(
        input: InputStream,
        tracker: DeskMotionTracker,
        onAccel: (Double) -> Unit = {},
        onEvent: (String) -> Boolean = { !it.startsWith("haptic") },
    ): Result {
        var samples = 0
        var first = 0L
        var last = 0L
        val events = ArrayList<String>()
        input.bufferedReader().useLines { lines ->
            for (line in lines) {
                if (line.isEmpty() || line[0] == '#') continue
                val f = line.split(',')
                // 拔线、杀进程时文件可能停在半行上
                if ((f[0] == "A" || f[0] == "G") && f.size != 5) continue
                if (f[0] == "E" && f.size != 3) continue
                when (f[0]) {
                    "A" -> {
                        val t = f[1].toLong()
                        if (first == 0L) first = t
                        last = t
                        samples++
                        onAccel((t - first) * 1e-9)
                        tracker.onAccel(t, f[2].toFloat(), f[3].toFloat(), f[4].toFloat())
                    }
                    "G" -> tracker.onGyro(f[2].toFloat(), f[3].toFloat(), f[4].toFloat())
                    "E" -> {
                        events += f[2]
                        if (onEvent(f[2])) tracker.onTouch()
                    }
                }
            }
        }
        return Result(samples, (last - first) * 1e-9, events)
    }
}
