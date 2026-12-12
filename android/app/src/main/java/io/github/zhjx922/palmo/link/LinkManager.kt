package io.github.zhjx922.palmo.link

import android.content.Context
import android.os.Build
import android.provider.Settings
import io.github.zhjx922.palmo.core.MotionSource
import io.github.zhjx922.palmo.core.PointerAction
import io.github.zhjx922.palmo.core.PointerSink
import io.github.zhjx922.palmo.settings.AppSettings
import io.github.zhjx922.palmo.touchpad.PointerAcceleration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 界面关心的连接状态。 */
sealed interface LinkState {
    data object Disconnected : LinkState
    data class Usb(val peerName: String) : LinkState
    data class Bluetooth(val peerName: String) : LinkState
}

/**
 * 链路选择：数据线连通时走数据线，否则走蓝牙。
 * 输入层只管往这里发 [PointerAction]，毫米怎么换算成光标位移由这里按当前链路决定。
 */
class LinkManager(
    context: Context,
    scope: CoroutineScope,
    private val settings: StateFlow<AppSettings>,
    /** 蓝牙连上一台电脑时调用，用来记住它，下次自动重连。 */
    onBluetoothHost: (address: String) -> Unit,
) : PointerSink {
    val adb = AdbLink(localName = deviceName(context))
    val bluetooth = BluetoothHidLink(context, onBluetoothHost)

    val state: StateFlow<LinkState> = combine(adb.state, bluetooth.state) { usb, bt ->
        when {
            usb is AdbLink.State.Connected -> LinkState.Usb(usb.peerName)
            bt is BluetoothHidLink.State.Connected -> LinkState.Bluetooth(bt.name)
            else -> LinkState.Disconnected
        }
    }.stateIn(scope, SharingStarted.Eagerly, LinkState.Disconnected)

    // 只在触摸事件所在的主线程上使用
    private val touchpadAcceleration = PointerAcceleration()

    @Volatile
    private var foreground = false

    init {
        // 用户在连接页开关蓝牙模式时立刻生效
        scope.launch {
            settings.map { it.bluetoothEnabled }.distinctUntilChanged().collect { applyBluetooth() }
        }
    }

    fun onForeground() {
        foreground = true
        adb.start()
        applyBluetooth()
    }

    fun onBackground() {
        foreground = false
        adb.stop()
        bluetooth.stop()
    }

    /** 系统只允许前台应用充当蓝牙鼠标，所以蓝牙链路只在前台且用户启用时开着。 */
    private fun applyBluetooth() {
        val s = settings.value
        if (foreground && s.bluetoothEnabled) bluetooth.start(s.bluetoothHost) else bluetooth.stop()
    }

    override fun send(action: PointerAction) {
        when {
            adb.isConnected -> sendOverUsb(action)
            bluetooth.isConnected -> sendOverBluetooth(action)
        }
    }

    /** 数据线模式下 Mac 助手直接设置光标位置，系统不会再做加速，所以灵敏度和加速都在手机端算好。 */
    private fun sendOverUsb(action: PointerAction) {
        val s = settings.value
        when (action) {
            is PointerAction.Move -> {
                val ptPerMm = when (action.source) {
                    MotionSource.TOUCHPAD ->
                        touchpadAcceleration.gain(action.dxMm, action.dyMm, action.dtMs) * s.pointerSpeed
                    MotionSource.DESK -> DESK_PT_PER_MM * s.deskSensitivity
                }
                adb.sendMove(action.dxMm * ptPerMm, action.dyMm * ptPerMm)
            }
            is PointerAction.Button -> adb.sendButton(action.button.code, action.down)
            is PointerAction.Scroll -> {
                val ptPerMm = SCROLL_PT_PER_MM * s.scrollSpeed
                adb.sendScroll(action.dxMm * ptPerMm, action.dyMm * ptPerMm)
            }
            is PointerAction.Wheel -> adb.sendWheel(action.dx, action.dy)
        }
    }

    /**
     * 蓝牙模式下电脑把手机当成一只普通鼠标，指针速度、加速和滚动方向都由 macOS 自己的设置决定，
     * 手机端只把毫米换算成鼠标计数和滚轮格数，不做加速。
     */
    private fun sendOverBluetooth(action: PointerAction) {
        val s = settings.value
        when (action) {
            is PointerAction.Move -> {
                val countsPerMm = BT_COUNTS_PER_MM * when (action.source) {
                    MotionSource.TOUCHPAD -> s.pointerSpeed
                    MotionSource.DESK -> s.deskSensitivity
                }
                bluetooth.sendMove(action.dxMm * countsPerMm, action.dyMm * countsPerMm)
            }
            is PointerAction.Button -> bluetooth.sendButton(action.button.code, action.down)
            is PointerAction.Scroll -> {
                val notchesPerMm = s.scrollSpeed / BT_MM_PER_NOTCH
                // macOS 默认开着「自然滚动」，会把鼠标滚轮的方向反过来：滚轮往前滚，内容往上走。
                // 按这个默认值换算，内容要往下走（dy 为正）就得让滚轮往后滚
                bluetooth.sendScroll(pan = action.dxMm * notchesPerMm, wheel = -action.dyMm * notchesPerMm)
            }
            is PointerAction.Wheel -> bluetooth.sendScroll(pan = action.dx.toFloat(), wheel = -action.dy.toFloat())
        }
    }

    private companion object {
        const val SCROLL_PT_PER_MM = 8f

        /** 蓝牙模式按一只 400 CPI 的普通鼠标来换算：手机或手指走一毫米，报 15.75 个计数。 */
        const val BT_COUNTS_PER_MM = 400f / 25.4f

        /** 蓝牙模式下手指滑多少毫米算滚轮一格，和实体滚轮一格的行程差不多。 */
        const val BT_MM_PER_NOTCH = 4f

        /** 手机在桌面上推 10 厘米，光标走 1200 pt，大致横跨一块笔记本屏幕。 */
        const val DESK_PT_PER_MM = 12f

        /** 握手时报给电脑的名字：优先用系统里设置的设备名。 */
        fun deviceName(context: Context): String {
            val custom = try {
                Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            } catch (e: SecurityException) {
                null
            }
            if (!custom.isNullOrBlank()) return custom
            val model = Build.MODEL.orEmpty()
            val maker = Build.MANUFACTURER.orEmpty()
            return if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model".trim()
        }
    }
}
