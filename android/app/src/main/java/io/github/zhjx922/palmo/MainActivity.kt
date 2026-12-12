package io.github.zhjx922.palmo

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.zhjx922.palmo.mouse.MouseSkin
import io.github.zhjx922.palmo.settings.InputMode
import io.github.zhjx922.palmo.ui.MainScreen
import io.github.zhjx922.palmo.ui.PalmoTheme

class MainActivity : ComponentActivity() {
    private val app get() = application as App

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        handleDebugCommand(intent)
        setContent {
            PalmoTheme { MainScreen(app) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDebugCommand(intent)
    }

    override fun onStart() {
        super.onStart()
        app.links.onForeground()
    }

    override fun onStop() {
        app.links.onBackground()
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    /** 全屏沉浸：整块屏幕都留给触摸面，从边缘滑入才临时显示系统栏。 */
    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    /**
     * 调试版专用：用 adb 切换模式、开关录制和蓝牙模式，方便在电脑上自动化测试。例如
     * `adb shell am start -n io.github.zhjx922.palmo/.MainActivity --es cmd record_on`。
     * 正式版忽略这些参数。
     */
    private fun handleDebugCommand(intent: Intent?) {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        when (intent?.getStringExtra("cmd")) {
            "mode_mouse" -> app.settings.update { it.copy(mode = InputMode.MOUSE) }
            "mode_touchpad" -> app.settings.update { it.copy(mode = InputMode.TOUCHPAD) }
            "record_on" -> app.deskMouse.setRecordingEnabled(true)
            "record_off" -> app.deskMouse.setRecordingEnabled(false)
            "bt_on" -> app.settings.update { it.copy(bluetoothEnabled = true) }
            "bt_off" -> app.settings.update { it.copy(bluetoothEnabled = false) }
            // skin_OBSIDIAN、skin_SILVER、skin_SPACE_GRAY、skin_NEON
            else -> intent?.getStringExtra("cmd")?.removePrefix("skin_")?.let { name ->
                MouseSkin.entries.firstOrNull { it.name == name }?.let { skin ->
                    app.settings.update { it.copy(mouseSkin = skin) }
                }
            }
        }
    }
}
