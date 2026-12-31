package com.heybox.checkin.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.ui.theme.Ink
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sin

/** 长按蓄力的总时长（秒）。 */
internal const val HoldConfirmSeconds = 1.35f

/** 松手时进度还不到这一刻的算「点一下」：弹顶部胶囊提示要按住不放。 */
private const val TapHintSeconds = 0.35f

/** 蓄力进度 → 视觉填充：前段稍慢、后段追上来（和参考一致）。 */
internal fun holdFill(progress: Float): Float {
    val p = progress.coerceIn(0f, 1f)
    return p * (0.72f + 0.28f * p)
}

/**
 * 长按确认按钮：按住 1.35 秒才触发，防止手滑误触一键执行。
 *
 * 填充是一道从左往右推的波浪前沿，标签按填充线反色；提前松手弹簧回退，
 * 并晃一下、短暂提示「按住不放」；点一下（不到约 0.35 秒）还会发一条顶部胶囊提示，
 * 免得用户以为按钮坏了。屏幕阅读器双击直接触发。
 */
@Composable
internal fun HoldToConfirmButton(
    label: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scale = rememberMotionScale()
    val context = LocalContext.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val measurer = rememberTextMeasurer()
    val scope = rememberCoroutineScope()
    // pointerInput 的 key 只有 scale、不会随重组重启；onConfirm 必须走 rememberUpdatedState，
    // 否则长按确认时调用的是首次组合捕获的旧回调（旧账号列表/旧状态）。
    val currentOnConfirm by rememberUpdatedState(onConfirm)

    val ink = Ink.ink
    val onInk = Ink.onInk
    val accent = Ink.accent
    val onAccent = Ink.onAccent

    val style = MaterialTheme.typography.bodySmall.copy(
        color = onInk,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
    )
    val labelLayout: TextLayoutResult = remember(label, style) { measurer.measure(label, style) }
    val hintLayout: TextLayoutResult = remember(style) { measurer.measure("按住不放", style) }
    val fullWidth = with(density) {
        maxOf(labelLayout.size.width.toDp() + 28.dp, 60.dp)
    }
    // 胶囊高度跟文字走：normal 字号仍是 34dp，放大字号时胶囊跟着长高，不裁字
    val pillHeight = with(density) {
        maxOf(
            34.dp,
            labelLayout.size.height.toDp() + 16.dp,
            hintLayout.size.height.toDp() + 16.dp,
        )
    }

    var holdingActive by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf(false) }
    var holdJob by remember { mutableStateOf<Job?>(null) }
    var releaseJob by remember { mutableStateOf<Job?>(null) }
    val fill = remember { Animatable(0f) }
    val squeeze = remember { Animatable(0f) }
    val shake = remember { Animatable(0f) }
    val check = remember { Animatable(0f) }
    val shakeAmpPx = with(density) { 7.dp.toPx() }
    val cancelSlopPx = with(density) { 90.dp.toPx() }

    val widthDp by animateDpAsState(
        targetValue = if (done) 34.dp else fullWidth,
        animationSpec = MotionToken.Control.spec(scale),
        label = "holdConfirmWidth",
    )

    fun startHold() {
        holdingActive = true
        hint = false
        releaseJob?.cancel()
        holdJob?.cancel()
        holdJob = scope.launch {
            val start = withFrameNanos { it }
            while (holdingActive && !done) {
                val now = withFrameNanos { it }
                val p = ((now - start) / 1_000_000_000f / HoldConfirmSeconds).coerceIn(0f, 1f)
                fill.snapTo(holdFill(p))
                squeeze.snapTo((p * 1.4f).coerceAtMost(1f))
                if (p >= 1f) {
                    holdingActive = false
                    done = true
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    fill.snapTo(1f)
                    squeeze.animateTo(0f, MotionToken.Control.spec(scale))
                    check.snapTo(0f)
                    check.animateTo(1f, MotionToken.Bounce.spec(scale))
                    delay(Motion.scaledMs(220, scale).toLong())
                    currentOnConfirm()
                    delay(Motion.scaledMs(760, scale).toLong())
                    done = false
                    fill.snapTo(0f)
                    check.snapTo(0f)
                    holdJob = null
                    break
                }
            }
        }
    }

    fun releaseWithoutNudge() {
        holdingActive = false
        holdJob?.cancel()
        holdJob = null
        releaseJob?.cancel()
        releaseJob = scope.launch {
            fill.animateTo(0f, MotionToken.Control.spec(scale))
            squeeze.animateTo(0f, MotionToken.Control.spec(scale))
        }
    }

    fun earlyRelease() {
        val wasTap = fill.value < holdFill(TapHintSeconds / HoldConfirmSeconds)
        holdingActive = false
        holdJob?.cancel()
        holdJob = null
        releaseJob?.cancel()
        if (wasTap) {
            // 点一下没反应会被当成按钮坏了：用顶部胶囊明确说明要按住
            ToastCenter.show(context, "按住不放才能执行", ToastKind.Info)
        }
        releaseJob = scope.launch {
            fill.animateTo(0f, MotionToken.Control.spec(scale))
            squeeze.animateTo(0f, MotionToken.Control.spec(scale))
            hint = true
            if (scale > 0f) {
                shake.snapTo(1f)
                shake.animateTo(0f, Motion.springSpec(0.36f, 0.42f, scale))
                delay(Motion.scaledMs(780, scale).toLong().coerceAtLeast(1))
            }
            hint = false
        }
    }

    Box(
        modifier = modifier
            .widthIn(min = 48.dp)
            .heightIn(min = 48.dp)
            .pointerInput(scale) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (done || holdingActive) return@awaitEachGesture
                    startHold()
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    val id = down.id
                    var cancelled = false
                    while (holdingActive) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == id } ?: break
                        if (!change.pressed) break
                        if (abs(change.position.y - down.position.y) > cancelSlopPx) {
                            cancelled = true
                            change.consume()
                            break
                        }
                    }
                    if (holdingActive) {
                        if (cancelled) releaseWithoutNudge() else earlyRelease()
                    }
                }
            }
            .semantics {
                role = Role.Button
                contentDescription = label
                onClick(label = label) {
                    if (!done) onConfirm()
                    true
                }
            }
            .testTag("hold_confirm_button"),
        contentAlignment = Alignment.Center,
    ) {
    Canvas(
        modifier = Modifier
            .width(widthDp)
            .height(pillHeight)
            .graphicsLayer {
                translationX = shake.value * shakeAmpPx
                val s = 1f - 0.07f * squeeze.value.coerceIn(0f, 1f)
                scaleX = s
                scaleY = s
            },
    ) {
        val w = size.width
        val h = size.height
        val pill = Path().apply {
            addRoundRect(
                RoundRect(
                    rect = Rect(0f, 0f, w, h),
                    cornerRadius = CornerRadius(h / 2f, h / 2f),
                ),
            )
        }
        drawPath(pill, ink)

        val fp = fill.value.coerceIn(0f, 1f)
        if (fp > 0.001f) {
            val fx = w * fp
            val amp = 1.4.dp.toPx() + 1.4.dp.toPx() * fp
            val phase = fp * 18f
            val fillPath = Path().apply {
                moveTo(0f, 0f)
                lineTo(fx, 0f)
                var y = 0f
                val step = 2.dp.toPx().coerceAtLeast(1f)
                while (y <= h) {
                    lineTo(fx + sin(y * 0.34f + phase) * amp * (0.35f + 0.65f * fp), y)
                    y += step
                }
                lineTo(0f, h)
                close()
            }
            clipPath(pill) {
                drawPath(fillPath, accent)
            }
        }

        if (done) {
            val k = check.value.coerceIn(0f, 1f)
            val cx = w / 2f
            val cy = h / 2f
            val stroke = Stroke(
                width = 2.2.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            )
            val path = Path().apply {
                moveTo(cx - 7.dp.toPx(), cy)
                lineTo(cx - 2.dp.toPx(), cy + 5.dp.toPx() * k)
                if (k > 0.5f) {
                    val t = (k - 0.5f) * 2f
                    lineTo(cx - 2.dp.toPx() + 10.dp.toPx() * t, cy + 5.dp.toPx() - 10.dp.toPx() * t * 0.9f)
                }
            }
            drawPath(path, onAccent, style = stroke)
        } else {
            val active = if (hint) hintLayout else labelLayout
            val topLeft = Offset(
                (w - active.size.width) / 2f,
                (h - active.size.height) / 2f,
            )
            drawText(active, topLeft = topLeft, color = onInk)
            if (fp > 0.001f) {
                clipPath(pill) {
                    clipRect(0f, 0f, w * fp, h) {
                        drawText(active, topLeft = topLeft, color = onAccent)
                    }
                }
            }
        }
    }
    }
}

