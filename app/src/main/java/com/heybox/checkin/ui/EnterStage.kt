package com.heybox.checkin.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import kotlinx.coroutines.delay

/**
 * 页签内容的进场编排。
 *
 * 一条 0→1 的进度线，每个元素按自己的次序取一段——
 * 和完成动画同一套写法：一条进度 + 一个取样函数。
 * 不拆成多个 Animatable 串联（那样每段都要单独收尾，改一处就得重排后面）。
 *
 * 这条进度由页签持有：滑下去再滑回来不会重放动画（那时进度已经走完了）。
 */
@Composable
internal fun rememberEnterStage(scale: Float): Animatable<Float, AnimationVector1D> {
    val stage = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        stage.animateTo(
            1f,
            tween(Motion.scaledMs(EnterTimeline.TotalMs, scale), easing = Motion.Ease),
        )
    }
    return stage
}

/**
 * 进场编排的时间线。
 *
 * 三层，一层比一层晚：标题先落 → 进度数字跟着数上去 → 账号卡最后一张张落下来。
 * 每层都错开开跑——同时开跑的动作互相打架，看不出因果。
 *
 * 全部在 [TotalMs] 内就位。再晚就会让人觉得「页面半天没反应」。
 */
internal object EnterTimeline {
    /** 整条编排走多久（毫秒）。首屏在这个时间内完全就位。 */
    const val TotalMs = 920

    /** 标题：0 – 250 */
    const val TitleMs = 250

    /** 进度数字：120 起，数 400 */
    const val NumberStartMs = 120
    const val NumberMs = 400

    /** 主按钮：260 起，落 240 */
    const val ButtonStartMs = 260
    const val ButtonMs = DropMs

    /** 分段条：480 起，每格错开 */
    const val SegmentStartMs = 480

    /** 账号卡：440 起，每张晚 30，单张落 240 */
    const val CardStartMs = 440
    const val CardStepMs = 30

    /** 最多错开几档——再多眼睛也跟不上，后面的卡一起落。 */
    const val MaxSteps = 7

    /** 毫秒 → 这条编排上的进度（0~1）。 */
    fun at(ms: Float): Float = (ms / TotalMs).coerceIn(0f, 1f)
}

/**
 * 这一项在自己的那一段里走到了哪（0~1）。
 *
 * @param progress 整条编排的进度
 * @param startMs 这一项从第几毫秒开始
 * @param index 这一项的次序（越靠后越晚，最多错开 [EnterTimeline.MaxSteps] 档）
 * @param stepMs 相邻两项错开多少毫秒
 * @param spanMs 这一项自己占多长
 */
internal fun stageAt(
    progress: Float,
    startMs: Float,
    index: Int,
    stepMs: Float,
    spanMs: Float,
): Float {
    val start = EnterTimeline.at(startMs) +
        index.coerceAtMost(EnterTimeline.MaxSteps) * EnterTimeline.at(stepMs)
    val span = EnterTimeline.at(spanMs)
    if (span <= 0f) return 1f
    return ((progress - start) / span).coerceIn(0f, 1f)
}

/**
 * 会自己数上去的数字。
 *
 * 进场时从 0 数到位（快出慢停，到位有咔哒感），之后跟着目标值变——
 * 不是突然换一个数字，也不是从上一格直接跳过去。
 */
@Composable
internal fun RollingNumber(
    value: Int,
    delayMs: Int,
    durationMs: Int,
    style: TextStyle,
    color: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    /** 跟在数字后面的固定部分，比如百分号。 */
    suffix: String = "",
) {
    // 目标值先给 0，等进场那一刻再换成真值——animateIntAsState 的初值就是目标值，
    // 不这么绕一下就没法从 0 数起来。
    var target by remember { mutableIntStateOf(0) }
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(value) {
        if (!armed) {
            armed = true
            delay(delayMs.toLong())
        }
        target = value
    }
    val shown by animateIntAsState(
        targetValue = target,
        animationSpec = tween(durationMs, easing = Motion.EaseMech),
        label = "rollingNumber",
    )
    androidx.compose.material3.Text(
        text = "$shown$suffix",
        modifier = modifier,
        style = style,
        color = color,
        fontSize = fontSize,
    )
}
