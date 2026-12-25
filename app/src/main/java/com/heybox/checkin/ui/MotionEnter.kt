package com.heybox.checkin.ui

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

/**
 * 一页进场的「时间闸门」。
 *
 * 每次切进一页（页签切换会重新组合整页）都从零播一遍错峰落位；
 * 闸门在页面首次组合时开表：窗口内的项按自己的开始时间落位，
 * 窗口外才组合出来的项（滑出去的懒加载行）直接到位，不会半路冒出来。
 */
internal class EnterGate(
    private val windowMs: Long,
    private val scale: Float,
    private val now: () -> Long = { SystemClock.uptimeMillis() },
) {
    private val seen = mutableSetOf<Any>()
    private val startedAt = now()

    /**
     * 这一项还要等多久（毫秒）；null = 不用播，直接到位。
     * @param startMs 这一项按编排从第几毫秒开始（未按系统倍率缩放）
     */
    fun consume(key: Any, startMs: Int): Long? {
        if (!seen.add(key)) return null
        val elapsed = now() - startedAt
        if (elapsed >= windowMs) return null
        return (Motion.scaledMs(startMs, scale) - elapsed).coerceAtLeast(0L)
    }
}

internal val LocalEnterGate = staticCompositionLocalOf<EnterGate?> { null }

/**
 * 建一页的进场闸门。
 *
 * @param windowMs 进场总共播多久（毫秒，未缩放）；超过它才组合出来的项不再补播
 * @param enabled false = 这页不播进场；系统关了动画时也自动关
 */
@Composable
internal fun rememberEnterGate(windowMs: Int, enabled: Boolean = true): EnterGate? {
    val scale = rememberMotionScale()
    return remember {
        if (enabled && scale > 0f) {
            EnterGate(Motion.scaledMs(windowMs, scale).toLong().coerceAtLeast(1L), scale)
        } else {
            null
        }
    }
}

@Composable
internal fun ProvideEnterGate(gate: EnterGate?, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalEnterGate provides gate, content = content)
}

/**
 * 这一项在进场编排里走到了哪（0 → 1，可能轻微过 1 再回落）。
 *
 * 每个元素自己的弹簧、自己的错开时刻；和以前「一条总进度 + 分段取样」不同，
 * 现在每项落位是独立的弹簧，被系统倍率统一缩放。
 *
 * @param key 这一项的身份：同一项只播一次，懒加载重新组合也不会重播
 * @param startMs 这一项从第几毫秒开始（未缩放）
 * @param index 同层多项的次序（最多错开 [maxSteps] 档）
 */
@Composable
internal fun rememberEnter(
    key: Any,
    startMs: Int,
    stepMs: Int = 0,
    index: Int = 0,
    maxSteps: Int = 7,
    token: MotionToken = MotionToken.Bounce,
    gate: EnterGate? = LocalEnterGate.current,
): State<Float> {
    val scale = rememberMotionScale()
    val delayMs = remember(key) {
        gate?.consume(key, startMs + index.coerceAtMost(maxSteps) * stepMs)
    }
    val progress = remember(key) { Animatable(if (delayMs == null) 1f else 0f) }
    LaunchedEffect(key) {
        if (delayMs != null) {
            if (delayMs > 0L) delay(delayMs)
            progress.animateTo(1f, token.spec(scale))
        }
    }
    return remember(key) { progress.asState() }
}

/**
 * 把进场进度映射成姿态：淡入 + 从下方落位 + 轻微缩放回弹。
 *
 * 和 [pressScale] 一样，这一层必须放在背景/玻璃/描边前面才罩得住整张卡。
 */
@Composable
internal fun Modifier.enterReveal(
    progress: State<Float>,
    distance: Dp = 18.dp,
    fromScale: Float = 0.97f,
): Modifier {
    val distPx = with(LocalDensity.current) { distance.toPx() }
    return this.graphicsLayer {
        val p = progress.value
        alpha = (p * 2.2f).coerceIn(0f, 1f)
        translationY = (1f - p) * distPx
        val s = 1f - (1f - p) * (1f - fromScale)
        scaleX *= s
        scaleY *= s
    }
}

/**
 * 会自己数上去的数字。
 *
 * 首次进场时从 0 数到位（无过冲弹簧，数字不会数过头）；
 * [startDelayMs] 为 null 表示直接显示目标值（切回页签不重数）。
 */
@Composable
internal fun RollingNumber(
    value: Int,
    style: TextStyle,
    color: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    suffix: String = "",
    startDelayMs: Long? = null,
) {
    val scale = rememberMotionScale()
    val countUp = startDelayMs != null && scale > 0f
    var target by remember { mutableIntStateOf(if (countUp) 0 else value) }
    var armed by remember { mutableStateOf(!countUp) }
    LaunchedEffect(value, startDelayMs) {
        if (!armed) {
            armed = true
            if (startDelayMs != null && startDelayMs > 0L) delay(startDelayMs)
        }
        target = value
    }
    val shown by animateIntAsState(
        targetValue = target,
        animationSpec = MotionToken.Settle.spec(scale),
        label = "rollingNumber",
    )
    Text(
        text = "$shown$suffix",
        modifier = modifier,
        style = style,
        color = color,
        fontSize = fontSize,
    )
}

/** 步进方向：新值比旧值大就是 +1，否则 -1。只用来决定数字往哪边滑。 */
internal fun stepDirection(from: String, to: String): Int {
    val a = from.filter { it.isDigit() }.toIntOrNull() ?: 0
    val b = to.filter { it.isDigit() }.toIntOrNull() ?: 0
    return if (b >= a) 1 else -1
}

/**
 * 会弹一下的步进数字：值变化时旧数字往反方向滑走、新数字从另一头弹进来。
 *
 * 方向由新旧值决定（变大从下往上，变小从上往下）；外层宽度固定，不会跟着抖。
 */
@Composable
internal fun SpringStepValue(
    value: String,
    style: TextStyle,
    color: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
) {
    val scale = rememberMotionScale()
    val pop = rememberPopScale(value, amplitude = 0.10f)
    Box(
        modifier = modifier.graphicsLayer {
            scaleX = pop.value
            scaleY = pop.value
        },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = value,
            transitionSpec = {
                if (scale <= 0f) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    val up = stepDirection(initialState, targetState) > 0
                    (
                        slideInVertically(MotionToken.Bounce.spec(scale)) { h -> if (up) h else -h } +
                            fadeIn(MotionToken.Control.spec(scale))
                    ) togetherWith (
                        slideOutVertically(MotionToken.Control.spec(scale)) { h -> if (up) -h else h } +
                            fadeOut(MotionToken.Control.spec(scale))
                    )
                }
            },
            label = "springStepValue",
        ) { target ->
            Text(text = target, style = style, color = color, fontSize = fontSize)
        }
    }
}

/**
 * 数字 / 图标「弹一下」的缩放倍率：1 → 1+amplitude → 1。
 *
 * [trigger] 变了才弹（首次组合不弹）。返回的倍率直接喂给 graphicsLayer 的 scale。
 */
@Composable
internal fun rememberPopScale(
    trigger: Any?,
    amplitude: Float = 0.18f,
    token: MotionToken = MotionToken.Bounce,
): State<Float> {
    val scale = rememberMotionScale()
    val anim = remember { Animatable(0f) }
    var last by remember { mutableStateOf(trigger) }
    LaunchedEffect(trigger) {
        if (trigger == last) return@LaunchedEffect
        last = trigger
        if (scale <= 0f) return@LaunchedEffect
        anim.snapTo(0f)
        anim.animateTo(1f, token.spec(scale))
    }
    return remember(amplitude, token) {
        derivedStateOf {
            val k = anim.value.coerceIn(0f, 1f)
            1f + amplitude * sin((PI * k).toFloat())
        }
    }
}
