package com.heybox.checkin.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 视觉方向：Native。
 *
 * 暖白画布 + 顶部薄雾与一团琥珀柔光，内容落在浮空的磨砂玻璃面板上；
 * 系统字体，超大中等字重数字配灰色小单位，全屏只留一种柔琥珀色。
 * 琥珀只做小面积点色（选中页签、当前行、进度、now 点、主按钮），不上正文与大数字。
 */
data class Palette(
    val canvas: Color,
    /** 分段轨道、开关关闭态、进度轨道、浅色底块。 */
    val well: Color,
    val hairline: Color,
    val ink: Color,
    /** 次级文字：副标题、行值、说明。 */
    val ink2: Color,
    /** 第三级：装饰性弱化、分隔；不用于正文（对比度不足 4.5:1）。 */
    val ink3: Color,
    /** 柔琥珀填充：进度、选中块、图表与琥珀光。 */
    val tint: Color,
    /** 文字型琥珀：操作文字、链接、选中页签（浅色 #8F5C12 / 深色 #E9B45C，均 ≥4.5:1）。 */
    val accentText: Color,
    /** glow 主按钮上的文字（浅色 #111113 / 深色 #0B0B0D）。 */
    val onGlow: Color,
    /** 分段 / 筛选选中胶囊的实色（浅色白 / 深色 #48484C）。 */
    val selected: Color,
    /** 琥珀光：径向柔光、主按钮填充、选中页签。 */
    val glow: Color,
    /** 顶部薄雾。 */
    val mist: Color,
    /** 面板玻璃直通色（浅色白 72%，深色 44,44,48 60%）。 */
    val glass: Color,
    /** 更清透的一档玻璃（浅色白 50%，深色 40%）。 */
    val glassClear: Color,
    /** 玻璃上沿高光（浅色纯白，深色白 18%）。 */
    val rim: Color,
    val error: Color,
    val success: Color,
    val isDark: Boolean = false,
)

val DarkPalette = Palette(
    canvas = Color(0xFF0B0B0D),
    well = Color(0xFF2A2A2E),
    hairline = Color(0xFF303034),
    ink = Color(0xFFF5F5F7),
    ink2 = Color(0xFF98989F),
    ink3 = Color(0xFF4A4A50),
    tint = Color(0xFFE9B45C),
    accentText = Color(0xFFE9B45C),
    onGlow = Color(0xFF0B0B0D),
    selected = Color(0xFF48484C),
    glow = Color(0xFFF3CB84),
    mist = Color(0xFF141A20),
    glass = Color(0x992C2C30),
    glassClear = Color(0x662C2C30),
    rim = Color(0x2EFFFFFF),
    error = Color(0xFFE96C55),
    success = Color(0xFF5FA878),
    isDark = true,
)

val LightPalette = Palette(
    canvas = Color(0xFFF6F6F4),
    well = Color(0xFFECECE9),
    hairline = Color(0xFFDCDCD8),
    ink = Color(0xFF111113),
    ink2 = Color(0xFF626267),
    ink3 = Color(0xFFB4B4B9),
    tint = Color(0xFFB4791F),
    accentText = Color(0xFF8F5C12),
    onGlow = Color(0xFF111113),
    selected = Color(0xFFFFFFFF),
    glow = Color(0xFFF2C97A),
    mist = Color(0xFFDCE5EB),
    glass = Color(0xB8FFFFFF),
    glassClear = Color(0x80FFFFFF),
    rim = Color(0xFFFFFFFF),
    error = Color(0xFFBB4029),
    success = Color(0xFF3F7D58),
)

private val LocalPalette = staticCompositionLocalOf { DarkPalette }

/** 取当前主题的颜色。 */
object Ink {
    val canvas: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.canvas
    val well: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.well
    val hairline: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.hairline
    val ink: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.ink
    val ink2: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.ink2
    val ink3: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.ink3
    val tint: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.tint
    val accentText: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.accentText
    val onGlow: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.onGlow
    val selected: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.selected
    val glow: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.glow
    val mist: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.mist
    val glass: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.glass
    val glassClear: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.glassClear
    val rim: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.rim
    val error: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.error
    val success: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.success
    val isDark: Boolean @Composable @ReadOnlyComposable get() = LocalPalette.current.isDark

    /* ---- 迁移期别名：旧调用点全部迁到 Native 命名后删掉 ---- */

    /** 不透明的实面色（输入框 / 需要实底的旧组件用）。 */
    val surface: Color @Composable @ReadOnlyComposable get() = if (isDark) Color(0xFF2C2C30) else Color(0xFFFFFFFF)
    val raised: Color @Composable @ReadOnlyComposable get() = well
    val line: Color @Composable @ReadOnlyComposable get() = hairline
    val muted: Color @Composable @ReadOnlyComposable get() = ink2
    val faint: Color @Composable @ReadOnlyComposable get() = ink3
    val accent: Color @Composable @ReadOnlyComposable get() = tint
    val onAccent: Color @Composable @ReadOnlyComposable get() = onGlow
    val onInk: Color @Composable @ReadOnlyComposable get() = canvas
    val onSuccess: Color @Composable @ReadOnlyComposable get() = if (isDark) canvas else Color.White
    val track: Color @Composable @ReadOnlyComposable get() = well
    val cardTop: Color @Composable @ReadOnlyComposable get() = surface
    val cardBottom: Color @Composable @ReadOnlyComposable get() = surface
}

private const val Tabular = "tnum"

/**
 * Native 排版层级：系统字体唯一，数字按用途分等宽 / 比例。
 *
 * 36sp 以上的大数字用比例数字（系统字体本身对数字处理一致），
 * 行值、stamp、图表值用 `tnum` 对齐。
 */
object AppType {
    /** Hero 大数字：96 / 500 / -2.4pt，行高 1.05。 */
    val heroNumber = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 96.sp, lineHeight = 101.sp, letterSpacing = (-2.4).sp,
    )

    /** Hero 单位：38 / 500，与基线对齐。 */
    val heroUnit = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 38.sp, lineHeight = 40.sp,
    )

    /** 面板大数字：64 / 500 / -1.6pt（单位 26）。 */
    val panelNumber = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 64.sp, lineHeight = 68.sp, letterSpacing = (-1.6).sp,
    )

    val panelUnit = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 26.sp, lineHeight = 30.sp,
    )

    /** 小统计数字：36 / 500 / -0.9pt（单位 17）。 */
    val tileNumber = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 36.sp, lineHeight = 38.sp, letterSpacing = (-0.9).sp,
    )

    val tileUnit = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 17.sp, lineHeight = 20.sp,
    )

    /** 页面大标题：34 / 700 / 0。 */
    val pageTitle = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 34.sp, lineHeight = 38.sp,
    )

    /** 关键词：26 / 600 / -0.4pt。 */
    val keyWord = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp, lineHeight = 31.sp, letterSpacing = (-0.4).sp,
    )

    /** 陈述句：20 / 600。 */
    val statement = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp, lineHeight = 26.sp,
    )

    /** 屏幕眉题：17 / 600 ink-2。 */
    val eyebrow = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp, lineHeight = 22.sp,
    )

    /** 列表行标题：17 / 400（当前行 600）。 */
    val rowTitle = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 17.sp, lineHeight = 22.sp,
    )

    /** 列表行右侧值：17 / 400，等宽数字。 */
    val rowValue = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 17.sp, lineHeight = 22.sp, fontFeatureSettings = Tabular,
    )

    /** 列表行副标题：15 / 400 ink-2。 */
    val rowSub = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 20.sp,
    )

    /** 分组标签：15 / 600 ink-2。 */
    val sectionLabel = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp, lineHeight = 20.sp,
    )

    /** 说明文：15 / 400 ink-2。 */
    val note = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 20.sp,
    )

    /** 正文：17 / 400。 */
    val body = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 17.sp, lineHeight = 24.sp,
    )

    /** 小注：12 / 400。 */
    val caption = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp, lineHeight = 16.sp,
    )

    /** 旧名兼容：现在等同于分组标签 15/600。 */
    val overline = sectionLabel

    /** 按钮与文字操作：17 / 600。 */
    val button = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp, lineHeight = 22.sp,
    )

    /** stamp 标签：13 / 400 ink-2。 */
    val stampLabel = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp, lineHeight = 16.sp,
    )

    /** stamp 数值：17 / 600 等宽。 */
    val stampValue = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp, lineHeight = 22.sp, fontFeatureSettings = Tabular,
    )

    /** 图表标注：13 / 600。 */
    val chartCallout = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp, lineHeight = 16.sp,
    )

    /** 图表轴：12 / 400 ink-2。 */
    val axis = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp, lineHeight = 16.sp, fontFeatureSettings = Tabular,
    )

    /** 页签文字：10 / 600。 */
    val tabLabel = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.sp, lineHeight = 12.sp,
    )

    /** toolbar 胶囊文字：16 / 600。 */
    val toolbarPill = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp, lineHeight = 20.sp,
    )

    /** 搜索占位：17 / 400。 */
    val searchPlaceholder = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 17.sp, lineHeight = 22.sp,
    )

    /** 旧名兼容：详情页账号名用 34/700。 */
    val detailName = pageTitle

    /** 旧名兼容：详情页大数字用 96/500。 */
    val detailNumber = heroNumber
}

private val HeyboxTypography = Typography(
    displayLarge = AppType.pageTitle,
    displayMedium = AppType.keyWord,
    displaySmall = AppType.keyWord,
    headlineLarge = AppType.statement,
    headlineMedium = AppType.statement,
    headlineSmall = AppType.eyebrow,
    titleLarge = AppType.statement,
    titleMedium = AppType.rowTitle,
    titleSmall = AppType.sectionLabel,
    bodyLarge = AppType.body,
    bodyMedium = AppType.rowSub,
    bodySmall = AppType.caption,
    labelLarge = AppType.button,
    labelMedium = AppType.rowSub,
    labelSmall = AppType.caption,
)

/** 统计数字：Native 小统计数字 36/500。 */
val NumberStyle = AppType.tileNumber

val NumberSmall = AppType.rowValue

val NumberTiny = AppType.stampLabel.copy(fontFeatureSettings = Tabular)

/** Native 圆角刻度：ribbon 8 / tile 24 / panel 26 / hero 28 / 胶囊 999。 */
object AppRadius {
    val Ribbon = 8.dp
    val Tile = 24.dp
    val Panel = 26.dp
    val Hero = 28.dp
    val Pill = 999.dp

    /* 迁移期别名 */
    val Card = Panel
    val Inset = Panel
    val Control = Tile
}

/** Native 间距：页面 20 / 列表 16，面板内边距 18，行高 54 / 双行 66。 */
object AppSpace {
    val PageHero = 20.dp
    val PageList = 16.dp
    val PanelGap = 14.dp
    val PanelPad = 18.dp
    val Row = 54.dp
    val RowTwo = 66.dp
}

private val HeyboxShapes = Shapes(
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(AppRadius.Hero),
    large = androidx.compose.foundation.shape.RoundedCornerShape(AppRadius.Panel),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(AppRadius.Tile),
    small = androidx.compose.foundation.shape.RoundedCornerShape(AppRadius.Tile),
)

private fun schemeOf(p: Palette, dark: Boolean) = if (dark) {
    darkColorScheme(
        primary = p.tint,
        onPrimary = p.onGlow,
        secondary = p.tint,
        onSecondary = p.onGlow,
        background = p.canvas,
        onBackground = p.ink,
        surface = p.well,
        onSurface = p.ink,
        surfaceVariant = p.well,
        onSurfaceVariant = p.ink2,
        outline = p.hairline,
        error = p.error,
    )
} else {
    lightColorScheme(
        primary = p.tint,
        onPrimary = p.onGlow,
        secondary = p.tint,
        onSecondary = p.onGlow,
        background = p.canvas,
        onBackground = p.ink,
        surface = p.well,
        onSurface = p.ink,
        surfaceVariant = p.well,
        onSurfaceVariant = p.ink2,
        outline = p.hairline,
        error = p.error,
    )
}

@Composable
fun HeyboxTheme(darkTheme: Boolean, content: @Composable () -> Unit) {
    val palette = if (darkTheme) DarkPalette else LightPalette
    androidx.compose.runtime.CompositionLocalProvider(LocalPalette provides palette) {
        ProvideGlass(darkTheme) {
            MaterialTheme(
                colorScheme = schemeOf(palette, darkTheme),
                typography = HeyboxTypography,
                shapes = HeyboxShapes,
                content = content,
            )
        }
    }
}
