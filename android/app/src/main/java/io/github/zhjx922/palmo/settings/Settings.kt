package io.github.zhjx922.palmo.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.zhjx922.palmo.mouse.MouseSkin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

enum class InputMode { TOUCHPAD, MOUSE }

data class AppSettings(
    val mode: InputMode = InputMode.TOUCHPAD,
    /** 指针速度倍率，1 为默认。 */
    val pointerSpeed: Float = 1f,
    val scrollSpeed: Float = 1f,
    /** 内容跟着手指走。 */
    val naturalScroll: Boolean = true,
    val tapToClick: Boolean = true,
    val tapDrag: Boolean = true,
    /** 三指按住滑动 = 拖拽。 */
    val threeFingerDrag: Boolean = true,
    val haptics: Boolean = true,
    /** 左手模式：鼠标模式下左右键对调。 */
    val leftHanded: Boolean = false,
    /** 鼠标模式（桌面推动）的灵敏度倍率。 */
    val deskSensitivity: Float = 1f,
    val mouseSkin: MouseSkin = MouseSkin.DEFAULT,
    /** 蓝牙模式：手机充当蓝牙鼠标。默认关，打开时才申请蓝牙权限。 */
    val bluetoothEnabled: Boolean = false,
    /** 上次通过蓝牙连接的电脑的地址，回到前台时自动去连它。 */
    val bluetoothHost: String? = null,
) {
    companion object {
        val SPEED_RANGE = 0.3f..3f
    }
}

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** 设置项的读写。内存里始终有一份最新值，输入线程读它不需要等磁盘。 */
class SettingsStore(context: Context, private val scope: CoroutineScope) {
    private val store = context.applicationContext.settingsDataStore

    // 文件很小，启动时同步读一次，界面一上来就是上次的模式，不会先闪一下默认值
    private val _settings = MutableStateFlow(runBlocking { fromPreferences(store.data.first()) })
    val settings: StateFlow<AppSettings> = _settings

    fun update(transform: (AppSettings) -> AppSettings) {
        _settings.update(transform)
        // 写的时候取当时的最新值，连续改几次也不会被较早的那次覆盖
        scope.launch { store.edit { write(_settings.value, it) } }
    }

    private fun fromPreferences(p: Preferences): AppSettings {
        val d = AppSettings()
        return AppSettings(
            mode = p[MODE]?.let { name -> InputMode.entries.firstOrNull { it.name == name } } ?: d.mode,
            pointerSpeed = (p[POINTER_SPEED] ?: d.pointerSpeed).coerceIn(AppSettings.SPEED_RANGE),
            scrollSpeed = (p[SCROLL_SPEED] ?: d.scrollSpeed).coerceIn(AppSettings.SPEED_RANGE),
            naturalScroll = p[NATURAL_SCROLL] ?: d.naturalScroll,
            tapToClick = p[TAP_TO_CLICK] ?: d.tapToClick,
            tapDrag = p[TAP_DRAG] ?: d.tapDrag,
            threeFingerDrag = p[THREE_FINGER_DRAG] ?: d.threeFingerDrag,
            haptics = p[HAPTICS] ?: d.haptics,
            leftHanded = p[LEFT_HANDED] ?: d.leftHanded,
            deskSensitivity = (p[DESK_SENSITIVITY] ?: d.deskSensitivity).coerceIn(AppSettings.SPEED_RANGE),
            mouseSkin = MouseSkin.fromName(p[MOUSE_SKIN]),
            bluetoothEnabled = p[BLUETOOTH_ENABLED] ?: d.bluetoothEnabled,
            bluetoothHost = p[BLUETOOTH_HOST],
        )
    }

    private fun write(s: AppSettings, p: MutablePreferences) {
        p[MODE] = s.mode.name
        p[POINTER_SPEED] = s.pointerSpeed
        p[SCROLL_SPEED] = s.scrollSpeed
        p[NATURAL_SCROLL] = s.naturalScroll
        p[TAP_TO_CLICK] = s.tapToClick
        p[TAP_DRAG] = s.tapDrag
        p[THREE_FINGER_DRAG] = s.threeFingerDrag
        p[HAPTICS] = s.haptics
        p[LEFT_HANDED] = s.leftHanded
        p[DESK_SENSITIVITY] = s.deskSensitivity
        p[MOUSE_SKIN] = s.mouseSkin.name
        p[BLUETOOTH_ENABLED] = s.bluetoothEnabled
        if (s.bluetoothHost != null) p[BLUETOOTH_HOST] = s.bluetoothHost else p.remove(BLUETOOTH_HOST)
    }

    private companion object {
        val MODE = stringPreferencesKey("mode")
        val POINTER_SPEED = floatPreferencesKey("pointer_speed")
        val SCROLL_SPEED = floatPreferencesKey("scroll_speed")
        val NATURAL_SCROLL = booleanPreferencesKey("natural_scroll")
        val TAP_TO_CLICK = booleanPreferencesKey("tap_to_click")
        val TAP_DRAG = booleanPreferencesKey("tap_drag")
        val THREE_FINGER_DRAG = booleanPreferencesKey("three_finger_drag")
        val HAPTICS = booleanPreferencesKey("haptics")
        val LEFT_HANDED = booleanPreferencesKey("left_handed")
        val DESK_SENSITIVITY = floatPreferencesKey("desk_sensitivity")
        val MOUSE_SKIN = stringPreferencesKey("mouse_skin")
        val BLUETOOTH_ENABLED = booleanPreferencesKey("bluetooth_enabled")
        val BLUETOOTH_HOST = stringPreferencesKey("bluetooth_host")
    }
}
