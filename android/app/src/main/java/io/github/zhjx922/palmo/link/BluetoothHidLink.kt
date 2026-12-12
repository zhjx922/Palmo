package io.github.zhjx922.palmo.link

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executor

/**
 * 蓝牙链路：让手机向电脑自称是一只蓝牙鼠标（HID 设备），电脑端不需要装任何东西。
 *
 * 系统只允许前台应用保持这个身份，所以 [start] 和 [stop] 要跟着界面的前后台走。
 * 所有蓝牙调用和状态变更都在一个专用线程上串行执行；发送位移的方法可以从任意线程调用。
 */
class BluetoothHidLink(context: Context, private val onHostConnected: (address: String) -> Unit) {
    sealed interface State {
        /** 没有启用，或者应用不在前台。 */
        data object Off : State

        /** 这台手机的系统不支持充当蓝牙鼠标。 */
        data object Unsupported : State

        /** 系统不让登记：多半是别的应用已经占着这个身份。 */
        data object Rejected : State
        data object NoPermission : State
        data object BluetoothOff : State

        /** 正在向系统登记鼠标身份。 */
        data object Starting : State

        /** 已经登记好，等电脑来连。 */
        data object Ready : State
        data class Connecting(val name: String) : State
        data class Connected(val name: String, val address: String) : State
    }

    /** 一台配对过的设备。 */
    data class Host(val name: String, val address: String, val isComputer: Boolean)

    private val appContext = context.applicationContext
    private val adapter: BluetoothAdapter? = appContext.getSystemService(BluetoothManager::class.java)?.adapter

    private val thread = HandlerThread("bt-hid").also { it.start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }

    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state

    // 以下字段只在蓝牙线程上读写
    private var wanted = false
    private var preferredHost: String? = null
    private var proxyRequested = false
    private var hid: BluetoothHidDevice? = null
    private var registered = false
    private var registerFailures = 0
    private var receiverRegistered = false

    @Volatile
    private var host: BluetoothDevice? = null

    val isConnected: Boolean get() = host != null

    private val queue = HidReportQueue()
    private val report = ByteArray(HidReport.SIZE)
    private val scheduleLock = Any()
    private var scheduledAt = HidReportQueue.NEVER

    private val flushRunnable = Runnable { flush() }
    private val retryRunnable = Runnable { if (wanted) bringUp() }

    /** 进入前台且用户启用了蓝牙模式时调用。[lastHost] 是上次连接的电脑，登记好之后会主动去连它。 */
    fun start(lastHost: String?) {
        handler.post {
            if (!wanted) registerFailures = 0
            wanted = true
            preferredHost = lastHost ?: preferredHost
            bringUp()
        }
    }

    /** 退到后台或用户关闭蓝牙模式时调用。 */
    fun stop() {
        handler.post {
            wanted = false
            shutDown()
            _state.value = State.Off
        }
    }

    /** 权限、蓝牙开关变化之后，或者用户点了重试，重新检查一遍。 */
    fun refresh() {
        handler.post {
            if (!wanted) return@post
            registerFailures = 0
            bringUp()
        }
    }

    /** 主动连接一台配对过的电脑。 */
    fun connect(address: String) {
        handler.post {
            val h = hid ?: return@post
            if (!registered) return@post
            guarded {
                val device = adapter?.getRemoteDevice(address) ?: return@guarded
                if (h.connect(device)) _state.value = State.Connecting(nameOf(device))
            }
        }
    }

    fun disconnect() {
        handler.post {
            val h = hid ?: return@post
            val device = host ?: return@post
            guarded { h.disconnect(device) }
        }
    }

    /** 配对过的设备，电脑排在前面。没有权限时返回空列表。 */
    fun bondedHosts(): List<Host> {
        val a = adapter ?: return emptyList()
        if (!hasPermission()) return emptyList()
        return try {
            a.bondedDevices.orEmpty()
                .map { Host(nameOf(it), it.address, it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER) }
                .sortedWith(compareByDescending<Host> { it.isComputer }.thenBy { it.name })
        } catch (e: SecurityException) {
            emptyList()
        }
    }

    /** 这台手机在蓝牙里显示的名字，电脑上搜到的就是它。 */
    fun localName(): String? {
        if (!hasPermission()) return null
        return try {
            adapter?.name
        } catch (e: SecurityException) {
            null
        }
    }

    // ---------- 发送 ----------

    /** 位移，单位是鼠标计数，向右、向下为正。电脑会按自己的指针速度和加速设置处理。 */
    fun sendMove(dxCounts: Float, dyCounts: Float) {
        if (host == null) return
        queue.move(dxCounts, dyCounts)
        schedule()
    }

    fun sendButton(button: Int, down: Boolean) {
        if (host == null) return
        queue.button(HidReport.buttonMask(button), down)
        schedule()
    }

    /** 滚动，单位是滚轮的格数，可以是小数，凑够一格才发。[wheel] 为正是往前滚，[pan] 为正是向右。 */
    fun sendScroll(pan: Float, wheel: Float) {
        if (host == null) return
        queue.scroll(pan, wheel)
        schedule()
    }

    private fun schedule() {
        synchronized(scheduleLock) {
            val at = queue.nextPollMs(SystemClock.uptimeMillis())
            if (at == HidReportQueue.NEVER) return
            // 已经排了更早或同一时刻的唤醒，就不用再排
            if (scheduledAt != HidReportQueue.NEVER && scheduledAt <= at) return
            handler.removeCallbacks(flushRunnable)
            handler.postAtTime(flushRunnable, at)
            scheduledAt = at
        }
    }

    private fun flush() {
        synchronized(scheduleLock) { scheduledAt = HidReportQueue.NEVER }
        val h = hid
        val device = host
        if (h == null || device == null) {
            queue.clear()
            return
        }
        if (queue.poll(SystemClock.uptimeMillis(), report)) {
            guarded { h.sendReport(device, 0, report) }
        }
        schedule()
    }

    // ---------- 登记与连接 ----------

    private fun bringUp() {
        handler.removeCallbacks(retryRunnable)
        val a = adapter
        if (a == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            _state.value = State.Unsupported
            return
        }
        watchAdapterState()
        if (!hasPermission()) {
            _state.value = State.NoPermission
            return
        }
        if (!a.isEnabled) {
            // 蓝牙关掉时系统会收回代理，之前发出去的请求也不会再有回音
            proxyRequested = false
            releaseProxy()
            _state.value = State.BluetoothOff
            return
        }
        val h = hid
        if (h == null) {
            if (proxyRequested) return
            _state.value = State.Starting
            proxyRequested = guarded { a.getProfileProxy(appContext, serviceListener, BluetoothProfile.HID_DEVICE) } == true
            if (!proxyRequested && _state.value == State.Starting) _state.value = State.Unsupported
        } else if (!registered) {
            register(h)
        }
    }

    private val serviceListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            handler.post {
                proxyRequested = false
                val h = proxy as BluetoothHidDevice
                if (!wanted || hid != null) {
                    guarded { adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, h) }
                    return@post
                }
                hid = h
                register(h)
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            handler.post {
                hid = null
                registered = false
                host = null
                queue.clear()
                if (wanted) bringUp()
            }
        }
    }

    private fun register(h: BluetoothHidDevice) {
        _state.value = State.Starting
        val sdp = BluetoothHidDeviceAppSdpSettings(
            "Palmo",
            "Android phone as a mouse and trackpad",
            "Palmo",
            BluetoothHidDevice.SUBCLASS1_MOUSE,
            HidReport.DESCRIPTOR,
        )
        val accepted = guarded { h.registerApp(sdp, null, null, executor, callback) } == true
        if (accepted || _state.value == State.NoPermission) return
        Log.w(TAG, "系统拒绝登记 HID 设备")
        retryOrGiveUp()
    }

    /** 登记被拒可能只是时机不对（系统还没把应用算作前台），隔一会儿再试，几次都不行才放弃。 */
    private fun retryOrGiveUp() {
        registerFailures++
        if (registerFailures < MAX_REGISTER_ATTEMPTS) {
            _state.value = State.Starting
            handler.postDelayed(retryRunnable, RETRY_DELAY_MS)
        } else {
            _state.value = State.Rejected
        }
    }

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, isRegistered: Boolean) {
            registered = isRegistered
            if (!wanted) return
            if (!isRegistered) {
                // 系统把登记收回去了
                host = null
                queue.clear()
                retryOrGiveUp()
                return
            }
            Log.i(TAG, "已登记为蓝牙鼠标")
            registerFailures = 0
            _state.value = State.Ready
            val h = hid ?: return
            guarded {
                // 电脑可能已经先连上来了
                val already = h.connectedDevices.firstOrNull()
                if (already != null) {
                    adopt(already)
                    return@guarded
                }
                // 否则主动去连上次用的那台，它不在附近的话这一步会安静地失败
                val address = preferredHost ?: pluggedDevice?.address ?: return@guarded
                val device = adapter?.getRemoteDevice(address) ?: return@guarded
                if (device.bondState == BluetoothDevice.BOND_BONDED) h.connect(device)
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            if (!wanted) return
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> adopt(device)
                BluetoothProfile.STATE_CONNECTING -> if (host == null) _state.value = State.Connecting(nameOf(device))
                else -> {
                    if (host == null || host == device) {
                        host = null
                        queue.clear()
                        if (registered) _state.value = State.Ready
                    }
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            val h = hid ?: return
            guarded { h.replyReport(device, type, id, HidReport.encode(queue.reportedButtons, 0, 0, 0, 0)) }
        }

        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {
            val h = hid ?: return
            // 鼠标没有可以写的报告，照规范应一声成功
            guarded { h.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS) }
        }

        override fun onVirtualCableUnplug(device: BluetoothDevice) {
            if (host == device) {
                host = null
                queue.clear()
                if (registered && wanted) _state.value = State.Ready
            }
        }
    }

    private fun adopt(device: BluetoothDevice) {
        queue.clear()
        host = device
        preferredHost = device.address
        val name = nameOf(device)
        Log.i(TAG, "蓝牙已连接：$name")
        _state.value = State.Connected(name, device.address)
        onHostConnected(device.address)
    }

    private fun shutDown() {
        handler.removeCallbacks(flushRunnable)
        handler.removeCallbacks(retryRunnable)
        synchronized(scheduleLock) { scheduledAt = HidReportQueue.NEVER }
        if (receiverRegistered) {
            receiverRegistered = false
            try {
                appContext.unregisterReceiver(adapterStateReceiver)
            } catch (e: IllegalArgumentException) {
                // 没登记上就不用注销
            }
        }
        releaseProxy()
    }

    private fun releaseProxy() {
        val h = hid
        hid = null
        registered = false
        host = null
        queue.clear()
        if (h != null) {
            guarded { h.unregisterApp() }
            guarded { adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, h) }
        }
    }

    /** 用户在系统里开关蓝牙时跟着重新检查。 */
    private fun watchAdapterState() {
        if (receiverRegistered) return
        ContextCompat.registerReceiver(
            appContext,
            adapterStateReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true
    }

    private val adapterStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refresh()
        }
    }

    private fun hasPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun nameOf(device: BluetoothDevice): String = try {
        device.name?.takeIf { it.isNotBlank() } ?: device.address
    } catch (e: SecurityException) {
        device.address
    }

    /** 蓝牙接口在权限被收回时会抛异常，统一在这里变成"没有权限"的状态。 */
    private inline fun <T> guarded(block: () -> T): T? = try {
        block()
    } catch (e: SecurityException) {
        Log.w(TAG, "没有蓝牙权限", e)
        _state.value = State.NoPermission
        null
    }

    private companion object {
        const val TAG = "BluetoothHidLink"
        const val RETRY_DELAY_MS = 1000L
        const val MAX_REGISTER_ATTEMPTS = 3
    }
}
