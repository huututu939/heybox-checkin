package com.heybox.checkin.ui.theme

import android.os.Build
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import com.kyant.shapes.RoundedCornerStyle
import com.kyant.shapes.RoundedRectangle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * 液态玻璃用的那一层「背景」。
 *
 * 玻璃效果要成立，背后必须有可看的东西：这里铺三团柔和的暖/冷光斑，
 * 卡片与底栏用半透明层叠在上面，边缘加一道斜向高光，就是玻璃的锐角反光。
 * 光斑本身是渐变、没有噪点，所以不需要真的做后景模糊，视觉上已经是「毛玻璃」。
 */
@Immutable
data class GlassPalette(
    val base: Color,
    val warm: Color,
    val cool: Color,
    val accent: Color,
    val glassTop: Color,
    val glassBottom: Color,
    val borderTop: Color,
    val borderBottom: Color,
    val highlight: Color,
    val shadow: Color,
    // 表面色相：斜向铺一层，浅色用暖→紫，深色用蓝→紫，别让深色玻璃发脏
    val tintA: Color,
    val tintB: Color,
    /** 液态玻璃的直通色：浅色主题是白，深色主题是深灰。 */
    val glassTint: Color,
    /** 当前是否深色主题：玻璃的光学参数要据此收着点。 */
    val isDark: Boolean = false,
)

val LightGlass = GlassPalette(
    base = Color(0xFFF3EDE3),
    warm = Color(0xFFF7A64C),
    cool = Color(0xFF7FA8C9),
    accent = Color(0xFFB9A0D8),
    glassTop = Color(0x7AFFFFFF),
    glassBottom = Color(0x45FFFFFF),
    borderTop = Color(0xF0FFFFFF),
    borderBottom = Color(0x1FFFFFFF),
    highlight = Color(0x33FFFFFF),
    shadow = Color(0x291A1712),
    tintA = Color(0xFFF7A64C),
    tintB = Color(0xFFB9A0D8),
    glassTint = Color(0x8AFDFDFD),
)

val DarkGlass = GlassPalette(
    base = Color(0xFF0A0C0E),
    warm = Color(0xFF6B4A22),
    cool = Color(0xFF22323D),
    accent = Color(0xFF4A2A1E),
    glassTop = Color(0x24FFFFFF),
    glassBottom = Color(0x0DFFFFFF),
    borderTop = Color(0x47FFFFFF),
    borderBottom = Color(0x0FFFFFFF),
    highlight = Color(0x1FFFFFFF),
    shadow = Color(0x80000000),
    tintA = Color(0xFF7FA8C9),
    tintB = Color(0xFF9C86BC),
    glassTint = Color(0x9E1E2126),
    isDark = true,
)

private val LocalGlass = staticCompositionLocalOf { LightGlass }

/** 背景层的后景数据，卡片用它做折射；没有时退回纯半透明。 */
val LocalBackdrop = staticCompositionLocalOf<com.kyant.backdrop.Backdrop?> { null }

/** 跟随明暗切换玻璃参数。 */
@Composable
fun ProvideGlass(dark: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalGlass provides (if (dark) DarkGlass else LightGlass),
        content = content,
    )
}

object Glass {
    val palette: GlassPalette @Composable @ReadOnlyComposable get() = LocalGlass.current
}

/**
 * 光斑的整体强度。
 *
 * 换成「白底 + 纯白卡片」之后，背景不能再是橙蓝紫那套高饱和光斑——
 * 它会把纯白卡片衬得像贴纸，还会透过底栏玻璃把导航条染成蓝的。
 * 只留一点冷暖层次给玻璃可折射，肉眼看上去就是一版近白的中性底。
 */
private const val BACKDROP_TINT = 0.16f

/** 铺满整屏的光斑背景。放在内容最底层，只画一次。 */
@Composable
fun GlassBackdrop(modifier: Modifier = Modifier) {
    val g = Glass.palette
    val canvas = Ink.canvas
    Box(modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(canvas)
            val w = size.width
            val h = size.height

            fun blob(color: Color, alpha: Float, cx: Float, cy: Float, r: Float) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(color.copy(alpha = alpha * BACKDROP_TINT), color.copy(alpha = 0f)),
                        center = Offset(w * cx, h * cy),
                        radius = w * r,
                    ),
                    radius = w * r,
                    center = Offset(w * cx, h * cy),
                )
            }

            blob(g.warm, 0.95f, 0.90f, 0.12f, 1.05f)
            blob(g.cool, 0.85f, 0.08f, 0.58f, 1.02f)
            blob(g.accent, 0.72f, 0.94f, 0.92f, 0.92f)
            blob(Color(0xFFB6D8C8), 0.45f, 0.22f, 0.16f, 0.55f)
            blob(Color(0xFFC9BCE0), 0.42f, 0.62f, 0.74f, 0.60f)
            blob(Color(0xFF8FB8D8), 0.45f, 0.08f, 0.98f, 0.70f)
        }
    }
}

/**
 * 连续曲率的圆角。
 *
 * 圆形圆角在 20dp 以上看着「不像 iOS」：曲率在切点处是断的，边缘能看出折线。
 * 连续曲率让圆角和直边的曲率也接得上，是上游那种观感的一半。
 */
fun continuousShape(radius: Dp): Shape = RoundedRectangle(radius, RoundedCornerStyle.Continuous)

/**
 * 内容卡：实色表面 + 1dp 细描边，圆角走连续曲率。
 *
 * 传圆角半径就行；形状统一由 [continuousShape] 生成。
 */
@Composable
fun Modifier.glass(
    radius: Dp,
    raised: Boolean = true,
    blurRadius: androidx.compose.ui.unit.Dp = 14.dp,
    lensRadius: androidx.compose.ui.unit.Dp = 24.dp,
    lensDepth: androidx.compose.ui.unit.Dp = 12.dp,
    tintAlpha: Float = 0.16f,
    dispersion: Boolean = true,
): Modifier = glass(
    shape = continuousShape(radius),
    raised = raised,
    blurRadius = blurRadius,
    lensRadius = lensRadius,
    lensDepth = lensDepth,
    tintAlpha = tintAlpha,
    dispersion = dispersion,
)

/**
 * 内容卡：实色表面 + 1dp 细描边。
 *
 * 这里以前是一块玻璃（kyant lens + 渐变亮描边 + 斜向反光）。问题不是参数，
 * 而是「玻璃面太多」——一屏十几块玻璃会互相稀释，每块都像半透明贴纸。
 * 上游 FlClash 的做法是玻璃只给控件和浮层，内容卡一律实色。
 *
 * 参数保留是为了不动 30 来个调用点；新的实色卡用不到它们。
 */
@Composable
@Suppress("UNUSED_PARAMETER")
fun Modifier.glass(
    shape: Shape = RoundedCornerShape(24.dp),
    raised: Boolean = true,
    blurRadius: androidx.compose.ui.unit.Dp = 14.dp,
    lensRadius: androidx.compose.ui.unit.Dp = 24.dp,
    lensDepth: androidx.compose.ui.unit.Dp = 12.dp,
    tintAlpha: Float = 0.16f,
    dispersion: Boolean = true,
): Modifier {
    val g = Glass.palette
    return this
        .shadow(
            elevation = if (raised) 8.dp else 0.dp,
            shape = shape,
            clip = false,
            ambientColor = g.shadow,
            spotColor = g.shadow,
        )
        .clip(shape)
        .background(Ink.surface)
        .border(1.dp, Ink.line, shape)
}

/**
 * 弹窗卡片。弹窗在独立窗口里，采不到页面后景，所以不做折射，
 * 只保留和卡片一致的那几层：表面色相、描边、上沿高光。
 */
@Composable
fun Modifier.dialogSurface(shape: Shape = RoundedCornerShape(26.dp)): Modifier {
    val g = Glass.palette
    return this
        .shadow(24.dp, shape, clip = false, ambientColor = g.shadow, spotColor = g.shadow)
        .clip(shape)
        .background(
            Brush.verticalGradient(
                listOf(Ink.surface.copy(alpha = 0.96f), Ink.surface.copy(alpha = 0.92f)),
            ),
        )
        .background(
            Brush.linearGradient(
                listOf(g.tintA.copy(alpha = 0.07f), Color.Transparent, g.tintB.copy(alpha = 0.07f)),
            ),
        )
        .border(1.dp, Brush.verticalGradient(listOf(g.borderTop, g.borderBottom)), shape)
        .drawWithContent {
            drawContent()
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(g.highlight, Color.Transparent),
                    start = Offset(0f, 0f),
                    end = Offset(size.width * 0.9f, size.height * 0.7f),
                ),
            )
        }
}
