package com.heybox.checkin.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.TextUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** 最多画几位数（记录页的数字不会超过 9999）。 */
private const val MaxDigits = 4

/** 每一位的初始错开时间（毫秒，从个位往高位排）。 */
internal const val WheelStepMs = 35

/** 数字轮上从当前位置滚到目标数字所需的新位置；方向跟着数值增减走。 */
internal fun nextWheelPosition(current: Float, targetDigit: Int, direction: Int): Float {
    val cur = (((current.roundToInt() % 10) + 10) % 10)
    val delta = if (direction >= 0) {
        (targetDigit - cur + 10) % 10
    } else {
        -((cur - targetDigit + 10) % 10)
    }
    return current + delta
}

/** 这一位还在滚多远 → 叠几个残影（0 = 停下来不叠）。 */
internal fun wheelGhostCount(distance: Float): Int = when {
    abs(distance) < 0.04f -> 0
    abs(distance) < 0.35f -> 1
    abs(distance) < 0.7f -> 2
    else -> 3
}

/**
 * 数字轮相邻两位的垂直间距。
 *
 * 可见窗的高度是 [layoutHeight] 与 1.12 倍字号的较大值；间距必须比它再宽一点，
 * 否则停住时上一位的底部和下一位的顶部会从窗口上下露出来——系统字体行高比字号
 * 大很多时（例如小米字体）尤其明显。
 */
internal fun wheelPitch(fontPx: Float, layoutHeight: Float): Float {
    val window = maxOf(layoutHeight, fontPx * 1.12f)
    return maxOf(fontPx * 1.02f, window + fontPx * 0.04f)
}

/**
 * 滚动数字：按位画数字轮，个位先滚、高位依次晚 35ms；滚动时沿速度方向叠残影。
 *
 * [startDelayMs] 非空时首次进场从 0 数到位（和原来的 [RollingNumber] 一样）；
 * 为 null 首次直接显示目标值，之后值变化才滚。系统动画倍率为 0 时直接到位。
 */
@Composable
internal fun OdometerNumber(
    value: Int,
    style: TextStyle,
    color: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    suffix: String = "",
    startDelayMs: Long? = null,
) {
    val scale = rememberMotionScale()
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val fsPx = with(density) { fontSize.toPx() }
    val text = value.toString()
    val count = text.length.coerceIn(1, MaxDigits)
    // 数字按调用方给的字号画：以前只改了 pitch 和后缀，数字本体一直用 style 自带的字号，
    // 30sp/34sp 的调用点会出现数字比旁边文字小一号。
    val digitStyle = remember(style, color, fontSize) {
        style.copy(color = color, fontSize = fontSize, lineHeight = fontSize * 1.05f)
    }
    val digitLayouts = remember(digitStyle) {
        (0..9).map { measurer.measure(it.toString(), digitStyle) }
    }
    val sampleLayout = remember(digitStyle, count) {
        measurer.measure("0".repeat(count), digitStyle)
    }
    val layoutHeight = sampleLayout.size.height.toFloat()
    val canvasHeight = sampleLayout.size.height.coerceAtLeast((fsPx * 1.12f).roundToInt())
    val pitch = wheelPitch(fsPx, layoutHeight)
    val columnWidth = sampleLayout.size.width.toFloat() / count

    val reels = remember { List(MaxDigits) { Animatable(0f) } }
    val wheelSpec = remember(scale) { MotionToken.Settle.spec<Float>(scale) }
    var lastValue by remember { mutableStateOf(if (startDelayMs != null && scale > 0f) 0 else value) }
    var first by remember { mutableStateOf(true) }

    fun digitAt(v: Int, place: Int): Int {
        var n = v
        repeat(place) { n /= 10 }
        return n % 10
    }

    LaunchedEffect(value, startDelayMs, scale) {
        suspend fun snapAll(v: Int) {
            for (p in 0 until MaxDigits) reels[p].snapTo(digitAt(v, p).toFloat())
        }
        if (first) {
            first = false
            if (startDelayMs != null && scale > 0f) {
                snapAll(0)
                delay(startDelayMs.coerceAtLeast(0L))
            } else {
                snapAll(value)
                lastValue = value
                return@LaunchedEffect
            }
        }
        if (scale <= 0f) {
            snapAll(value)
            lastValue = value
            return@LaunchedEffect
        }
        val direction = if (value >= lastValue) 1 else -1
        val target = value
        for (p in 0 until MaxDigits) {
            val targetDigit = digitAt(target, p)
            val newPos = nextWheelPosition(reels[p].value, targetDigit, direction)
            if (abs(newPos - reels[p].value) < 0.001f) continue
            launch {
                delay(Motion.scaledMs(p * WheelStepMs, scale).toLong())
                reels[p].animateTo(newPos, wheelSpec)
            }
        }
        lastValue = target
    }

    Row(
        modifier = modifier.semantics { contentDescription = "$value$suffix" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(
            modifier = Modifier
                .width(with(density) { sampleLayout.size.width.toDp() })
                .height(with(density) { canvasHeight.toDp() }),
        ) {
            val h = size.height
            val centerY = h / 2f
            for (col in 0 until count) {
                val place = count - 1 - col
                val reel = reels[place]
                val pos = reel.value
                val x = columnWidth * col
                val targetPos = reel.targetValue
                val dir = if (targetPos >= pos) 1f else -1f
                val dist = targetPos - pos
                val ghosts = wheelGhostCount(dist)
                clipRect(left = x, top = 0f, right = x + columnWidth, bottom = h) {
                    // 残影：沿运动反方向叠几份淡的，等效运动模糊
                    for (g in ghosts downTo 1) {
                        val p = pos - dir * 0.075f * g
                        drawWheelColumn(digitLayouts, p, x, columnWidth, centerY, pitch, h, alpha = 0.11f)
                    }
                    drawWheelColumn(digitLayouts, pos, x, columnWidth, centerY, pitch, h, alpha = 1f)
                }
            }
        }
        if (suffix.isNotEmpty()) {
            Text(text = suffix, style = style, color = color, fontSize = fontSize)
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawWheelColumn(
    layouts: List<androidx.compose.ui.text.TextLayoutResult>,
    pos: Float,
    colX: Float,
    colWidth: Float,
    centerY: Float,
    pitch: Float,
    height: Float,
    alpha: Float,
) {
    val base = kotlin.math.floor(pos).toInt()
    for (k in base - 1..base + 2) {
        val digit = ((k % 10) + 10) % 10
        val layout = layouts[digit]
        val y = centerY + (k - pos) * pitch - layout.size.height / 2f
        if (y > height || y + layout.size.height < 0f) continue
        val x = colX + (colWidth - layout.size.width) / 2f
        drawText(
            textLayoutResult = layout,
            topLeft = Offset(x, y),
            alpha = alpha,
        )
    }
}
