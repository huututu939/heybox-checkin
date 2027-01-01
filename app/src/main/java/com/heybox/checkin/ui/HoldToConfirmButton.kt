package com.heybox.checkin.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.glass
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/** 长按蓄力的总时长（秒）。 */
internal const val HoldConfirmSeconds = 1.35f

/** 松手时进度还不到这一刻的算「点一下」：弹胶囊提示要按住不放。 */
private const val TapHintSeconds = 0.35f

/** 蓄力进度 → 视觉填充：前段稍慢、后段追上来。 */
internal fun holdFill(progress: Float): Float {
    val p = progress.coerceIn(0f, 1f)
    return p * (0.72f + 0.28f * p)
}

/**
 * 「重跑全部」的长按按钮：50dp 玻璃胶囊，静息态就带「长按」标签与蓄力环轨道。
 *
 * 只用于「重跑已完成账号」这种有真实代价的动作；日常的「执行 N 个待签到」是单击。
 * 长按 1.35 秒才触发：琥珀色蓄力弧随按住推进；提前松手弹簧回退、按钮晃一下并短暂显示
 * 「按住不放」；点一下（不到约 0.35 秒）发一条胶囊提示。屏幕阅读器双击直接触发。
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
    val scope = rememberCoroutineScope()
    // pointerInput 的 key 只有 scale、不会随重组重启；onConfirm 必须走 rememberUpdatedState，
    // 否则长按确认时调用的是首次组合捕获的旧回调（旧账号列表/旧状态）。
    val currentOnConfirm by rememberUpdatedState(onConfirm)

    val tintColor = Ink.tint
    val trackColor = Ink.well
    val labelColor = Ink.ink
    val glowColor = Ink.glow
    val shape = RoundedCornerShape(percent = 50)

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
            // 点一下没反应会被当成按钮坏了：用胶囊明确说明要按住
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
            .fillMaxWidth()
            .heightIn(min = 50.dp)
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = shake.value * shakeAmpPx
                    val s = 1f - 0.04f * squeeze.value.coerceIn(0f, 1f)
                    scaleX = s
                    scaleY = s
                },
        ) {
            // 玻璃胶囊底
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .glass(shape = shape, raised = true),
            )
            // 蓄力时的琥珀柔光填充（在背景之上、内容之下）
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = fill.value * 0.22f }
                    .clip(shape)
                    .background(glowColor),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Canvas(Modifier.size(22.dp)) {
                    val w = size.width
                    val p = fill.value.coerceIn(0f, 1f)
                    val strokePx = 2.dp.toPx()
                    val radius = (w - strokePx) / 2f
                    val center = Offset(w / 2f, w / 2f)
                    // 蓄力环轨道：静止态也看得见，告诉用户这里要按住
                    drawCircle(
                        color = trackColor,
                        radius = radius,
                        center = center,
                        style = Stroke(width = strokePx),
                    )
                    if (p > 0.001f) {
                        drawArc(
                            color = tintColor,
                            startAngle = -90f,
                            sweepAngle = 360f * p,
                            useCenter = false,
                            topLeft = Offset(strokePx / 2f, strokePx / 2f),
                            size = Size(w - strokePx, w - strokePx),
                            style = Stroke(width = strokePx, cap = StrokeCap.Round),
                        )
                    }
                    if (done) {
                        val k = check.value.coerceIn(0f, 1f)
                        val cx = w / 2f
                        val cy = w / 2f
                        val checkStroke = Stroke(
                            width = 2.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        )
                        val path = Path().apply {
                            moveTo(cx - 4.5.dp.toPx(), cy)
                            lineTo(cx - 1.2.dp.toPx(), cy + 3.2.dp.toPx() * k)
                            if (k > 0.5f) {
                                val t = (k - 0.5f) * 2f
                                lineTo(cx - 1.2.dp.toPx() + 6.4.dp.toPx() * t, cy + 3.2.dp.toPx() - 7.2.dp.toPx() * t * 0.9f)
                            }
                        }
                        drawPath(path, labelColor, style = checkStroke)
                    } else {
                        // 播放三角（小号，放在环里）
                        val tri = Path().apply {
                            moveTo(w * 0.43f, w * 0.32f)
                            lineTo(w * 0.68f, w * 0.50f)
                            lineTo(w * 0.43f, w * 0.68f)
                            close()
                        }
                        drawPath(
                            tri,
                            tintColor,
                            style = Stroke(width = 1.6.dp.toPx(), join = StrokeJoin.Round),
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    if (hint) "按住不放" else label,
                    style = AppType.button,
                    color = labelColor,
                    maxLines = 1,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "长按",
                    style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = Ink.accentText,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .background(Ink.tint.copy(alpha = 0.12f))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                )
            }
        }
    }
}
