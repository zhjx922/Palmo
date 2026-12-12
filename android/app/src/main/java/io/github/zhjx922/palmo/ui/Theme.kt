package io.github.zhjx922.palmo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** 只有深色：这个界面会长时间亮屏，纯黑背景省电也不容易烧屏。 */
private val Colors = darkColorScheme(
    // 冷灰蓝，和深空灰的触控板、各款皮肤都搭
    primary = Color(0xFFA3BCDD),
    onPrimary = Color(0xFF102338),
    background = Color.Black,
    onBackground = Color(0xFFE3E3E3),
    surface = Color(0xFF141414),
    onSurface = Color(0xFFE3E3E3),
    surfaceVariant = Color(0xFF242424),
    onSurfaceVariant = Color(0xFF9AA0A6),
)

@Composable
fun PalmoTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, content = content)
}
