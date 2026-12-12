package io.github.zhjx922.palmo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.zhjx922.palmo.App
import io.github.zhjx922.palmo.link.LinkState
import io.github.zhjx922.palmo.mouse.DeskMouse
import io.github.zhjx922.palmo.mouse.MouseButtonSettings
import io.github.zhjx922.palmo.mouse.MouseModeView
import io.github.zhjx922.palmo.mouse.MouseSkin
import io.github.zhjx922.palmo.settings.AppSettings
import io.github.zhjx922.palmo.settings.InputMode
import io.github.zhjx922.palmo.touchpad.TouchpadSettings
import io.github.zhjx922.palmo.touchpad.TouchpadSkin
import io.github.zhjx922.palmo.touchpad.TouchpadView

@Composable
fun MainScreen(app: App) {
    val settings by app.settings.settings.collectAsStateWithLifecycle()
    val link by app.links.state.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(Page.MAIN) }

    when (page) {
        Page.SETTINGS -> {
            val recording by app.deskMouse.recordingEnabled.collectAsStateWithLifecycle()
            BackHandler { page = Page.MAIN }
            SettingsScreen(
                settings = settings,
                onChange = app.settings::update,
                recording = recording,
                recordingCount = remember(recording) { app.deskMouse.recordingCount() },
                onRecordingChange = app.deskMouse::setRecordingEnabled,
                onBack = { page = Page.MAIN },
            )
        }

        Page.CONNECT -> {
            BackHandler { page = Page.MAIN }
            ConnectScreen(app, onBack = { page = Page.MAIN })
        }

        Page.MAIN -> {
            val colors = barColors(settings.mode, settings.mouseSkin)
            val background by animateColorAsState(colors.background, tween(200), label = "bar")
            Column(
                Modifier
                    .fillMaxSize()
                    .background(background)
            ) {
                TopBar(
                    link = link,
                    colors = colors,
                    mode = settings.mode,
                    onModeChange = { mode -> app.settings.update { it.copy(mode = mode) } },
                    onOpenConnect = { page = Page.CONNECT },
                    onOpenSettings = { page = Page.SETTINGS },
                )
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    when (settings.mode) {
                        InputMode.TOUCHPAD -> TouchpadSurface(app, settings, link)
                        InputMode.MOUSE -> MouseSurface(app, settings, link, colors)
                    }
                }
            }
        }
    }
}

private enum class Page { MAIN, SETTINGS, CONNECT }

/** 主界面的配色跟着当前的触摸面走：触摸板是深空灰机身，鼠标模式跟皮肤的机身颜色。 */
private data class BarColors(
    val background: Color,
    val content: Color,
    val dim: Color,
    val track: Color,
    val thumb: Color,
    val thumbContent: Color,
)

private fun barColors(mode: InputMode, skin: MouseSkin): BarColors = when {
    mode == InputMode.TOUCHPAD -> BarColors(
        background = Color(TouchpadSkin.BODY),
        content = Color(0xFFE3E3E3),
        dim = Color(0xFF9AA0A6),
        track = Color(0xFF232427),
        thumb = Color(0xFF4A4C52),
        thumbContent = Color.White,
    )
    skin.light -> BarColors(
        background = Color(skin.body),
        content = Color(0xFF26282C),
        dim = Color(0xFF5F6368),
        track = Color(0x1F000000),
        thumb = Color.White,
        thumbContent = Color(0xFF26282C),
    )
    else -> BarColors(
        background = Color(skin.body),
        content = Color(0xFFE3E3E3),
        dim = Color(0xFF9AA0A6),
        track = Color(0x1FFFFFFF),
        thumb = if (skin.glows) Color(skin.glowA).copy(alpha = 0.85f) else Color(0x40FFFFFF),
        thumbContent = if (skin.glows) Color.Black else Color.White,
    )
}

@Composable
private fun TopBar(
    link: LinkState,
    colors: BarColors,
    mode: InputMode,
    onModeChange: (InputMode) -> Unit,
    onOpenConnect: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Top))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusChip(link, colors, onActivate = onOpenConnect, modifier = Modifier.weight(1f))
        ModeSwitch(mode, colors, onModeChange)
        Spacer(Modifier.width(10.dp))
        GearButton(colors, onOpenSettings)
    }
}

/** iOS 风格的分段切换：选中的那一格是一块会滑动的亮色滑块。 */
@Composable
private fun ModeSwitch(mode: InputMode, colors: BarColors, onModeChange: (InputMode) -> Unit) {
    val segment = 76.dp
    // 外框四周留 3dp，里面两格各占一半
    val half = segment - 3.dp
    val thumbOffset by animateDpAsState(
        if (mode == InputMode.MOUSE) half else 0.dp,
        tween(200),
        label = "thumb",
    )
    Box(
        Modifier
            .width(segment * 2)
            .height(38.dp)
            .clip(RoundedCornerShape(50))
            .background(colors.track)
            .padding(3.dp),
    ) {
        Box(
            Modifier
                .offset(x = thumbOffset)
                .width(half)
                .fillMaxHeight()
                .clip(RoundedCornerShape(50))
                .background(colors.thumb),
        )
        Row(Modifier.fillMaxSize()) {
            for ((value, title) in listOf(InputMode.TOUCHPAD to "触摸板", InputMode.MOUSE to "鼠标")) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(50))
                        .activate { onModeChange(value) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = title,
                        color = if (mode == value) colors.thumbContent else colors.dim,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

/** 设置入口：一个画出来的齿轮，不为一个图标引入图标库。 */
@Composable
private fun GearButton(colors: BarColors, onActivate: () -> Unit) {
    Box(
        Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(colors.track)
            .activate(onActivate)
            .semantics { contentDescription = "设置" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            Modifier
                .size(20.dp)
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        ) {
            val radius = size.minDimension / 2f
            val tooth = Size(radius * 0.42f, radius * 0.5f)
            repeat(8) { i ->
                rotate(i * 45f) {
                    drawRoundRect(
                        color = colors.content,
                        topLeft = Offset(center.x - tooth.width / 2f, center.y - radius),
                        size = tooth,
                        cornerRadius = CornerRadius(tooth.width * 0.25f),
                    )
                }
            }
            drawCircle(colors.content, radius * 0.74f)
            drawCircle(Color.Black, radius * 0.3f, blendMode = BlendMode.Clear)
        }
    }
}

/** 连接状态，点一下打开连接页。 */
@Composable
private fun StatusChip(link: LinkState, colors: BarColors, onActivate: () -> Unit, modifier: Modifier = Modifier) {
    val connected = link !is LinkState.Disconnected
    // 外层占满剩余宽度，可点的范围只有文字那一小块，免得空白处也算数
    Box(modifier) {
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .activate(onActivate)
                .padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (connected) ConnectedGreen else colors.dim)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = when (link) {
                    LinkState.Disconnected -> "未连接"
                    is LinkState.Usb -> "数据线 · ${link.peerName}"
                    is LinkState.Bluetooth -> "蓝牙 · ${link.peerName}"
                } + " ›",
                color = if (connected) colors.content else colors.dim,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 轻点触发。用 detectTapGestures 而不是 clickable：手指按下后稍微滑一点也算点击，
 * 也没有水波纹（纯黑界面上水波纹很扎眼）。
 */
@Composable
private fun Modifier.activate(onActivate: () -> Unit): Modifier {
    val activate by rememberUpdatedState(onActivate)
    return this
        .pointerInput(Unit) {
            detectTapGestures(onTap = { activate() })
        }
        .semantics(mergeDescendants = true) {
            role = Role.Button
            onClick {
                activate()
                true
            }
        }
}

@Composable
private fun TouchpadSurface(app: App, settings: AppSettings, link: LinkState) {
    Box(Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context -> TouchpadView(context, app.links, app.haptics) },
            update = { view ->
                view.touchpadSettings = TouchpadSettings(
                    tapToClick = settings.tapToClick,
                    tapDrag = settings.tapDrag,
                    naturalScroll = settings.naturalScroll,
                    threeFingerDrag = settings.threeFingerDrag,
                )
            },
        )
        // 下面这些文字只是提示，没有触摸处理，手指落在上面照样算触摸板
        if (link is LinkState.Disconnected) {
            Text(
                text = "还没有连上电脑\n\n点左上角的「未连接」查看连接方法",
                color = Color(0xFFB4B8BE),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 40.dp),
            )
        }
        Text(
            text = if (settings.threeFingerDrag) {
                "单指移动 · 轻点单击 · 双指滚动 · 三指拖移"
            } else {
                "单指移动 · 轻点单击 · 双指滚动 · 双指轻点右键"
            },
            color = Color(0x80B4B8BE),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 30.dp),
        )
    }
}

@Composable
private fun MouseSurface(app: App, settings: AppSettings, link: LinkState, colors: BarColors) {
    val desk = app.deskMouse
    val status by desk.status.collectAsStateWithLifecycle()
    val recording by desk.recordingEnabled.collectAsStateWithLifecycle()
    // 传感器只在这个界面可见时开着，退到后台或切走就关
    LifecycleStartEffect(desk) {
        desk.start()
        onStopOrDispose { desk.stop() }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context -> MouseModeView(context, app.links, app.haptics, desk) },
            update = { view ->
                view.skin = settings.mouseSkin
                view.buttonSettings = MouseButtonSettings(
                    leftHanded = settings.leftHanded,
                    naturalScroll = settings.naturalScroll,
                )
            },
        )
        // 握持区里的提示文字没有触摸处理，手掌压在上面不会触发任何东西
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(1f - MouseModeView.KEYS_HEIGHT_FRACTION)
                .padding(horizontal = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val (text, strong) = when {
                status == DeskMouse.Status.UNSUPPORTED -> "这台手机缺少加速度计或陀螺仪，用不了标准鼠标模式" to true
                link is LinkState.Disconnected -> "还没有连上电脑\n\n点左上角的「未连接」查看连接方法" to true
                status == DeskMouse.Status.NOT_FLAT -> "请把手机平放在桌面上" to true
                status == DeskMouse.Status.CALIBRATING -> "平放在桌面上，稍等片刻…" to true
                status == DeskMouse.Status.LIFTED -> "已抬起，放回桌面后继续" to true
                else -> "像鼠标一样在桌面上推动手机\n手掌搭在这里，食指和中指按上面的键" to false
            }
            Text(
                text = text,
                color = colors.dim.copy(alpha = if (strong) 1f else 0.7f),
                style = if (strong) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
            )
            if (recording) {
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "● 正在录制传感器数据",
                    color = RecordingRed,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

private val RecordingRed = Color(0xFFF28B82)
