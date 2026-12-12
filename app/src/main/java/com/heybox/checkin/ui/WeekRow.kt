package com.heybox.checkin.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny

/**
 * 「最近七天」横向一排格子：完成 / 失败 / 没有记录。
 *
 * 账号详情页和旧的今日页共用同一套画法，所以放在这里而不是某个页面里。
 */
@Composable
internal fun WeekRow(cells: List<WeekCell>) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        cells.forEach { cell -> DayCell(cell) }
    }
}

@Composable
private fun DayCell(cell: WeekCell) {
    val accent = when (cell.state) {
        DayState.DONE -> Ink.success
        DayState.FAILED -> Ink.error
        DayState.SKIPPED, DayState.NONE -> Ink.muted
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(38.dp)) {
        Text(cell.weekday, style = MaterialTheme.typography.labelSmall, color = Ink.muted, fontSize = 10.sp)
        Spacer(Modifier.height(5.dp))
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    if (cell.today) Ink.success.copy(alpha = 0.14f)
                    else Ink.surface.copy(alpha = 0.5f),
                )
                .border(1.dp, if (cell.today) Ink.success.copy(alpha = 0.14f) else Ink.line, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            when (cell.state) {
                DayState.DONE -> MiniCheck(accent)
                DayState.SKIPPED, DayState.FAILED, DayState.NONE ->
                    Text("–", style = NumberTiny, color = accent.copy(alpha = 0.7f))
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(cell.monthDay, style = NumberTiny, color = Ink.muted, fontSize = 10.sp)
    }
}

@Composable
private fun MiniCheck(color: androidx.compose.ui.graphics.Color) {
    Canvas(Modifier.size(12.dp)) {
        val path = Path().apply {
            moveTo(size.width * 0.15f, size.height * 0.53f)
            lineTo(size.width * 0.42f, size.height * 0.8f)
            lineTo(size.width * 0.86f, size.height * 0.22f)
        }
        drawPath(
            path,
            color = color,
            style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/**
 * 走查用：假的下次执行时刻（明天 17:14）。
 *
 * preview_home 时首页要显示一个像样的「下次」时间，否则那一行是空的，
 * 排版对不对看不出来。
 */
internal fun previewNextRun(): Long = java.util.Calendar.getInstance().apply {
    add(java.util.Calendar.DAY_OF_YEAR, 1)
    set(java.util.Calendar.HOUR_OF_DAY, 17)
    set(java.util.Calendar.MINUTE, 14)
    set(java.util.Calendar.SECOND, 0)
    set(java.util.Calendar.MILLISECOND, 0)
}.timeInMillis
