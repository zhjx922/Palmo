package io.github.zhjx922.palmo.mouse

/**
 * 标准鼠标模式的皮肤。颜色都是 ARGB。按键画成"键面 + 侧壁 + 投影"三层，滚轮画成嵌在凹槽里的圆柱。
 *
 * 名字会存进设置，改名要兼容旧值。
 */
enum class MouseSkin(
    val title: String,
    /** 机身：按键以外的整块底色，握持区也是它。 */
    val body: Int,
    /** 浅色皮肤上的文字和图标要用深色。 */
    val light: Boolean,
    /** 键面竖向渐变，上亮下暗。 */
    val keyTop: Int,
    val keyBottom: Int,
    /** 按下时盖在键面上的颜色，透明度按按下的程度算。 */
    val keyPressOverlay: Int,
    /** 侧壁：键面下面露出来的那一圈厚度。 */
    val keySide: Int,
    /** 键面顶边的高光。 */
    val keyHighlight: Int,
    /** 按键投影。 */
    val shadow: Int,
    val label: Int,
    /** 文字下方错开一像素的那道颜色，看上去像刻进去的。 */
    val labelEmboss: Int,
    /** 滚轮凹槽。 */
    val slot: Int,
    /** 滚轮圆柱：两端暗、中间亮。 */
    val wheelDark: Int,
    val wheelLight: Int,
    /** 滚轮上一道道的棱。 */
    val rib: Int,
    /** 强调光：按下时键的边缘和滚轮棱发光。0 表示这款皮肤没有发光效果。 */
    val glowA: Int = 0,
    val glowB: Int = 0,
) {
    OBSIDIAN(
        title = "曜石黑",
        body = 0xFF070708.toInt(),
        light = false,
        keyTop = 0xFF2C2D31.toInt(),
        keyBottom = 0xFF18191C.toInt(),
        keyPressOverlay = 0x59000000,
        keySide = 0xFF3A3B40.toInt(),
        keyHighlight = 0x40FFFFFF,
        shadow = 0xE6000000.toInt(),
        label = 0xFF8C9198.toInt(),
        labelEmboss = 0xCC000000.toInt(),
        slot = 0xFF000000.toInt(),
        wheelDark = 0xFF2E3034.toInt(),
        wheelLight = 0xFFB4B8BE.toInt(),
        rib = 0xFF1A1B1E.toInt(),
    ),
    SILVER(
        title = "银白",
        body = 0xFFD5D8DD.toInt(),
        light = true,
        keyTop = 0xFFFFFFFF.toInt(),
        keyBottom = 0xFFE3E6EA.toInt(),
        keyPressOverlay = 0x24000000,
        keySide = 0xFFAEB3BA.toInt(),
        keyHighlight = 0xFFFFFFFF.toInt(),
        shadow = 0x59000000,
        label = 0xFF8D929A.toInt(),
        labelEmboss = 0xFFFFFFFF.toInt(),
        slot = 0xFF9DA2A9.toInt(),
        wheelDark = 0xFFA9AEB5.toInt(),
        wheelLight = 0xFFF6F7F8.toInt(),
        rib = 0xFF8E939B.toInt(),
    ),
    SPACE_GRAY(
        title = "深空灰",
        body = 0xFF1C1D20.toInt(),
        light = false,
        keyTop = 0xFF4C4E53.toInt(),
        keyBottom = 0xFF35373B.toInt(),
        keyPressOverlay = 0x4D000000,
        keySide = 0xFF222326.toInt(),
        keyHighlight = 0x47FFFFFF,
        shadow = 0xCC000000.toInt(),
        label = 0xFFA6AAB0.toInt(),
        labelEmboss = 0x99000000.toInt(),
        slot = 0xFF0E0F11.toInt(),
        wheelDark = 0xFF232528.toInt(),
        wheelLight = 0xFF73767C.toInt(),
        rib = 0xFF17181A.toInt(),
    ),
    NEON(
        title = "电竞霓虹",
        body = 0xFF040406.toInt(),
        light = false,
        keyTop = 0xFF1D1E25.toInt(),
        keyBottom = 0xFF0F1015.toInt(),
        keyPressOverlay = 0x40000000,
        keySide = 0xFF2A2C36.toInt(),
        keyHighlight = 0x33FFFFFF,
        shadow = 0xE6000000.toInt(),
        label = 0xFF7D8090.toInt(),
        labelEmboss = 0xCC000000.toInt(),
        slot = 0xFF000000.toInt(),
        wheelDark = 0xFF101117.toInt(),
        wheelLight = 0xFF2C2E3A.toInt(),
        rib = 0xFF00E5FF.toInt(),
        glowA = 0xFF00E5FF.toInt(),
        glowB = 0xFFB24DFF.toInt(),
    );

    val glows: Boolean get() = glowA != 0

    companion object {
        val DEFAULT = OBSIDIAN

        /** 读设置里存的名字，不认识（比如以后删掉的皮肤）就用默认的。 */
        fun fromName(name: String?): MouseSkin = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
