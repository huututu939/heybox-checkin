package com.heybox.checkin.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp

/**
 * 越界橡皮筋：拖到列表尽头还继续拉，内容跟着手指走一段、越拉越费劲，
 * 松手弹回原位。
 *
 * 和 Android 默认的「拉伸」不同：不把内容拉扁，而是整块跟着走，
 * 位移按 [rubberBand] 衰减；松手用无过冲的 Settle 弹簧回去，不会弹过边。
 */
internal class BounceOverscrollEffect(
    private val scale: Float,
    density: Density,
) : OverscrollEffect {
    /** 原始越界量（px，符号和 scrollDelta 一致：顶部往下拖为负）。 */
    private var pull = 0f

    /** 实际画出来的纵向位移（px）：顶部往下拖是正的，整块往下让。 */
    private val shift = mutableFloatStateOf(0f)

    private val limitPx = with(density) { 64.dp.toPx() }

    override val isInProgress: Boolean
        get() = pull != 0f || shift.floatValue != 0f

    override val effectModifier: Modifier = Modifier.graphicsLayer {
        translationY = shift.floatValue
    }

    override fun applyToScroll(
        scrollDelta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset,
    ): Offset {
        if (scale <= 0f || scrollDelta.y == 0f) return performScroll(scrollDelta)

        var remaining = scrollDelta
        var extraConsumed = 0f

        // 手上已经有越界量、这次往反方向滑：先把越界量还回去，再去滚列表
        if (pull != 0f && pull * remaining.y < 0f) {
            val take = if (kotlin.math.abs(remaining.y) >= kotlin.math.abs(pull)) -pull else remaining.y
            pull += take
            extraConsumed += take
            remaining = Offset(remaining.x, remaining.y - take)
            if (pull == 0f) {
                shift.floatValue = 0f
                val consumed = if (remaining.y != 0f) performScroll(remaining) else Offset.Zero
                return Offset(consumed.x, consumed.y + extraConsumed)
            }
            shift.floatValue = displayShift(pull)
            return Offset(0f, scrollDelta.y)
        }

        val consumed = performScroll(remaining)
        val leftover = remaining - consumed
        if (leftover.y != 0f && source == NestedScrollSource.UserInput) {
            pull += leftover.y
            shift.floatValue = displayShift(pull)
            // 越界量已经被这个效果吃掉，别再往父容器传
            return Offset(consumed.x, scrollDelta.y)
        }
        return consumed
    }

    override suspend fun applyToFling(
        velocity: Velocity,
        performFling: suspend (Velocity) -> Velocity,
    ) {
        if (scale <= 0f || (pull == 0f && shift.floatValue == 0f)) {
            performFling(velocity)
            return
        }
        val start = shift.floatValue
        // 松手速度换算成显示位移速度：同向再冲出去一点，反向更快收回
        val initialVelocity = (-velocity.y * 0.3f).coerceIn(-2200f, 2200f)
        val anim = Animatable(start)
        try {
            anim.animateTo(
                targetValue = 0f,
                animationSpec = MotionToken.Settle.spec(scale),
                initialVelocity = initialVelocity,
            ) {
                shift.floatValue = value
            }
        } finally {
            pull = 0f
            shift.floatValue = 0f
        }
    }

    private fun displayShift(rawPull: Float): Float = -rubberBand(rawPull, limitPx)
}

/**
 * 橡皮筋阻尼：超过 [limit] 越多，每多拉一像素的位移越小。
 *
 * 系数和曲线对齐原型里的越界回弹 demo（0.55 / (1 + d / limit)）。
 * 纯函数，方便单测。
 */
internal fun rubberBand(distance: Float, limit: Float): Float {
    if (distance == 0f || limit <= 0f) return 0f
    val abs = kotlin.math.abs(distance)
    val pulled = abs * RubberFactor / (1f + abs / limit)
    return if (distance < 0f) -pulled else pulled
}

private const val RubberFactor = 0.55f

/** 主要滚动容器用的越界回弹效果（系统关了动画时自动退化为普通滚动，不拉皮）。 */
@Composable
internal fun rememberBounceOverscroll(): OverscrollEffect {
    val scale = rememberMotionScale()
    val density = LocalDensity.current
    return remember(scale, density) { BounceOverscrollEffect(scale, density) }
}

/**
 * 在整棵界面树提供越界回弹：所有竖向滚动容器默认都换成橡皮筋。
 *
 * 已经显式传了 `overscrollEffect` 的列表（今天/记录/设置）传的是同一个效果的实例，
 * 不冲突；其余页面不用逐个改。
 */
@Composable
internal fun ProvideBounceOverscroll(content: @Composable () -> Unit) {
    val scale = rememberMotionScale()
    val density = LocalDensity.current
    val factory = remember(scale, density) {
        object : OverscrollFactory {
            override fun createOverscrollEffect(): OverscrollEffect =
                BounceOverscrollEffect(scale, density)

            // 这个接口要求实现相等性：按身份比，工厂在整个 App 生命周期里是同一个
            override fun equals(other: Any?): Boolean = this === other

            override fun hashCode(): Int = System.identityHashCode(this)
        }
    }
    CompositionLocalProvider(LocalOverscrollFactory provides factory, content = content)
}
