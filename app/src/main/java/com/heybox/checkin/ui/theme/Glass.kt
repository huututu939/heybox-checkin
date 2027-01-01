package com.heybox.checkin.ui.theme

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.heybox.checkin.ui.MotionToken
import com.heybox.checkin.ui.rememberMotionScale
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.RoundedCornerStyle
import com.kyant.shapes.RoundedRectangle

/**
 * Native 玻璃参数：半透明白 + 24px 模糊 + 上沿高光 + 唯一一层柔影。
 *
 * 不再用高饱和光斑和折射透镜——Native 的玻璃是一层安静的磨砂面，
 * 背后是暖白画布与顶部薄雾，只要看得出「浮在内容上」就够了。
 */
@Immutable
data class GlassPalette(
    /** 面板直通色：浅色白 72%，深色 (44,44,48) 60%。 */
    val glassTint: Color,
    /** 更清透的一档：浅色白 50%，深色 40%。 */
    val glassClear: Color,
    /** 上沿高光色（浅色纯白，深色白 18%）。 */
    val rim: Color,
    /** 唯一一层柔影：0 10 30 rgba(17,17,19,.07)；深色无影。 */
    val shadow: Color,
    val isDark: Boolean = false,
)

val LightGlass = GlassPalette(
    glassTint = Color(0xB8FFFFFF),
    glassClear = Color(0x80FFFFFF),
    rim = Color(0xFFFFFFFF),
    shadow = Color(0x12111113),
)

val DarkGlass = GlassPalette(
    glassTint = Color(0x992C2C30),
    glassClear = Color(0x662C2C30),
    rim = Color(0x2EFFFFFF),
    shadow = Color.Transparent,
    isDark = true,
)

private val LocalGlass = staticCompositionLocalOf { LightGlass }

/** 背景层的后景数据，面板用它做模糊；没有时退回半透明实面。 */
val LocalBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/**
 * 当前页的氛围档位：今天用 Scenic（顶部薄雾更厚 + 光斑），其余页 Quiet。
 * 由 HomeScreen 写、根层 GlassBackdrop 读。
 */
class AtmosphereState {
    var scenic by mutableStateOf(false)
}

val LocalAtmosphere = staticCompositionLocalOf { AtmosphereState() }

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
 * 铺满整屏的 Native 氛围背景（根层背景；页面层用 [nativeAtmosphere] 各自铺一份）。
 *
 * Quiet：暖白画布 + 顶部 330dp 薄雾渐隐 + 右上 250pt 琥珀柔光 34%。
 * Scenic：顶部 580dp 薄雾渐变到画布 + 80%/175dp 的琥珀柔光与 30pt 光斑。
 * 深色画布近黑，薄雾与柔光减半。
 */
@Composable
fun GlassBackdrop(modifier: Modifier = Modifier, scenic: Boolean = false) {
    Box(modifier.fillMaxSize().nativeAtmosphere(scenic = scenic))
}

/**
 * 页面自己的氛围底：Native 的页面是可滑动的整层，底色要跟着页面一起动，
 * 所以每一页（或页签内容）自己铺 Canvas + 薄雾 + 柔光，而不是靠根层的静态背景透出来。
 */
@Composable
fun Modifier.nativeAtmosphere(scenic: Boolean = false): Modifier {
    val canvas = Ink.canvas
    val mist = Ink.mist
    val glow = Ink.glow
    val dark = Ink.isDark
    val scale = rememberMotionScale()
    val blend by animateFloatAsState(
        targetValue = if (scenic) 1f else 0f,
        animationSpec = MotionToken.Control.spec(scale),
        label = "atmosphere",
    )
    return this.drawBehind {
        drawNativeAtmosphere(
            t = blend.coerceIn(0f, 1f),
            canvas = canvas,
            mist = mist,
            glow = glow,
            dark = dark,
        )
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawNativeAtmosphere(
    t: Float,
    canvas: Color,
    mist: Color,
    glow: Color,
    dark: Boolean,
) {
    val w = size.width
    val h = size.height
    drawRect(canvas)
    val glowStrength = if (dark) 0.5f else 1f
    val scenicUpper = if (dark) lerp(mist, canvas, 0.25f) else Color(0xFFE4E9E8)
    val scenicMid = if (dark) lerp(mist, canvas, 0.45f) else Color(0xFFF3EFE8)

    // 顶部薄雾：Quiet 330dp 渐隐
    if (t < 0.999f) {
        drawRect(
            brush = Brush.verticalGradient(
                0f to mist.copy(alpha = 0.90f),
                0.5f to mist.copy(alpha = 0.44f),
                1f to mist.copy(alpha = 0f),
                startY = 0f,
                endY = 330.dp.toPx(),
            ),
            alpha = 1f - t,
        )
    }
    // Scenic 满屏薄雾渐变到画布
    if (t > 0.001f) {
        drawRect(
            brush = Brush.verticalGradient(
                0f to mist,
                0.22f to scenicUpper,
                0.56f to scenicMid,
                0.82f to canvas,
                1f to canvas,
                startY = 0f,
                endY = h,
            ),
            alpha = t,
        )
    }

    // Quiet 琥珀柔光：92% / 85dp，250pt，34% → 0（70% 处）
    if (t < 0.999f) {
        val cx = w * 0.92f
        val cy = 85.dp.toPx()
        val r = 250.dp.toPx()
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to glow.copy(alpha = 0.34f * glowStrength),
                    0.7f to glow.copy(alpha = 0f),
                ),
                center = Offset(cx, cy),
                radius = r,
            ),
            radius = r,
            center = Offset(cx, cy),
            alpha = 1f - t,
        )
    }
    // Scenic 琥珀柔光 + 30pt 光斑：80% / 175dp
    if (t > 0.001f) {
        val cx = w * 0.80f
        val cy = 175.dp.toPx()
        val r = 250.dp.toPx()
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to glow.copy(alpha = 0.55f * glowStrength),
                    0.34f to glow.copy(alpha = 0.16f * glowStrength),
                    0.7f to glow.copy(alpha = 0f),
                ),
                center = Offset(cx, cy),
                radius = r,
            ),
            radius = r,
            center = Offset(cx, cy),
            alpha = t,
        )
        val haloR = 58.dp.toPx()
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to glow.copy(alpha = 0.58f * glowStrength),
                    0.4f to glow.copy(alpha = 0.22f * glowStrength),
                    1f to glow.copy(alpha = 0f),
                ),
                center = Offset(cx, cy),
                radius = haloR,
            ),
            radius = haloR,
            center = Offset(cx, cy),
            alpha = t,
        )
        if (dark) {
            drawCircle(
                color = glow.copy(alpha = 0.55f),
                radius = 15.dp.toPx(),
                center = Offset(cx, cy),
                alpha = t,
            )
        }
    }
}

/**
 * 连续曲率的圆角。
 *
 * 面板圆角 24/26/28 都走连续曲率，和系统大圆角观感一致。
 */
fun continuousShape(radius: Dp): Shape = RoundedRectangle(radius, RoundedCornerStyle.Continuous)

/**
 * Native 玻璃面板：模糊 24 + 半透明直通色 + 上沿高光 + 单层柔影。
 *
 * 参数 [clear] 选更清透的一档（首屏第一块面板 / 底栏用）；
 * 机器降档到 Lite、没有后景数据或系统没有 RenderEffect 时，
 * 按风格卡把直通色提到 0.78 当半透明实面，保留 rim 高光。
 */
@Composable
fun Modifier.glass(
    radius: Dp,
    raised: Boolean = true,
    clear: Boolean = false,
    blur: Boolean = false,
): Modifier = glass(shape = continuousShape(radius), raised = raised, clear = clear, blur = blur)

@Composable
fun Modifier.glass(
    shape: Shape = RoundedCornerShape(AppRadius.Panel),
    raised: Boolean = true,
    clear: Boolean = false,
    /**
     * 是否真的走后景模糊。默认关：Native 的大面板与列表用 0.78 半透明玻璃面
     * （风格卡允许的降级，视觉上在暖白画布上几乎一样，还省掉整屏模糊的开销）；
     * 只有工具栏、底栏、FAB、首屏清透面板和弹窗这些少量浮层才开模糊。
     */
    blur: Boolean = false,
): Modifier {
    val palette = Glass.palette
    val dark = palette.isDark
    val backdrop = LocalBackdrop.current
    val quality = LocalGlassQuality.current
    val useBlur = blur && backdrop != null && quality == GlassQuality.Full &&
        com.kyant.backdrop.isRenderEffectSupported()
    val tint = if (clear) palette.glassClear else palette.glassTint
    val shadowed = if (raised && !dark) {
        this.shadow(
            elevation = 10.dp,
            shape = shape,
            clip = false,
            ambientColor = palette.shadow,
            spotColor = palette.shadow,
        )
    } else {
        this
    }
    val surface = if (useBlur && backdrop != null) {
        Modifier.drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = { blur(24.dp.toPx()) },
            highlight = { Highlight(alpha = 0f) },
            shadow = { Shadow(alpha = 0f) },
            onDrawSurface = { drawRect(tint) },
        )
    } else {
        // 没有模糊能力时把直通色提到 0.78（清透档 0.62），至少不是一层洞
        val fallbackAlpha = if (clear) 0.62f else 0.78f
        Modifier.background(tint.copy(alpha = maxOf(tint.alpha, fallbackAlpha)))
    }
    val rimTop = if (dark) palette.rim.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.95f)
    val rimBottom = if (dark) palette.rim.copy(alpha = 0.04f) else Color.White.copy(alpha = 0.25f)
    return shadowed
        .clip(shape)
        .then(surface)
        .border(0.75.dp, Brush.verticalGradient(listOf(rimTop, rimBottom)), shape)
}

/**
 * 弹窗 / 浮层卡片：和面板同一套 Native 玻璃，圆角 28。
 * 同窗口宿主下能采到页面后景；独立窗口或无后景时退回 0.78 半透明实面。
 */
@Composable
fun Modifier.dialogSurface(shape: Shape = continuousShape(AppRadius.Hero)): Modifier =
    glass(shape = shape, raised = true, blur = true)

/** 顶边分隔线（旧名兼容；Native 统一用 hairline）。 */
@Composable
fun Modifier.hairlineTop(): Modifier {
    val color = Ink.hairline
    return this.drawBehind {
        drawLine(
            color = color,
            start = Offset(0f, 0f),
            end = Offset(size.width, 0f),
            strokeWidth = 1.dp.toPx(),
        )
    }
}
