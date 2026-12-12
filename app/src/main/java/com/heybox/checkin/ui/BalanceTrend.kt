package com.heybox.checkin.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass

/**
 * 全部历史（一年）的 H 币余额走势。
 *
 * 用余额而不是「每日经验」：经验是等级内进度，升级会归零，画出来是锯齿；
 * 余额是单调的，断签一眼就能看出来。
 *
 * 只有小黑盒有 H 币余额这套东西；其它平台的历史页不画这条线。
 */
@Composable
internal fun BalanceTrend(history: List<RunRecord>) {
    val points = remember(history) {
        history.filter { it.coin > 0 }.sortedBy { it.at }
    }
    if (points.size < 2) return

    val first = points.first().coin
    val last = points.last().coin
    val delta = last - first

    Spacer(Modifier.height(14.dp))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(RoundedCornerShape(24.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Column {
                Text("H 币余额 · 近一年", style = MaterialTheme.typography.labelSmall, color = Ink.muted)
                Spacer(Modifier.height(4.dp))
                Text(
                    last.toString(),
                    style = MaterialTheme.typography.headlineSmall,
                    color = Ink.ink,
                )
            }
            Text(
                if (delta >= 0) "+$delta" else "$delta",
                style = NumberTiny,
                color = if (delta >= 0) Ink.success else Ink.error,
                fontSize = 12.sp,
            )
        }
        Spacer(Modifier.height(10.dp))
        Sparkline(values = points.map { it.coin })
    }
}

@Composable
private fun Sparkline(values: List<Long>) {
    val line = Ink.accent
    val fillTop = Ink.accent.copy(alpha = 0.26f)
    val min = values.minOrNull() ?: 0L
    val max = values.maxOrNull() ?: 0L
    val span = (max - min).coerceAtLeast(1L)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
    ) {
        val stepX = size.width / (values.size - 1).coerceAtLeast(1)
        // 上下各留 3dp，避免圆角笔触被裁掉
        val inset = 3.dp.toPx()
        val usable = (size.height - inset * 2).coerceAtLeast(1f)
        val points = values.mapIndexed { index, value ->
            val ratio = (value - min).toFloat() / span
            Offset(
                x = stepX * index,
                y = inset + usable * (1f - ratio),
            )
        }
        val path = Path().apply {
            moveTo(points.first().x, points.first().y)
            points.drop(1).forEach { lineTo(it.x, it.y) }
        }
        val area = Path().apply {
            addPath(path)
            lineTo(points.last().x, size.height)
            lineTo(points.first().x, size.height)
            close()
        }
        drawPath(area, Brush.verticalGradient(listOf(fillTop, Color.Transparent)))
        drawPath(
            path,
            color = line,
            style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawCircle(line, radius = 2.6.dp.toPx(), center = points.last())
    }
}
