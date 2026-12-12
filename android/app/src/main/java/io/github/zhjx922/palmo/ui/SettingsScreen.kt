package io.github.zhjx922.palmo.ui

import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.zhjx922.palmo.mouse.MouseRenderer
import io.github.zhjx922.palmo.mouse.MouseSkin
import io.github.zhjx922.palmo.settings.AppSettings
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow

@Composable
fun SettingsScreen(
    settings: AppSettings,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
    recording: Boolean,
    recordingCount: Int,
    onRecordingChange: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    SubScreen("设置", onBack) {
        Section("触摸板模式")
        SpeedRow("指针速度", settings.pointerSpeed) { v -> onChange { it.copy(pointerSpeed = v) } }
        SwitchRow(
            title = "轻点点击",
            detail = "单指轻点是左键，双指轻点是右键，三指轻点是中键",
            checked = settings.tapToClick,
        ) { v -> onChange { it.copy(tapToClick = v) } }
        SwitchRow(
            title = "轻点后拖拽",
            detail = "轻点后立刻按住再滑动可以拖拽。开启后单击会晚约 0.2 秒松开",
            checked = settings.tapDrag,
            enabled = settings.tapToClick,
        ) { v -> onChange { it.copy(tapDrag = v) } }
        SwitchRow(
            title = "三指拖移",
            detail = "三指按住滑动等于按住左键拖拽，可以选中文字、拖动窗口。" +
                "手指抬起后 0.3 秒内三指放回，可以接着拖",
            checked = settings.threeFingerDrag,
        ) { v -> onChange { it.copy(threeFingerDrag = v) } }

        Section("标准鼠标模式")
        SpeedRow("灵敏度", settings.deskSensitivity) { v -> onChange { it.copy(deskSensitivity = v) } }
        SwitchRow(
            title = "左手模式",
            detail = "左键和右键对调",
            checked = settings.leftHanded,
        ) { v -> onChange { it.copy(leftHanded = v) } }

        Section("外观")
        Text(
            text = "鼠标皮肤",
            color = MaterialTheme.colorScheme.onBackground,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 8.dp, bottom = 12.dp),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (skin in MouseSkin.entries) {
                SkinCard(skin, selected = skin == settings.mouseSkin, modifier = Modifier.weight(1f)) {
                    onChange { it.copy(mouseSkin = skin) }
                }
            }
        }

        Section("滚动")
        SpeedRow("滚动速度", settings.scrollSpeed) { v -> onChange { it.copy(scrollSpeed = v) } }
        SwitchRow(
            title = "自然滚动",
            detail = "内容跟着手指的方向走，和 Mac 触控板默认一致。" +
                "蓝牙模式下 Mac 自己的「自然滚动」设置也会起作用，方向反了就改这里",
            checked = settings.naturalScroll,
        ) { v -> onChange { it.copy(naturalScroll = v) } }

        Section("通用")
        SwitchRow(
            title = "震动反馈",
            detail = "点击、三指拖移和滚轮过格时震一下",
            checked = settings.haptics,
        ) { v -> onChange { it.copy(haptics = v) } }

        Section("调试")
        SwitchRow(
            title = "录制传感器数据",
            detail = "打开后，标准鼠标模式每次运行都把加速度计和陀螺仪的原始数据存成一个文件，" +
                "用来调位移算法。已有 $recordingCount 个文件，在 Android/data/io.github.zhjx922.palmo/files/recordings",
            checked = recording,
            onChange = onRecordingChange,
        )
    }
}

/** 皮肤缩略图：用鼠标模式真正的画法缩小画一遍，左键画成按下的样子，看得出立体感和按下的效果。 */
@Composable
private fun SkinCard(skin: MouseSkin, selected: Boolean, modifier: Modifier = Modifier, onSelect: () -> Unit) {
    val density = LocalDensity.current
    val renderer = remember(skin, density) {
        MouseRenderer(dp = density.density * 0.45f, labelSizePx = with(density) { 8.sp.toPx() }).also { it.skin = skin }
    }
    val left = remember { RectF() }
    val wheel = remember { RectF() }
    val right = remember { RectF() }
    val shape = RoundedCornerShape(14.dp)
    Column(modifier.clickable(onClick = onSelect), horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f)
                .clip(shape)
                .border(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) MaterialTheme.colorScheme.primary else Color(0xFF2E3034),
                    shape = shape,
                )
        ) {
            val margin = 6.dp.toPx()
            val gap = 3.dp.toPx()
            val keysBottom = size.height * 0.68f
            val wheelWidth = size.width * 0.22f
            val wheelLeft = (size.width - wheelWidth) / 2f
            left.set(margin, margin, wheelLeft - gap, keysBottom)
            wheel.set(wheelLeft, margin, wheelLeft + wheelWidth, keysBottom)
            right.set(wheelLeft + wheelWidth + gap, margin, size.width - margin, keysBottom)
            renderer.layout(left, wheel, right, 4.dp.toPx())
            drawIntoCanvas {
                renderer.draw(it.nativeCanvas, size.width, size.height, 1f, 0f, 0f, 0f, 1f, "", "")
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = skin.title,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/**
 * 倍率滑块。滑块位置按对数映射，1 倍正好在正中间，往两头分别是 1/3 倍和 3 倍。
 * 拖动过程中只改本地状态，松手才保存。
 */
@Composable
private fun SpeedRow(title: String, value: Float, onCommit: (Float) -> Unit) {
    var position by remember(value) { mutableFloatStateOf(speedToPosition(value)) }
    Column(Modifier.padding(vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onBackground,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = String.format(Locale.ROOT, "%.1f×", positionToSpeed(position)),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Slider(
            value = position,
            onValueChange = { position = it },
            onValueChangeFinished = { onCommit(positionToSpeed(position)) },
            valueRange = -1f..1f,
        )
    }
}

private const val SPEED_SPAN = 3f

private fun positionToSpeed(position: Float): Float =
    SPEED_SPAN.pow(position).coerceIn(AppSettings.SPEED_RANGE)

private fun speedToPosition(speed: Float): Float =
    (ln(speed.coerceIn(AppSettings.SPEED_RANGE)) / ln(SPEED_SPAN)).coerceIn(-1f, 1f)
