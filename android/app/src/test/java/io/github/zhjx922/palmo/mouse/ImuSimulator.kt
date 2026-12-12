package io.github.zhjx922.palmo.mouse

import java.util.Random
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 测试用的传感器模拟器：给定手机的运动，算出加速度计和陀螺仪该有的读数，喂给 [DeskMotionTracker]。
 *
 * 噪声、量化步长和采样率取自小米 15（lsm6dsv）平放在桌面上的实测数据。
 * 运动用世界坐标系里的加速度和机身坐标系里的角速度描述，姿态用旋转矩阵累积，重力分量随姿态变化。
 */
class ImuSimulator(private val tracker: DeskMotionTracker, seed: Long = 1L) {
    /** 加速度计零偏。静止读数里更大的一块来自手机本身没有完全放平，用 [tiltBy] 模拟。 */
    var accelBias = doubleArrayOf(0.03, -0.02, 0.07)
    var gyroBias = doubleArrayOf(0.0002, 0.0, -0.0013)
    var accelNoise = doubleArrayOf(0.011, 0.008, 0.029)
    var gyroNoise = 0.0006

    /**
     * 滑动时的摩擦震动：每 1 m/s 的速度带来这么多 m/s² 的水平随机加速度。0 相当于非常顺滑的鼠标垫。
     * 震动是手机真实的高频抖动，位移只有微米级，所以它没有低频成分，积分下来不会变成速度。
     */
    var frictionNoise = 1.0

    /** 手推着走时免不了的轻微转动：每 1 m/s 的速度带来这么多 rad/s 的随机偏航角速度（变化较慢）。 */
    var handYawJitter = 0.3

    var tNs = 5_000_000_000L
        private set

    /** 真实位移，按鼠标的方式累计：机身坐标系里的位移，+x 向右，+y 向下（朝使用者）。单位毫米。 */
    var truthX = 0.0
        private set
    var truthY = 0.0
        private set

    private val random = Random(seed)

    // 机身到世界的旋转矩阵，按行存
    private val r = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
    private var vx = 0.0
    private var vy = 0.0
    private var vz = 0.0
    private var yawJitter = 0.0
    private var frictionX = 0.0
    private var frictionY = 0.0

    val seconds: Double get() = (tNs - START_NS) * 1e-9

    /** 开始前把手机摆成某个姿态，比如桌面是斜的。角度单位弧度。 */
    fun tiltBy(aboutX: Double, aboutY: Double) {
        rotate(aboutX, aboutY, 0.0)
    }

    /** 推进一个采样。加速度是世界坐标系的（m/s²），角速度是机身坐标系的（rad/s）。 */
    fun step(
        ax: Double = 0.0, ay: Double = 0.0, az: Double = 0.0,
        wx: Double = 0.0, wy: Double = 0.0, wz: Double = 0.0,
        extraX: Double = 0.0, extraY: Double = 0.0, extraZ: Double = 0.0,
    ) {
        vx += ax * DT
        vy += ay * DT
        vz += az * DT
        // 手的抖动是慢变化的：白噪声过一个 20 毫秒的低通，幅度随速度变化
        yawJitter += (random.nextGaussian() * JITTER_GAIN - yawJitter) * JITTER_ALPHA
        val wzTotal = wz + yawJitter * handYawJitter * hypot(vx, vy)
        rotate(wx * DT, wy * DT, wzTotal * DT)

        // 加速度计测的是比力：世界坐标系里的 (a + g)，转到机身坐标系
        val fx = ax
        val fy = ay
        val fz = az + GRAVITY
        var bx = r[0] * fx + r[3] * fy + r[6] * fz
        var by = r[1] * fx + r[4] * fy + r[7] * fz
        val bz = r[2] * fx + r[5] * fy + r[8] * fz

        val speed = hypot(vx, vy)
        if (frictionNoise > 0.0) {
            // 白噪声的一阶差分：只有高频，没有直流
            val nx = random.nextGaussian()
            val ny = random.nextGaussian()
            val scale = frictionNoise * speed / sqrt(2.0)
            bx += (nx - frictionX) * scale
            by += (ny - frictionY) * scale
            frictionX = nx
            frictionY = ny
        }

        // 真实位移：机身坐标系里的速度积分
        val bodyVx = r[0] * vx + r[3] * vy + r[6] * vz
        val bodyVy = r[1] * vx + r[4] * vy + r[7] * vz
        truthX += bodyVx * DT * 1000.0
        truthY -= bodyVy * DT * 1000.0

        tracker.onGyro(
            quantize(wx + gyroBias[0] + random.nextGaussian() * gyroNoise, GYRO_STEP),
            quantize(wy + gyroBias[1] + random.nextGaussian() * gyroNoise, GYRO_STEP),
            quantize(wzTotal + gyroBias[2] + random.nextGaussian() * gyroNoise, GYRO_STEP),
        )
        tracker.onAccel(
            tNs,
            quantize(bx + extraX + accelBias[0] + random.nextGaussian() * accelNoise[0], ACCEL_STEP),
            quantize(by + extraY + accelBias[1] + random.nextGaussian() * accelNoise[1], ACCEL_STEP),
            quantize(bz + extraZ + accelBias[2] + random.nextGaussian() * accelNoise[2], ACCEL_STEP),
        )
        tNs += DT_NS
    }

    /** 静止 [seconds] 秒。 */
    fun rest(seconds: Double) {
        stop()
        repeat(samples(seconds)) { step() }
    }

    /**
     * 平滑地移动一段：加速、减速、停下（最小加加速度轨迹）。位移是世界坐标系里的毫米，+x 向右，+y 向前。
     * [yaw] 是这段时间里手机在桌面上总共转过的角度（弧度）。
     */
    fun stroke(dxMm: Double, dyMm: Double, seconds: Double, yaw: Double = 0.0) {
        val n = samples(seconds)
        for (i in 0 until n) {
            val tau = (i + 0.5) / n
            val a = (60 * tau - 180 * tau * tau + 120 * tau * tau * tau) / (seconds * seconds)
            val w = yaw * bell(tau) / seconds
            step(ax = dxMm / 1000.0 * a, ay = dyMm / 1000.0 * a, wz = w)
        }
        stop()
    }

    /** 先加速、匀速滑一段、再减速停下。[rampSeconds] 是加速和减速各自的时长，[glideSeconds] 是匀速的时长。 */
    fun strokeWithGlide(dxMm: Double, rampSeconds: Double, glideSeconds: Double) {
        // 加速段的速度按 3τ² − 2τ³ 从 0 升到峰值，走过 峰值 × 时长 / 2；减速段对称
        val peak = dxMm / 1000.0 / (rampSeconds + glideSeconds)
        val n = samples(rampSeconds)
        for (i in 0 until n) {
            val tau = (i + 0.5) / n
            step(ax = peak / rampSeconds * 6 * tau * (1 - tau))
        }
        repeat(samples(glideSeconds)) { step() }
        for (i in 0 until n) {
            val tau = (i + 0.5) / n
            step(ax = -peak / rampSeconds * 6 * tau * (1 - tau))
        }
        stop()
    }

    /** 原地翘动：绕机身 x、y 轴转过给定角度（弧度），用时 [seconds]，不平移。 */
    fun rock(aboutX: Double, aboutY: Double, seconds: Double) {
        val n = samples(seconds)
        for (i in 0 until n) {
            val rate = bell((i + 0.5) / n) / seconds
            step(wx = aboutX * rate, wy = aboutY * rate)
        }
    }

    /** 手指敲屏幕或震动马达：水平方向上一阵衰减的震荡，来回对称。 */
    fun buzz(peak: Double, seconds: Double, hz: Double = 160.0) {
        val n = samples(seconds)
        for (i in 0 until n) {
            val t = i * DT
            val envelope = peak * sin(Math.PI * (i + 0.5) / n)
            step(
                extraX = 0.3 * envelope * sin(2 * Math.PI * hz * t + 1.0),
                extraY = envelope * sin(2 * Math.PI * hz * t),
                extraZ = 0.5 * envelope * sin(2 * Math.PI * hz * t + 2.0),
            )
        }
    }

    /**
     * 把手机从桌面上拿起来（[heightMm] 为正）或放回去（为负），同时绕机身 x 轴倾斜 [tilt] 弧度。
     */
    fun lift(heightMm: Double, tilt: Double, seconds: Double) {
        val n = samples(seconds)
        for (i in 0 until n) {
            val tau = (i + 0.5) / n
            val a = (60 * tau - 180 * tau * tau + 120 * tau * tau * tau) / (seconds * seconds)
            step(az = heightMm / 1000.0 * a, wx = tilt * bell(tau) / seconds)
        }
        stop()
    }

    /** 拿在手里：手一直在轻微晃动。[sway] 是晃动的加速度幅度，[jitter] 是角速度的标准差。 */
    fun holdInHand(seconds: Double, sway: Double = 1.5, jitter: Double = 0.04) {
        val n = samples(seconds)
        var jx = 0.0
        var jy = 0.0
        var jz = 0.0
        for (i in 0 until n) {
            val t = i * DT
            jx += (random.nextGaussian() * JITTER_GAIN - jx) * JITTER_ALPHA
            jy += (random.nextGaussian() * JITTER_GAIN - jy) * JITTER_ALPHA
            jz += (random.nextGaussian() * JITTER_GAIN - jz) * JITTER_ALPHA
            step(
                ax = sway * sin(2 * Math.PI * 1.3 * t),
                ay = 0.6 * sway * sin(2 * Math.PI * 0.9 * t + 1.0),
                wx = jx * jitter, wy = jy * jitter, wz = jz * jitter,
            )
        }
        stop()
    }

    /** 把速度清零：一段运动结束后去掉数值积分留下的零头。 */
    fun stop() {
        vx = 0.0
        vy = 0.0
        vz = 0.0
    }

    private fun samples(seconds: Double) = (seconds / DT).roundToInt()

    /** 在机身坐标系里转过一个小角度（旋转向量），右乘到姿态上。 */
    private fun rotate(rx: Double, ry: Double, rz: Double) {
        val angle = sqrt(rx * rx + ry * ry + rz * rz)
        if (angle < 1e-12) return
        val kx = rx / angle
        val ky = ry / angle
        val kz = rz / angle
        val c = cos(angle)
        val s = sin(angle)
        val v = 1 - c
        val e = doubleArrayOf(
            c + kx * kx * v, kx * ky * v - kz * s, kx * kz * v + ky * s,
            ky * kx * v + kz * s, c + ky * ky * v, ky * kz * v - kx * s,
            kz * kx * v - ky * s, kz * ky * v + kx * s, c + kz * kz * v,
        )
        val out = DoubleArray(9)
        for (row in 0..2) for (col in 0..2) {
            out[row * 3 + col] = r[row * 3] * e[col] + r[row * 3 + 1] * e[3 + col] + r[row * 3 + 2] * e[6 + col]
        }
        out.copyInto(r)
    }

    companion object {
        const val RATE_HZ = 464.8
        const val DT = 1.0 / RATE_HZ
        const val DT_NS = 2_151_463L
        const val GRAVITY = 9.80665
        const val START_NS = 5_000_000_000L
        private const val ACCEL_STEP = 0.00478564
        private const val GYRO_STEP = 0.00122173
        private const val JITTER_ALPHA = 0.1
        /** 让低通之后的抖动标准差为 1。 */
        private const val JITTER_GAIN = 4.36

        /** 最小加加速度轨迹的速度曲线，在 0..1 上积分为 1。 */
        fun bell(tau: Double): Double = 30 * tau * tau * (1 - tau) * (1 - tau)

        private fun quantize(value: Double, step: Double): Float = (Math.round(value / step) * step).toFloat()
    }
}
