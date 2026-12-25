package com.heybox.checkin.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.heybox.checkin.ui.theme.DarkPalette
import com.heybox.checkin.ui.theme.LightPalette

/**
 * 一次「墨滴换主题」请求。
 *
 * 起点是点按外观选项时在窗口里的坐标；目标主题的颜色从那里像墨滴一样铺开，
 * 盖满整屏之后才真正切换主题，再淡出覆盖层露出新界面。
 */
internal data class ThemeRevealRequest(
    val id: Long,
    val targetMode: String,
    val targetDark: Boolean,
    val origin: Offset,
)

/**
 * 圆形墨滴覆盖层。
 *
 * 铺开用参考的贝塞尔 `0.62, 0.02, 0.16, 1`（墨滴扩散不是弹簧）；
 * 盖满时回调 [onCovered] 让宿主切换主题，随后 170ms 淡出。
 * 覆盖层自己吃掉这半秒里的点击，避免连点切两次。
 */
@Composable
internal fun ThemeRevealHost(
    request: ThemeRevealRequest?,
    onCovered: (ThemeRevealRequest) -> Unit,
    onFinished: (ThemeRevealRequest) -> Unit,
    modifier: Modifier = Modifier,
) {
    val current = request ?: return
    val scale = rememberMotionScale()
    key(current.id) {
        val progress = remember { Animatable(0f) }
        val alpha = remember { Animatable(1f) }
        val background = if (current.targetDark) DarkPalette.canvas else LightPalette.canvas
        val bloom = remember { CubicBezierEasing(0.62f, 0.02f, 0.16f, 1f) }

        LaunchedEffect(current.id) {
            progress.snapTo(0f)
            alpha.snapTo(1f)
            val bloomMs = Motion.scaledMs(430, scale).coerceAtLeast(1)
            progress.animateTo(1f, tween(bloomMs, easing = bloom))
            onCovered(current)
            val fadeMs = Motion.scaledMs(170, scale).coerceAtLeast(1)
            alpha.animateTo(0f, tween(fadeMs))
            onFinished(current)
        }

        Canvas(
            modifier = modifier
                .fillMaxSize()
                .pointerInput(current.id) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent().changes.forEach { it.consume() }
                        }
                    }
                },
        ) {
            val origin = current.origin
            val far = maxOf(
                kotlin.math.hypot(origin.x.toDouble(), origin.y.toDouble()),
                kotlin.math.hypot((size.width - origin.x).toDouble(), origin.y.toDouble()),
                kotlin.math.hypot(origin.x.toDouble(), (size.height - origin.y).toDouble()),
                kotlin.math.hypot((size.width - origin.x).toDouble(), (size.height - origin.y).toDouble()),
            ).toFloat() + 28f
            val radius = far * progress.value
            drawCircle(color = background, radius = radius, center = origin, alpha = alpha.value)
            // 墨滴边缘的一点亮线，圆铺过时能看出正在走
            drawCircle(
                color = Color.White.copy(alpha = 0.10f),
                radius = radius,
                center = origin,
                style = Stroke(width = 1.5.dp.toPx()),
                alpha = alpha.value,
            )
        }
    }
}
