package io.github.zhjx922.palmo.mouse

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 用加速度计和陀螺仪推算手机在桌面上的平移，让手机可以像鼠标一样推着用。
 *
 * 手机没有鼠标的光学定位传感器，只能对加速度积分得到速度。积分会漂移，所以算法的重心是两件事：
 * 把重力从读数里扣干净，以及尽早判断"手机停下了"并把速度清零。
 *
 * - 静止基线：手机不动时的读数就是重力加上传感器零偏。静止时不断用一小段平均值更新它。
 * - 倾斜跟踪：按键会让手机在桌面上微微翘动，重力在水平方向的分量随之变化。用陀螺仪推算基线
 *   随姿态的变化，翘动就不会被当成平移。
 * - 起动：水平加速度超过噪声阈值后开始积分，并补上起动前几十毫秒的加速度。
 * - 停止：滑动时的摩擦震动消失、角速度和加速度都回到静止水平，就把速度清零。
 *   速度估计偏了的时候，减速阶段会"减过头"而反向，这时先按住不输出，确认是真的掉头才放行。
 * - 抬起：倾斜角或离桌高度超出在桌面上可能出现的范围，就冻结输出，等重新放平静止后恢复。
 * - 桌面姿态：手机在同一张桌面上静止时，读数几乎总是同一个值（实测前后相差不到 0.02 m/s²），
 *   不管中间推过、转过还是拿起来过。把它记下来：放回桌面时直接用它恢复跟踪，不必重新静置；
 *   剧烈推动之后陀螺仪推算的基线带了误差，收尾时也用它纠正。
 * - 点击防抖：手指按屏幕的冲击和震动马达都会晃到传感器。这类晃动来回对称，积分下来接近零，
 *   所以不需要停止积分，只在按键前后一小段时间里把位移先扣着，速度明显大于晃动的幅度才放行。
 *
 * 纯计算，不依赖 Android 类。坐标沿用传感器的：x 朝屏幕右侧，y 朝屏幕顶部，z 垂直屏幕向外。
 * 这个类自己不加锁，调用方要保证各个方法不会同时执行。
 */
class DeskMotionTracker(
    val params: Params = Params(),
    private val output: Output,
) {
    fun interface Output {
        /** 光标方向的位移：+x 向右，+y 向下（手机朝自己拉）。单位毫米和毫秒。 */
        fun move(dxMm: Float, dyMm: Float, dtMs: Float)
    }

    enum class State {
        /** 正在等手机静止以测量基线。 */
        CALIBRATING,
        REST,
        MOVING,
        /** 手机被拿起，输出冻结。 */
        LIFTED,
    }

    /** 全部可调参数。加速度单位 m/s²，角速度 rad/s，速度 m/s，时间秒。 */
    class Params {
        /** 首次校准需要连续静止这么久。 */
        var calibrationSeconds = 0.5f
        /** 静止时每攒够这么久的数据就更新一次基线。 */
        var restWindowSeconds = 0.3f
        /** 抬起后要重新静止这么久才恢复。 */
        var settleSeconds = 0.25f
        /** 水平方向的重力分量超过这个值就认为没放平，约 11 度。 */
        var flatLimit = 2f
        /** 一段数据里各采样偏离起点不超过这些值才算静止。 */
        var stillAccelTolerance = 0.35f
        var stillGyroTolerance = 0.02f
        /** 移动状态下判断静止用更严的加速度容差：缓慢而持续的加速不能被当成基线吃掉。 */
        var movingStillAccelTolerance = 0.1f
        /** 静止窗口内角速度的均方根超过它，说明手机是被手拿着而不是放在桌上。 */
        var stillGyroRms = 0.012f

        /** 起动阈值 = max(倍数 × 平滑后的静止噪声, 下限)。 */
        var startNoiseFactor = 6f
        var startMin = 0.04f
        /** 连续这么多个采样超过阈值才算起动。 */
        var startSamples = 3
        /** 起动时最多往回补这么久的加速度。 */
        var preTriggerSeconds = 0.05f

        /** "安静"的判定：摩擦震动和角速度的能量不超过静止水平的这么多倍，且加速度低于起动阈值的这个比例。 */
        var quietVibrationFactor = 4f
        var quietGyroFactor = 8f
        /** 角速度能量的阈值不低于这个均方根值的平方，免得陀螺仪噪声特别小的机型过于敏感。 */
        var quietGyroMinRms = 0.006f
        var quietAccelRatio = 0.7f
        /** 安静这么久就判定停下。 */
        var stopQuietSeconds = 0.03f
        /**
         * 没有摩擦震动、也没在转，加速度也不大（低于 [stillAccelLimit]，按基线和桌面姿态里更贴近读数的那个算），
         * 持续这么久就判定停下。真机上推动时，震动和转动从来不会同时消失；而基线带了误差时，
         * 按基线算的加速度可能一直达不到"平静"的标准，只靠它会停不下来。
         */
        var stopStillSeconds = 0.06f
        var stillAccelLimit = 0.1f
        /** 速度估计已经归零这么久，也回到静止。 */
        var idleSeconds = 0.3f

        /**
         * 给速度估计加的"摩擦力"：每秒把速度往零拉这么多。
         * 残余的偏置误差只要比它小，就积不出漂移；代价是很轻的推动会被吃掉。
         */
        var friction = 0.04f

        /** 减速结束后速度已降到这一段峰值的这个比例以下，认为是收尾的残差，按下面的时间常数快速刹停。 */
        var brakeFraction = 0.25f
        var brakeSeconds = 0.02f
        /** 峰值速度的记忆时间。 */
        var peakMemorySeconds = 0.3f

        /** 速度反向后先按住不输出；反向速度达到 max(下限, 比例 × 峰值) 或者按住超过上限时间，才确认是真的掉头。 */
        var holdMinSpeed = 0.05f
        var holdFraction = 0.4f
        var holdMaxSeconds = 0.15f

        /**
         * 速度还不低时就因为"安静"被判定停下，有可能其实是在很顺滑的桌面上匀速滑行。
         * 记住当时的速度这么久；期间如果来了一段方向相反的加速，多半是那次滑行的减速，先扣着不输出，
         * 反向速度超过记住的速度的这么多倍、或者扣着超过上限时间还在动，才当作新的移动放行。
         */
        var lostSpeedMin = 0.04f
        var lostMemorySeconds = 0.6f
        var lostConfirmRatio = 1.2f
        var lostHoldSeconds = 0.3f

        /**
         * 读数和桌面姿态在这个范围之内（水平、竖直），就认为手机平放在原来的桌面上。
         * 实测同一张桌面上各次静止的读数相差不到 0.03，差得更多就当作换了地方，重新测量。
         */
        var homeTolerance = 0.06f
        var homeZTolerance = 0.1f
        /**
         * 剧烈推动的收尾阶段，"加速度已经平静"按这一段加速度峰值的这个比例算，而不只看静止噪声：
         * 推得越猛，积分和基线的残差越大，按静止噪声的标准永远等不到平静。
         */
        var calmPeakFraction = 0.08f
        /** 抬起后，读数回到桌面姿态、角速度平稳（均方根低于此值）持续这么久，就认为放回了桌面。 */
        var touchdownSeconds = 0.08f
        var touchdownGyroRms = 0.03f

        /** 抬起判定：相对上次静止的倾斜角（弧度）、离桌高度（米）。 */
        var liftTiltAngle = 0.09f
        var liftHeight = 0.004f
        /** 判定抬起时撤销这么久之内的位移。 */
        var liftRollbackSeconds = 0.06f

        /** 按键前后的保护期：这么久之内的位移先扣着，速度达到下面的值才放行。 */
        var touchGuardSeconds = 0.09f
        var touchConfirmSpeed = 0.03f
        /** 按键时如果这一段移动才开始了不到这么久，认定它是手指的冲击引起的，整段撤销。 */
        var touchRollbackSeconds = 0.045f

        var maxSpeed = 3f
        /** 输出节流：两次输出至少间隔这么久。 */
        var emitSeconds = 0.004f
    }

    var state = State.CALIBRATING
        private set

    /** 校准迟迟不过的原因是不是"没放平"，给界面提示用。 */
    var notFlat = false
        private set

    /** 当前速度估计，单位 m/s。调试和测试用。 */
    val speed: Float get() = hypot(vx, vy)

    /** 摩擦震动和角速度的能量相对静止水平的倍数。调试用。 */
    val vibrationLevel: Float get() = vibration / vibrationFloor
    val gyroLevel: Float get() = gyroEnergy / gyroFloor

    private var restartRequested = true

    // 最近的原始采样
    private var lastT = 0L
    private var prevAx = 0f
    private var prevAy = 0f
    private var hasGyro = false
    private var gyroX = 0f
    private var gyroY = 0f
    private var gyroZ = 0f

    // 静止基线：手机保持当前姿态不动时加速度计应有的读数，以及陀螺仪零偏
    private var baseX = 0f
    private var baseY = 0f
    private var baseZ = STANDARD_GRAVITY
    private var gyroBiasX = 0f
    private var gyroBiasY = 0f
    private var gyroBiasZ = 0f

    // 桌面姿态：最近一次在静止状态下测到的基线
    private var hasHome = false
    private var homeX = 0f
    private var homeY = 0f
    private var homeZ = STANDARD_GRAVITY

    // 原始读数的短时平均，判断"现在是不是平放在桌面上"用
    private var rawX = 0f
    private var rawY = 0f
    private var rawZ = STANDARD_GRAVITY
    private var touchdownTime = 0f

    // 静止时的噪声水平
    private var accelVariance = 0f
    private var vibrationFloor = MIN_VIBRATION_FLOOR
    private var gyroFloor = MIN_GYRO_FLOOR
    private var startThreshold = 0f

    // 活动度
    private var vibration = 0f
    private var gyroEnergy = 0f
    private var smoothX = 0f
    private var smoothY = 0f

    // 静止窗口的累加：ax ay az gx gy gz
    private val windowSum = DoubleArray(6)
    private val windowRef = FloatArray(6)
    private var windowAccelSq = 0.0
    private var windowGyroSq = 0.0
    private var windowVibration = 0.0
    private var windowTime = 0f
    private var windowCount = 0

    // 起动检测：最近一小段静止期的水平加速度
    private val ringX = FloatArray(RING_SIZE)
    private val ringY = FloatArray(RING_SIZE)
    private val ringDt = FloatArray(RING_SIZE)
    private var ringHead = 0
    private var overCount = 0

    // 积分
    private var vx = 0f
    private var vy = 0f
    private var refX = 0f
    private var refY = 0f
    private var peakSpeed = 0f
    private var peakAccel = 0f
    private var strokeStart = 0L
    private var strokeTime = 0f
    private var quietTime = 0f
    private var stillTime = 0f
    private var idleTime = 0f
    private var decelTime = 0f

    // 位移先扣着不输出的两种情况
    private var hold = Hold.NONE
    private var holdTime = 0f
    private var holdPeak = 0f
    private var heldX = 0f
    private var heldY = 0f
    private var guardUntil = 0L
    private var lostX = 0f
    private var lostY = 0f
    private var lostUntil = 0L

    // 抬起检测
    private var tiltX = 0f
    private var tiltY = 0f
    private var verticalSpeed = 0f
    private var height = 0f

    // 输出
    private var pendingX = 0f
    private var pendingY = 0f
    private var pendingTime = 0f
    private val historyT = LongArray(HISTORY_SIZE)
    private val historyX = FloatArray(HISTORY_SIZE)
    private val historyY = FloatArray(HISTORY_SIZE)
    private var historyHead = 0

    private enum class Hold {
        NONE,
        /** 速度反了向，等着确认是不是真的掉头。 */
        REVERSAL,
        /** 按键保护期内起动的，等着确认是不是真的在移动。 */
        GUARD,
        /** 可能是一次没跟住的滑行在减速，等着确认是不是新的移动。 */
        LOST_GLIDE,
    }

    /** 丢掉当前基线，等下一次静止时重新测量。 */
    fun recalibrate() {
        restartRequested = true
    }

    /** 喂入一个陀螺仪采样，单位 rad/s。 */
    fun onGyro(x: Float, y: Float, z: Float) {
        gyroX = x
        gyroY = y
        gyroZ = z
        hasGyro = true
    }

    /** 喂入一个加速度计采样，单位 m/s²，含重力。每个采样推进一步，角速度取最近一次的。 */
    fun onAccel(tNs: Long, ax: Float, ay: Float, az: Float) {
        if (!hasGyro) return
        val dt = if (lastT == 0L) 0f else (tNs - lastT) * 1e-9f
        lastT = tNs
        if (restartRequested || dt <= 0f || dt > MAX_GAP_SECONDS) {
            // 第一个采样，或者中间断过流：之前的状态不可信，重新校准
            restartRequested = false
            prevAx = ax
            prevAy = ay
            rawX = ax
            rawY = ay
            rawZ = az
            beginCalibration()
            return
        }
        val rawAlpha = 1f - exp(-dt / RAW_TAU_SECONDS)
        rawX += (ax - rawX) * rawAlpha
        rawY += (ay - rawY) * rawAlpha
        rawZ += (az - rawZ) * rawAlpha

        // 水平方向相邻采样之差的能量。滑动时的摩擦震动会让它明显变大；手的缓慢晃动和传感器偏置都不影响它
        val dax = ax - prevAx
        val day = ay - prevAy
        prevAx = ax
        prevAy = ay
        val diffEnergy = dax * dax + day * day
        val activityAlpha = 1f - exp(-dt / ACTIVITY_TAU_SECONDS)
        vibration += (diffEnergy - vibration) * activityAlpha

        val wx = gyroX - gyroBiasX
        val wy = gyroY - gyroBiasY
        val wz = gyroZ - gyroBiasZ
        gyroEnergy += (wx * wx + wy * wy + wz * wz - gyroEnergy) * activityAlpha

        when (state) {
            State.CALIBRATING -> {
                if (accumulate(dt, params.calibrationSeconds, ax, ay, az, diffEnergy) && adoptWindow(initial = true)) {
                    enterRest()
                }
            }
            State.LIFTED -> {
                val gyroLimit = params.touchdownGyroRms * params.touchdownGyroRms
                if (nearHome() && gyroEnergy < gyroLimit) touchdownTime += dt else touchdownTime = 0f
                if (touchdownTime >= params.touchdownSeconds) {
                    // 回到了原来的桌面姿态：直接沿用那时的基线，马上恢复跟踪
                    baseX = homeX
                    baseY = homeY
                    baseZ = homeZ
                    resetAttitude()
                    restartWindow()
                    enterRest()
                } else if (accumulate(dt, params.settleSeconds, ax, ay, az, diffEnergy) && adoptWindow(initial = false)) {
                    // 换了个地方放（比如另一张桌子）：按新的静止读数重新开始
                    enterRest()
                }
            }
            State.REST, State.MOVING -> track(tNs, dt, ax, ay, az, wx, wy, wz, diffEnergy)
        }
    }

    /**
     * 屏幕按键即将按下或松开，或者震动马达即将响。在把按键事件发给电脑之前调用，
     * 这样被撤销的位移先于点击生效，点击落在手指按下之前光标所在的位置。
     */
    fun onTouch() {
        val now = lastT
        guardUntil = now + (params.touchGuardSeconds * 1e9f).toLong()
        lostUntil = 0L
        if (state != State.MOVING) return
        if (strokeTime < params.touchRollbackSeconds) {
            // 手指敲屏幕的冲击比触摸事件到得早，这一段移动多半就是它引起的：整段撤销，回到静止。
            // 如果其实是真的在推，接下来会重新起动，只是开头这一点位移要过了确认才补上
            rollback(strokeStart)
            enterRest()
        } else if (speed < params.touchConfirmSpeed) {
            // 这一段移动已经到了收尾：就此停下，后面的冲击和震动按静止时的规则处理
            enterRest()
        }
        // 其余情况是边推边按，冲击和震动来回对称，照常积分
    }

    // ---------- 静止窗口 ----------

    private fun beginCalibration() {
        state = State.CALIBRATING
        clearMotion()
        vibration = 0f
        gyroEnergy = 0f
        gyroBiasX = 0f
        gyroBiasY = 0f
        gyroBiasZ = 0f
        guardUntil = 0L
        lostUntil = 0L
        // 可能换了一张桌子：桌面姿态等这次校准重新测
        hasHome = false
        restartWindow()
    }

    private fun restartWindow() {
        windowSum.fill(0.0)
        windowAccelSq = 0.0
        windowGyroSq = 0.0
        windowVibration = 0.0
        windowTime = 0f
        windowCount = 0
    }

    /**
     * 往静止窗口里加一个采样。读数只要偏离窗口起点太多（有人在动它），就清空重来。
     * 返回窗口是否已经攒够 [seconds]。
     */
    private fun accumulate(
        dt: Float, seconds: Float,
        ax: Float, ay: Float, az: Float,
        diffEnergy: Float,
        accelTolerance: Float = params.stillAccelTolerance,
    ): Boolean {
        if (windowCount == 0) {
            windowRef[0] = ax
            windowRef[1] = ay
            windowRef[2] = az
            windowRef[3] = gyroX
            windowRef[4] = gyroY
            windowRef[5] = gyroZ
        }
        val gyroTolerance = params.stillGyroTolerance
        val moved = abs(ax - windowRef[0]) > accelTolerance ||
            abs(ay - windowRef[1]) > accelTolerance ||
            abs(az - windowRef[2]) > accelTolerance ||
            abs(gyroX - windowRef[3]) > gyroTolerance ||
            abs(gyroY - windowRef[4]) > gyroTolerance ||
            abs(gyroZ - windowRef[5]) > gyroTolerance
        if (moved) {
            restartWindow()
            return false
        }
        windowSum[0] += ax.toDouble()
        windowSum[1] += ay.toDouble()
        windowSum[2] += az.toDouble()
        windowSum[3] += gyroX.toDouble()
        windowSum[4] += gyroY.toDouble()
        windowSum[5] += gyroZ.toDouble()
        windowAccelSq += (ax * ax + ay * ay).toDouble()
        windowGyroSq += (gyroX * gyroX + gyroY * gyroY + gyroZ * gyroZ).toDouble()
        windowVibration += diffEnergy.toDouble()
        windowCount++
        windowTime += dt
        return windowTime >= seconds && windowCount >= MIN_WINDOW_SAMPLES
    }

    /**
     * 用攒好的静止窗口更新基线，然后清空窗口。
     * [initial] 为真时是首次校准，直接采用窗口里测到的噪声水平；否则噪声水平只做平滑更新，
     * [adaptNoise] 为假时完全不动噪声水平。
     * 窗口不合格（没放平、角速度抖得像是拿在手里、或者其实在匀速转动）时返回 false。
     */
    private fun adoptWindow(initial: Boolean, adaptNoise: Boolean = true): Boolean {
        val n = windowCount.toDouble()
        val meanAx = windowSum[0] / n
        val meanAy = windowSum[1] / n
        val meanAz = windowSum[2] / n
        val meanGx = windowSum[3] / n
        val meanGy = windowSum[4] / n
        val meanGz = windowSum[5] / n
        // 水平两个轴的平均方差、三个轴合计的角速度方差
        val newAccelVariance = max((windowAccelSq / n - (meanAx * meanAx + meanAy * meanAy)) / 2.0, 0.0).toFloat()
        val gyroVariance =
            max(windowGyroSq / n - (meanGx * meanGx + meanGy * meanGy + meanGz * meanGz), 0.0).toFloat()
        val vibrationMean = (windowVibration / n).toFloat()
        restartWindow()

        val flat = hypot(meanAx, meanAy) <= params.flatLimit && meanAz >= MIN_FLAT_GRAVITY
        if (!flat) {
            notFlat = true
            return false
        }
        notFlat = false
        if (gyroVariance > params.stillGyroRms * params.stillGyroRms) return false
        // 陀螺仪零偏不会突变。平均角速度和已知零偏差得多，说明手机在匀速转动，这段数据不能当静止用
        val biasLimit = if (initial) MAX_INITIAL_GYRO_BIAS else MAX_GYRO_BIAS_STEP
        if (abs(meanGx - gyroBiasX) > biasLimit || abs(meanGy - gyroBiasY) > biasLimit || abs(meanGz - gyroBiasZ) > biasLimit) {
            return false
        }

        baseX = meanAx.toFloat()
        baseY = meanAy.toFloat()
        baseZ = meanAz.toFloat()
        gyroBiasX = meanGx.toFloat()
        gyroBiasY = meanGy.toFloat()
        gyroBiasZ = meanGz.toFloat()
        val newVibrationFloor = max(vibrationMean, MIN_VIBRATION_FLOOR)
        val newGyroFloor = max(gyroVariance, MIN_GYRO_FLOOR)
        if (initial) {
            accelVariance = newAccelVariance
            vibrationFloor = newVibrationFloor
            gyroFloor = newGyroFloor
            vibration = vibrationFloor
            gyroEnergy = gyroFloor
            smoothX = 0f
            smoothY = 0f
        } else if (adaptNoise) {
            // 手搭在手机上时的静止噪声比空放着略大，跟着实际情况慢慢调整
            accelVariance += (newAccelVariance - accelVariance) * FLOOR_ADAPT_RATE
            vibrationFloor += (newVibrationFloor - vibrationFloor) * FLOOR_ADAPT_RATE
            gyroFloor += (newGyroFloor - gyroFloor) * FLOOR_ADAPT_RATE
        }
        // 起动看的是平滑后两个轴合成的幅值，噪声按平滑的带宽折算
        val smoothedNoise = sqrt(accelVariance) * SMOOTHED_NOISE_RATIO * SQRT2
        startThreshold = max(params.startNoiseFactor * smoothedNoise, params.startMin)
        if (adaptNoise) {
            // 移动状态下的窗口可能是匀速滑行，不能当作桌面姿态
            hasHome = true
            homeX = baseX
            homeY = baseY
            homeZ = baseZ
        }
        resetAttitude()
        return true
    }

    /** 此刻确认是放平静止的：以当前姿态作为判断倾斜和离桌的基准。 */
    private fun resetAttitude() {
        tiltX = 0f
        tiltY = 0f
        verticalSpeed = 0f
        height = 0f
    }

    /** 最近几十毫秒的读数和桌面姿态一致。 */
    private fun nearHome(): Boolean = hasHome &&
        abs(rawX - homeX) < params.homeTolerance &&
        abs(rawY - homeY) < params.homeTolerance &&
        abs(rawZ - homeZ) < params.homeZTolerance

    /** 最近几十毫秒的水平加速度，按基线和桌面姿态里更贴近读数的那个算。 */
    private fun residualAccel(): Float {
        val fromBase = hypot(rawX - baseX, rawY - baseY)
        return if (hasHome) minOf(fromBase, hypot(rawX - homeX, rawY - homeY)) else fromBase
    }

    /**
     * 手机应该已经停在桌面上了。陀螺仪推算的基线经过一段剧烈的推动会带上误差，
     * 如果桌面姿态比它更符合眼下的读数，就换成桌面姿态。
     */
    private fun settleBaseline() {
        if (!nearHome()) return
        val homeError = hypot(rawX - homeX, rawY - homeY)
        val baseError = hypot(rawX - baseX, rawY - baseY)
        if (homeError < baseError) {
            baseX = homeX
            baseY = homeY
            baseZ = homeZ
        }
    }

    // ---------- 跟踪 ----------

    private fun track(
        tNs: Long, dt: Float,
        ax: Float, ay: Float, az: Float,
        wx: Float, wy: Float, wz: Float,
        diffEnergy: Float,
    ) {
        // 姿态转了一个小角度 ω·dt，基线在机身坐标系里跟着反向转：b ← b − (ω × b)·dt
        val cx = wy * baseZ - wz * baseY
        val cy = wz * baseX - wx * baseZ
        val cz = wx * baseY - wy * baseX
        baseX -= cx * dt
        baseY -= cy * dt
        baseZ -= cz * dt

        val lx = ax - baseX
        val ly = ay - baseY
        val lz = az - baseZ
        val smoothAlpha = 1f - exp(-dt / SMOOTH_TAU_SECONDS)
        smoothX += (lx - smoothX) * smoothAlpha
        smoothY += (ly - smoothY) * smoothAlpha

        // 桌面限制了手机只能平移和原地转：倾斜角和离桌高度超出按键翘动能达到的范围，就是被拿起来了
        tiltX += wx * dt
        tiltY += wy * dt
        val leak = exp(-dt / HEIGHT_LEAK_SECONDS)
        verticalSpeed = (verticalSpeed + lz * dt) * leak
        height = (height + verticalSpeed * dt) * leak
        if (hypot(tiltX, tiltY) > params.liftTiltAngle || abs(height) > params.liftHeight) {
            enterLifted(tNs)
            return
        }

        // 只要读数稳定了一小段时间，就用它更新基线。移动状态下也做：基线万一偏了，
        // 偏差会被当成持续的加速度，速度估计停不下来，必须靠这一步纠正
        val moving = state == State.MOVING
        val tolerance = if (moving) params.movingStillAccelTolerance else params.stillAccelTolerance
        if (accumulate(dt, params.restWindowSeconds, ax, ay, az, diffEnergy, tolerance)) {
            // 噪声水平只在静止状态下更新：移动状态下读数稳定也可能是在匀速滑行
            adoptWindow(initial = false, adaptNoise = !moving)
        }

        if (moving) moving(tNs, dt, lx, ly, wz) else rest(tNs, dt, lx, ly)
    }

    private fun enterRest() {
        // 已经放行的位移发完；扣着没放行的到此作废
        emitPending(lastT)
        clearMotion()
        state = State.REST
    }

    private fun clearMotion() {
        vx = 0f
        vy = 0f
        pendingX = 0f
        pendingY = 0f
        pendingTime = 0f
        hold = Hold.NONE
        overCount = 0
        quietTime = 0f
        stillTime = 0f
        idleTime = 0f
        decelTime = 0f
        // 清空起动缓冲，免得把这之前的旧采样补进下一次起动
        ringDt.fill(0f)
    }

    private fun rest(tNs: Long, dt: Float, lx: Float, ly: Float) {
        ringX[ringHead] = lx
        ringY[ringHead] = ly
        ringDt[ringHead] = dt
        ringHead = (ringHead + 1) % RING_SIZE

        if (hypot(smoothX, smoothY) > startThreshold) overCount++ else overCount = 0
        if (overCount >= params.startSamples) startStroke(tNs)
    }

    private fun startStroke(tNs: Long) {
        state = State.MOVING
        overCount = 0
        strokeStart = tNs
        strokeTime = 0f
        quietTime = 0f
        stillTime = 0f
        idleTime = 0f
        decelTime = 0f
        // 往回补起动前的加速度：从最新的采样往前走，回到噪声水平或者补够时长就停
        val floor = startThreshold * PRETRIGGER_FLOOR_RATIO
        var sumX = 0f
        var sumY = 0f
        var covered = 0f
        var i = ringHead
        var steps = 0
        while (steps < RING_SIZE && covered < params.preTriggerSeconds) {
            i = (i - 1 + RING_SIZE) % RING_SIZE
            steps++
            val dt = ringDt[i]
            if (dt <= 0f) break
            if (covered > PRETRIGGER_MIN_SECONDS && hypot(ringX[i], ringY[i]) < floor) break
            sumX += ringX[i] * dt
            sumY += ringY[i] * dt
            covered += dt
        }
        vx = sumX
        vy = sumY
        refX = vx
        refY = vy
        peakSpeed = hypot(vx, vy)
        peakAccel = hypot(smoothX, smoothY)
        hold = when {
            // 按键保护期内的起动先扣着，免得把手指的冲击和马达的震动当成移动
            tNs < guardUntil -> Hold.GUARD
            tNs < lostUntil && smoothX * lostX + smoothY * lostY < 0f -> Hold.LOST_GLIDE
            else -> Hold.NONE
        }
        holdPeak = hypot(lostX, lostY)
        lostUntil = 0L
        holdTime = 0f
        heldX = 0f
        heldY = 0f
    }

    private fun moving(tNs: Long, dt: Float, lx: Float, ly: Float, wz: Float) {
        strokeTime += dt

        // 鼠标报告的是自身坐标系里的位移。手机在桌面上转过一个小角度后，已有的速度在新坐标系里也要跟着转
        val yaw = wz * dt
        val rotatedX = vx + yaw * vy
        val rotatedY = vy - yaw * vx
        vx = rotatedX + lx * dt
        vy = rotatedY + ly * dt

        var speed = hypot(vx, vy)
        val drag = params.friction * dt
        if (speed <= drag) {
            vx = 0f
            vy = 0f
            speed = 0f
        } else {
            val k = minOf(speed - drag, params.maxSpeed) / speed
            vx *= k
            vy *= k
            speed *= k
        }

        val accel = hypot(smoothX, smoothY)
        val memory = exp(-dt / params.peakMemorySeconds)
        peakAccel = max(accel, peakAccel * memory)
        val calm = accel < max(startThreshold * params.quietAccelRatio, params.calmPeakFraction * peakAccel)
        if (!calm) {
            // 加速度和速度方向相反是在减速；重新加速则说明这一段还没到收尾
            if (smoothX * vx + smoothY * vy < 0f) decelTime += dt else decelTime = 0f
        }
        peakSpeed = max(speed, peakSpeed * memory)
        if (calm && decelTime >= MIN_DECEL_SECONDS && speed < params.brakeFraction * peakSpeed) {
            // 减速已经结束，剩下的一点速度是积分误差，尽快刹停。基线如果带了误差，
            // 它会被当成持续的加速度，刹不住，所以顺便纠正
            settleBaseline()
            val k = exp(-dt / params.brakeSeconds)
            vx *= k
            vy *= k
            speed *= k
        }

        val gyroLimit = max(gyroFloor * params.quietGyroFactor, params.quietGyroMinRms * params.quietGyroMinRms)
        // 没有摩擦震动、也没在转：手机多半已经停了。这两个信号和基线无关，基线带了误差时
        // calm 会一直不成立，只能靠它们发现手机其实停了，再用桌面姿态把基线纠正过来
        val still = vibration < vibrationFloor * params.quietVibrationFactor && gyroEnergy < gyroLimit
        if (still) settleBaseline()
        if (still && residualAccel() < params.stillAccelLimit) stillTime += dt else stillTime = 0f
        val quiet = calm && still
        if (quiet) quietTime += dt else quietTime = 0f
        if (speed < IDLE_SPEED) idleTime += dt else idleTime = 0f
        if (quietTime >= params.stopQuietSeconds || stillTime >= params.stopStillSeconds ||
            idleTime >= params.idleSeconds
        ) {
            if (hold == Hold.NONE && speed >= params.lostSpeedMin) {
                lostX = vx
                lostY = vy
                lostUntil = tNs + (params.lostMemorySeconds * 1e9f).toLong()
            }
            settleBaseline()
            enterRest()
            return
        }

        // 和几十毫秒前相比速度反了向：可能是真的掉头，也可能是停下时减过了头
        if (hold == Hold.NONE && vx * refX + vy * refY < 0f) {
            hold = Hold.REVERSAL
            holdTime = 0f
            holdPeak = peakSpeed
            heldX = 0f
            heldY = 0f
        }
        val refAlpha = 1f - exp(-dt / REFERENCE_TAU_SECONDS)
        refX += (vx - refX) * refAlpha
        refY += (vy - refY) * refAlpha

        // 传感器的 y 朝屏幕顶部，光标的 y 朝下
        val dx = vx * dt * MM_PER_METRE
        val dy = -vy * dt * MM_PER_METRE
        when (hold) {
            Hold.NONE -> {
                pendingX += dx
                pendingY += dy
            }
            Hold.REVERSAL -> {
                holdTime += dt
                heldX += dx
                heldY += dy
                val confirmSpeed = max(params.holdMinSpeed, params.holdFraction * holdPeak)
                if (speed >= confirmSpeed) {
                    releaseHold(speed)
                } else if (holdTime >= params.holdMaxSeconds) {
                    if (!releaseIfStillMoving(speed)) return
                }
            }
            Hold.LOST_GLIDE -> {
                holdTime += dt
                heldX += dx
                heldY += dy
                if (speed >= max(params.holdMinSpeed, params.lostConfirmRatio * holdPeak)) {
                    releaseHold(speed)
                } else if (holdTime >= params.lostHoldSeconds) {
                    if (!releaseIfStillMoving(speed)) return
                }
            }
            Hold.GUARD -> {
                heldX += dx
                heldY += dy
                if (speed >= params.touchConfirmSpeed) {
                    releaseHold(speed)
                } else if (tNs >= guardUntil) {
                    // 保护期结束仍然没动起来：扣着的那点位移是晃动，丢掉
                    hold = Hold.NONE
                }
            }
        }
        pendingTime += dt
        if (pendingTime >= params.emitSeconds) emitPending(tNs)
    }

    /**
     * 扣着的时间到了上限。还有明显的速度就放行；否则这点位移只是残差，就此停下并返回 false。
     */
    private fun releaseIfStillMoving(speed: Float): Boolean {
        if (speed >= params.holdMinSpeed / 2f) {
            releaseHold(speed)
            return true
        }
        enterRest()
        return false
    }

    /** 确认是真的在移动：把扣着的位移补发出去。 */
    private fun releaseHold(speed: Float) {
        hold = Hold.NONE
        pendingX += heldX
        pendingY += heldY
        peakSpeed = speed
        decelTime = 0f
        refX = vx
        refY = vy
    }

    // ---------- 抬起 ----------

    private fun enterLifted(tNs: Long) {
        // 拿起的过程本身带着晃动，已经漏出去的那一点撤回来
        rollback(tNs - (params.liftRollbackSeconds * 1e9f).toLong())
        clearMotion()
        state = State.LIFTED
        touchdownTime = 0f
        restartWindow()
    }

    // ---------- 输出 ----------

    /** 把攒着的位移发出去，并记进历史，撤销位移时要用。 */
    private fun emitPending(tNs: Long) {
        if (pendingX != 0f || pendingY != 0f) {
            output.move(pendingX, pendingY, pendingTime * 1000f)
            historyT[historyHead] = tNs
            historyX[historyHead] = pendingX
            historyY[historyHead] = pendingY
            historyHead = (historyHead + 1) % HISTORY_SIZE
        }
        pendingX = 0f
        pendingY = 0f
        pendingTime = 0f
    }

    /** 撤销 [sinceNs] 及之后输出的位移，连同还没发出去的。 */
    private fun rollback(sinceNs: Long) {
        var backX = 0f
        var backY = 0f
        for (i in 0 until HISTORY_SIZE) {
            if (historyT[i] >= sinceNs) {
                backX += historyX[i]
                backY += historyY[i]
                historyT[i] = 0L
            }
        }
        pendingX = 0f
        pendingY = 0f
        pendingTime = 0f
        hold = Hold.NONE
        if (backX != 0f || backY != 0f) output.move(-backX, -backY, 0f)
    }

    private companion object {
        const val STANDARD_GRAVITY = 9.80665f
        const val MM_PER_METRE = 1000f
        const val SQRT2 = 1.41421356f

        const val RING_SIZE = 64
        const val HISTORY_SIZE = 32

        /** 采样间隔超过这个值说明传感器断过流。 */
        const val MAX_GAP_SECONDS = 0.05f
        const val ACTIVITY_TAU_SECONDS = 0.01f
        const val SMOOTH_TAU_SECONDS = 0.006f
        /** 480 Hz 采样、6 ms 一阶低通之后，白噪声的标准差大约剩这么多。 */
        const val SMOOTHED_NOISE_RATIO = 0.42f
        const val REFERENCE_TAU_SECONDS = 0.03f
        const val RAW_TAU_SECONDS = 0.03f
        const val HEIGHT_LEAK_SECONDS = 0.25f

        const val MIN_WINDOW_SAMPLES = 40
        const val MIN_FLAT_GRAVITY = 7f
        const val MIN_VIBRATION_FLOOR = 1e-5f
        const val MIN_GYRO_FLOOR = 1e-6f
        const val FLOOR_ADAPT_RATE = 0.3f
        const val MAX_INITIAL_GYRO_BIAS = 0.1f
        const val MAX_GYRO_BIAS_STEP = 0.01f

        const val PRETRIGGER_FLOOR_RATIO = 0.35f
        const val PRETRIGGER_MIN_SECONDS = 0.008f

        const val MIN_DECEL_SECONDS = 0.01f
        const val IDLE_SPEED = 0.001f
    }
}
