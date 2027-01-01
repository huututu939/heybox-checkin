package com.heybox.checkin.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 胶囊提示的种类：只影响左边的小图形和颜色。 */
internal enum class ToastKind { Ok, Info, Error, Achievement }

internal data class ToastMessage(
    val id: Long,
    val text: String,
    val kind: ToastKind,
    /** 停留多久后自己收起（毫秒）；测试里调长，免得断言前就被收走。 */
    val holdMs: Int = ToastHoldMs,
)

/**
 * 胶囊提示的状态。
 *
 * 一次只显示一条：新消息直接顶掉旧的。宿主挂在 MainActivity 根层，
 * 所以在任何页面、任何弹窗上面都能看见；不参与 `hasDialogs`，
 * 不会逼页面后景整页录制。
 */
internal class ToastHost {
    var current by mutableStateOf<ToastMessage?>(null)
        private set

    private var seq = 0L

    fun show(text: String, kind: ToastKind, holdMs: Int = ToastHoldMs) {
        current = ToastMessage(++seq, text, kind, holdMs)
    }

    fun clear(id: Long) {
        if (current?.id == id) current = null
    }
}

/**
 * 非 Composable 的地方（例如 `openUrl`）也能发提示。
 *
 * 宿主不在时退回系统 Toast——正常前台不会走到，只是不让调用点崩。
 */
internal object ToastCenter {
    private var host: ToastHost? = null

    fun attach(value: ToastHost) {
        host = value
    }

    fun detach(value: ToastHost) {
        if (host === value) host = null
    }

    fun show(
        context: Context,
        message: String,
        kind: ToastKind = ToastKind.Info,
        holdMs: Int = ToastHoldMs,
    ) {
        val current = host
        if (current != null) {
            current.show(message, kind, holdMs)
        } else {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * 胶囊提示的宿主：Native 的深色半透明胶囊，从底部居中浮起。
 *
 * 2.4 秒后自己淡出；点一下或向下滑都能提前收起。
 */
@Composable
internal fun ToastOverlayHost(host: ToastHost, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 34.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        host.current?.let { message ->
            key(message.id) {
                ToastPill(
                    message = message,
                    onDone = { host.clear(message.id) },
                )
            }
        }
    }
}

@Composable
private fun ToastPill(message: ToastMessage, onDone: () -> Unit) {
    val scale = rememberMotionScale()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val startPx = with(density) { 20.dp.toPx() }
    val swipeDismissPx = with(density) { 24.dp.toPx() }

    val y = remember { Animatable(if (scale <= 0f) 0f else startPx) }
    val exitAlpha = remember { Animatable(1f) }
    val achievementPulse = remember { Animatable(1f) }
    var expanded by remember { mutableStateOf(scale <= 0f) }
    var dismissing by remember { mutableStateOf(false) }

    LaunchedEffect(message.id, message.kind) {
        if (message.kind != ToastKind.Achievement || scale <= 0f) return@LaunchedEffect
        achievementPulse.snapTo(0.72f)
        achievementPulse.animateTo(1.1f, MotionToken.Bounce.spec(scale))
        achievementPulse.animateTo(1f, MotionToken.Bounce.spec(scale))
    }

    suspend fun playExit() {
        if (dismissing) return
        dismissing = true
        if (scale > 0f) {
            y.animateTo(startPx, MotionToken.Sheet.spec(scale))
            exitAlpha.animateTo(0f, MotionToken.Control.spec(scale))
        }
        onDone()
    }

    LaunchedEffect(message.id) {
        if (scale > 0f) {
            y.animateTo(0f, MotionToken.Bounce.spec(scale))
            delay(Motion.scaledMs(110, scale).toLong())
        }
        expanded = true
    }
    LaunchedEffect(message.id) {
        val holdMs: Long = if (scale <= 0f) message.holdMs.toLong() else Motion.scaledMs(message.holdMs, scale).toLong()
        delay(holdMs)
        if (!dismissing) playExit()
    }

    val tint = when (message.kind) {
        ToastKind.Ok -> Ink.success
        ToastKind.Info -> Ink.tint
        ToastKind.Error -> Ink.error
        ToastKind.Achievement -> Ink.tint
    }
    val pillColor = if (Ink.isDark) Color(0xE62C2C30) else Color(0xDB111113)
    val textColor = Color.White
    val pillShape = androidx.compose.foundation.shape.RoundedCornerShape(percent = 50)
    Row(
        modifier = Modifier
            .graphicsLayer {
                translationY = y.value
                alpha = exitAlpha.value
            }
            .animateContentSize(MotionToken.Control.spec(scale))
            .shadow(
                10.dp,
                pillShape,
                clip = false,
                ambientColor = Color.Black.copy(alpha = 0.24f),
                spotColor = Color.Black.copy(alpha = 0.24f),
            )
            .clip(pillShape)
            .background(pillColor)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                scope.launch { playExit() }
            }
            .pointerInput(message.id, scale) {
                var dragTotal = 0f
                detectVerticalDragGestures(
                    onDragStart = { dragTotal = 0f },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        dragTotal += dragAmount
                        scope.launch { y.snapTo((y.value + dragAmount).coerceAtLeast(0f)) }
                    },
                    onDragEnd = {
                        scope.launch {
                            if (dragTotal > swipeDismissPx) {
                                playExit()
                            } else if (scale > 0f) {
                                y.animateTo(0f, MotionToken.Bounce.spec(scale))
                            }
                        }
                    },
                    onDragCancel = {
                        scope.launch { if (scale > 0f) y.animateTo(0f, MotionToken.Bounce.spec(scale)) else y.snapTo(0f) }
                    },
                )
            }
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        val isAchievement = message.kind == ToastKind.Achievement
        Box(
            modifier = Modifier
                .size(if (isAchievement) 22.dp else 18.dp)
                .graphicsLayer {
                    if (isAchievement) {
                        scaleX = achievementPulse.value
                        scaleY = achievementPulse.value
                    }
                }
                .clip(CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(if (isAchievement) 22.dp else 18.dp)) {
                if (isAchievement) {
                    drawCircle(tint.copy(alpha = 0.22f))
                    drawCircle(tint, radius = 0.78f * size.minDimension / 2f, style = Stroke(width = 1.5.dp.toPx()))
                } else {
                    drawCircle(color = tint.copy(alpha = 0.20f))
                }
                val stroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
                when (message.kind) {
                    ToastKind.Ok -> {
                        val path = Path().apply {
                            moveTo(size.width * 0.30f, size.height * 0.52f)
                            lineTo(size.width * 0.44f, size.height * 0.66f)
                            lineTo(size.width * 0.72f, size.height * 0.36f)
                        }
                        drawPath(path, tint, style = stroke)
                    }
                    ToastKind.Error -> {
                        drawLine(
                            color = tint,
                            start = Offset(size.width * 0.5f, size.height * 0.29f),
                            end = Offset(size.width * 0.5f, size.height * 0.54f),
                            strokeWidth = 1.7.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                        drawCircle(tint, radius = 0.95.dp.toPx(), center = Offset(size.width * 0.5f, size.height * 0.70f))
                    }
                    ToastKind.Info -> {
                        drawCircle(tint, radius = 0.95.dp.toPx(), center = Offset(size.width * 0.5f, size.height * 0.31f))
                        drawLine(
                            color = tint,
                            start = Offset(size.width * 0.5f, size.height * 0.45f),
                            end = Offset(size.width * 0.5f, size.height * 0.71f),
                            strokeWidth = 1.7.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                    ToastKind.Achievement -> {
                        val path = Path().apply {
                            moveTo(size.width * 0.33f, size.height * 0.51f)
                            lineTo(size.width * 0.45f, size.height * 0.64f)
                            lineTo(size.width * 0.69f, size.height * 0.37f)
                        }
                        drawPath(path, tint, style = stroke)
                    }
                }
            }
        }
        if (expanded) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = message.text,
                style = AppType.rowSub.copy(fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp),
                color = textColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private const val ToastHoldMs = 2400
