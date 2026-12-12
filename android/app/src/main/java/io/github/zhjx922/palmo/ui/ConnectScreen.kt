package io.github.zhjx922.palmo.ui

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.zhjx922.palmo.App
import io.github.zhjx922.palmo.link.BluetoothHidLink
import io.github.zhjx922.palmo.link.LinkState

/** 连接页：两种连接方式各自的状态和操作步骤。 */
@Composable
fun ConnectScreen(app: App, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings by app.settings.settings.collectAsStateWithLifecycle()
    val link by app.links.state.collectAsStateWithLifecycle()
    val bluetooth = app.links.bluetooth
    val bt by bluetooth.state.collectAsStateWithLifecycle()

    var hosts by remember { mutableStateOf(emptyList<BluetoothHidLink.Host>()) }
    var phoneName by remember { mutableStateOf<String?>(null) }
    var permissionDenied by rememberSaveable { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.BLUETOOTH_CONNECT] == true
        permissionDenied = !granted
        if (granted) {
            app.settings.update { it.copy(bluetoothEnabled = true) }
            bluetooth.refresh()
        }
    }
    val systemDialog = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { bluetooth.refresh() }

    fun hasPermission() = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun requestPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissionLauncher.launch(
                arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
            )
        }
    }

    fun launchSystem(intent: Intent) {
        notice = try {
            systemDialog.launch(intent)
            null
        } catch (e: ActivityNotFoundException) {
            "系统没有提供这个界面，请到系统的蓝牙设置里手动操作"
        } catch (e: SecurityException) {
            "缺少蓝牙权限，请先授予「附近的设备」权限"
        }
    }

    // 从系统设置、权限弹窗回来之后重新检查一遍
    LifecycleResumeEffect(bluetooth) {
        if (hasPermission()) permissionDenied = false
        bluetooth.refresh()
        onPauseOrDispose { }
    }
    // 配对成功、连上、断开都会让状态变化，顺便刷新配对列表
    LaunchedEffect(bt) {
        hosts = bluetooth.bondedHosts()
        phoneName = bluetooth.localName()
    }

    SubScreen("连接电脑", onBack) {
        Section("数据线")
        StatusLine(
            connected = link is LinkState.Usb,
            text = (link as? LinkState.Usb)?.let { "已连接 · ${it.peerName}" } ?: "未连接",
        )
        Step(1, "在手机的「开发者选项」里打开「USB 调试」")
        Step(2, "用数据线把手机接到 Mac，手机上弹出「允许 USB 调试吗」时点允许")
        Step(3, "在 Mac 上打开「掌驭」助手（Palmo.app）。第一次运行要在 系统设置 → 隐私与安全性 → 辅助功能 里允许它")
        Note("延迟最低，滚动最顺滑。数据线和蓝牙同时连着的时候走数据线。")

        Section("蓝牙")
        SwitchRow(
            title = "蓝牙模式",
            detail = "手机直接充当一只蓝牙鼠标，Mac 上不用装任何东西。只在这个应用开着的时候有效",
            checked = settings.bluetoothEnabled,
        ) { on ->
            when {
                !on -> app.settings.update { it.copy(bluetoothEnabled = false) }
                hasPermission() -> app.settings.update { it.copy(bluetoothEnabled = true) }
                else -> requestPermission()
            }
        }

        if (permissionDenied && !settings.bluetoothEnabled) {
            Note("没有「附近的设备」权限，蓝牙模式用不了。")
            OutlinedButton(onClick = {
                launchSystem(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                )
            }) { Text("打开应用设置") }
        }

        if (settings.bluetoothEnabled) {
            when (val state = bt) {
                BluetoothHidLink.State.Off, BluetoothHidLink.State.Starting ->
                    StatusLine(connected = false, text = "正在准备…")

                BluetoothHidLink.State.Unsupported ->
                    StatusLine(connected = false, text = "这台手机的系统不支持充当蓝牙鼠标")

                BluetoothHidLink.State.Rejected -> {
                    StatusLine(connected = false, text = "系统没有让本应用充当蓝牙鼠标")
                    Note("多半是别的应用正占着蓝牙键鼠的身份，把它关掉之后再试。")
                    OutlinedButton(onClick = { bluetooth.refresh() }) { Text("重试") }
                }

                BluetoothHidLink.State.NoPermission -> {
                    StatusLine(connected = false, text = "需要「附近的设备」权限")
                    Button(onClick = { requestPermission() }) { Text("授予权限") }
                    if (permissionDenied) {
                        TextButton(onClick = {
                            launchSystem(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", context.packageName, null),
                                )
                            )
                        }) { Text("没有弹出授权窗口？打开应用设置") }
                    }
                }

                BluetoothHidLink.State.BluetoothOff -> {
                    StatusLine(connected = false, text = "手机的蓝牙没有打开")
                    Button(onClick = { launchSystem(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }) { Text("打开蓝牙") }
                }

                BluetoothHidLink.State.Ready -> {
                    StatusLine(connected = false, text = "已就绪，等电脑来连接")
                    ReadyGuide(
                        phoneName = phoneName,
                        hosts = hosts,
                        lastHost = settings.bluetoothHost,
                        onDiscoverable = {
                            launchSystem(
                                Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                                    .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS)
                            )
                        },
                        onConnect = { bluetooth.connect(it.address) },
                    )
                }

                is BluetoothHidLink.State.Connecting ->
                    StatusLine(connected = false, text = "正在连接 ${state.name}…")

                is BluetoothHidLink.State.Connected -> {
                    StatusLine(connected = true, text = "已连接 · ${state.name}")
                    OutlinedButton(onClick = { bluetooth.disconnect() }) { Text("断开") }
                    Note("指针速度、加速和滚动方向跟随 Mac 上「鼠标」的设置；滚动是一格一格的，不如数据线顺滑。")
                }
            }
            notice?.let { Note(it) }
        }
    }
}

@Composable
private fun ReadyGuide(
    phoneName: String?,
    hosts: List<BluetoothHidLink.Host>,
    lastHost: String?,
    onDiscoverable: () -> Unit,
    onConnect: (BluetoothHidLink.Host) -> Unit,
) {
    // 耳机、手表之类的设备连不了鼠标，只列电脑，再加上以前连成功过的那一台
    val computers = hosts.filter { it.isComputer || it.address == lastHost }

    if (computers.isNotEmpty()) {
        Note("已配对的电脑，点「连接」直接连：")
        for (host in computers) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = host.name,
                    color = MaterialTheme.colorScheme.onBackground,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { onConnect(host) }) { Text("连接") }
            }
        }
        Spacer(Modifier.size(8.dp))
        Note("连不上，或者要连一台新的 Mac：")
    } else {
        Note("第一次连接：")
    }

    Step(1, "点下面的按钮，让电脑能搜到这台手机")
    Step(
        2,
        "在 Mac 上打开 系统设置 → 蓝牙，在「附近的设备」里找到" +
            (phoneName?.let { "「$it」" } ?: "这台手机") + "，点「连接」",
    )
    Step(3, "手机和 Mac 上各确认一次配对")
    Spacer(Modifier.size(6.dp))
    Button(onClick = onDiscoverable) { Text("让电脑搜到这台手机") }
    Note(
        "如果这台 Mac 以前就和手机配对过，它可能还记着手机「不是鼠标」。" +
            "先在两边把对方删掉（Mac 上是「忽略此设备」，手机上是「取消配对」），再按上面的步骤重新配对。"
    )
}

@Composable
private fun StatusLine(connected: Boolean, text: String) {
    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (connected) ConnectedGreen else MaterialTheme.colorScheme.onSurfaceVariant)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            color = MaterialTheme.colorScheme.onBackground,
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

@Composable
private fun Step(number: Int, text: String) {
    Row(Modifier.padding(vertical = 4.dp)) {
        Text(
            text = "$number.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.width(22.dp),
        )
        Text(
            text = text,
            color = MaterialTheme.colorScheme.onBackground,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/** 让电脑能搜到手机的时长。两分钟足够在 Mac 上点一下连接。 */
private const val DISCOVERABLE_SECONDS = 120
