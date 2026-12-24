package com.heybox.checkin.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.dayKey
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass
import java.time.LocalDate

/**
 * 这个账号攒下来的东西，画成一张图。
 *
 * 小黑盒原来就有「H 币余额」这条线，其它平台没有——不是没数据，
 * 是没人去画。规则按「能攒什么」分两种：
 *
 * - **有余额的画折线**：小黑盒的 H 币、B 站的 B 币。余额是单调的，断签一眼就看出来。
 * - **其余画每日柱状**：贴吧每天签了几个吧、网易云每天多少成长值、杉果每天多少果豆……
 *   这些是「当天拿了多少」，不是余额，攒不成一条线，但每天一根柱子能看出哪天没签。
 */
internal data class RewardTrend(
    /** 卡片标题。 */
    val title: String,
    /** 大数字：余额型是期末余额，每日型是这段时间的合计。 */
    val value: Long,
    /** 期间变化（余额型才有）。 */
    val delta: Long? = null,
    /** 右侧的小字（每日型才有）。 */
    val note: String? = null,
    /** 按时间正序的数值。 */
    val points: List<Long>,
    /** true = 每日一根柱，false = 折线。 */
    val asBars: Boolean,
)

/**
 * 这个平台的走势图。
 *
 * 没有可画的数据时返回 null（界面就不显示这张卡）。
 */
internal fun rewardTrend(platform: Platform, history: List<RunRecord>): RewardTrend? = when (platform) {
    // 小黑盒：H 币余额（每天签到就发，是真余额）；没有余额就退回每日经验
    Platform.HEYBOX -> balanceTrend(history, "H 币余额 · 近一年") { it.coin }
        ?: dailyTrend(history, 30, "每日经验") { it.expDelta }
    // B 站：B 币余额；老记录没有余额就退回每日经验
    Platform.BILIBILI -> balanceTrend(history, "B 币余额 · 近一年") { it.balance }
        ?: dailyTrend(history, 30, "每日经验") { it.rewards["exp"] }
    // 其余：每天拿到多少
    Platform.TIEBA -> dailyTrend(history, 30, "每日签到吧数") { it.rewards["forums"] }
    Platform.NETEASE -> dailyTrend(history, 30, "每日成长值") { it.rewards["point"] }
    Platform.MIHOYO -> dailyTrend(history, 30, "每日签到角色") { it.rewards["signed"] }
    Platform.SKLAND -> dailyTrend(history, 30, "每日签到角色") { it.rewards["signed"] }
    Platform.KURO -> dailyTrend(history, 30, "每日签到游戏") { it.rewards["signed"] }
    Platform.SONKWO -> dailyTrend(history, 30, "每日果豆") { it.rewards["beans"] }
    Platform.WEIBO -> dailyTrend(history, 30, "每日签到超话") { it.rewards["signed"] }
    // 天翼云盘：每天签到领到的空间（MB）。已签过的那天接口自报数字含义不确定，不计入
    Platform.CLOUD189 -> dailyTrend(history, 30, "每日签到空间 MB") { it.rewards["bonus"] }
    // 什么值得买：金币是余额，画折线；老记录没有余额就退回每日积分
    Platform.SMZDM -> balanceTrend(history, "金币余额 · 近一年") { it.balance }
        ?: dailyTrend(history, 30, "每日积分") { it.rewards["points_add"] }
    // 夸克网盘：每天签到领到的空间（MB）
    Platform.QUARK -> dailyTrend(history, 30, "每日签到空间 MB") { it.rewards["bonus"] }
}

/** 余额走势：一条线，末点是现在的余额。 */
private fun balanceTrend(
    history: List<RunRecord>,
    title: String,
    value: (RunRecord) -> Long?,
): RewardTrend? {
    val points = history
        .mapNotNull { record -> value(record)?.let { record.at to it } }
        .filter { it.second > 0 }
        .sortedBy { it.first }
        .map { it.second }
    if (points.size < 2) return null
    val first = points.first()
    val last = points.last()
    return RewardTrend(
        title = title,
        value = last,
        delta = last - first,
        points = points,
        asBars = false,
    )
}

/**
 * 每日收益：最近 [days] 天每天一根柱子。
 *
 * 没有记录的那天算 0——柱子空着，正好看出哪天漏了。
 */
private fun dailyTrend(
    history: List<RunRecord>,
    days: Int,
    title: String,
    value: (RunRecord) -> Long?,
): RewardTrend? {
    val byDay = history.associateBy { dayKey(it.at) }
    val today = LocalDate.now()
    val points = (0 until days).map { index ->
        val date = today.minusDays((days - 1 - index).toLong())
        val key = date.year * 10000 + date.monthValue * 100 + date.dayOfMonth
        byDay[key]?.let(value) ?: 0L
    }
    val total = points.sum()
    if (total <= 0L) return null
    val activeDays = points.count { it > 0L }
    return RewardTrend(
        title = "$title · 近 $days 天",
        value = total,
        note = "签了 $activeDays 天",
        points = points,
        asBars = true,
    )
}

/** 走势图那张卡。 */
@Composable
internal fun RewardTrendCard(trend: RewardTrend) {
    Spacer(Modifier.height(14.dp))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Column {
                Text(trend.title, style = MaterialTheme.typography.labelSmall, color = Ink.muted)
                Spacer(Modifier.height(4.dp))
                Text(
                    trend.value.toString(),
                    style = MaterialTheme.typography.headlineSmall,
                    color = Ink.ink,
                )
            }
            trend.delta?.let { delta ->
                Text(
                    if (delta >= 0) "+$delta" else "$delta",
                    style = NumberTiny,
                    color = if (delta >= 0) Ink.success else Ink.error,
                    fontSize = 12.sp,
                )
            }
            trend.note?.let {
                Text(it, style = NumberTiny, color = Ink.muted, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        if (trend.asBars) BarChart(trend.points) else LineChart(trend.points)
    }
}

/** 折线：余额走势。线下面带一点渐变，末点是个小圆点。 */
@Composable
private fun LineChart(values: List<Long>) {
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

/**
 * 柱状：每天一根。
 *
 * 值为 0 的那天留一个底色的小柱——空着才看得出哪天漏签。
 */
@Composable
private fun BarChart(values: List<Long>) {
    val line = Ink.accent
    val empty = Ink.line
    val max = values.maxOrNull() ?: 0L

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
    ) {
        if (values.isEmpty()) return@Canvas
        val slot = size.width / values.size
        // 柱子要细：30 根挤满宽度会糊成一堵墙，看不出哪天有值
        val barWidth = (slot * 0.45f).coerceAtMost(6.dp.toPx()).coerceAtLeast(1f)
        val gap = slot - barWidth
        val inset = 3.dp.toPx()
        val usable = (size.height - inset * 2).coerceAtLeast(1f)
        values.forEachIndexed { index, value ->
            val x = slot * index + gap / 2
            val ratio = if (max <= 0L) 0f else value.toFloat() / max
            val barHeight = (usable * ratio).coerceAtLeast(if (value > 0) 2.dp.toPx() else 1.dp.toPx())
            drawRect(
                color = if (value > 0L) line else empty,
                topLeft = Offset(x, inset + usable - barHeight),
                size = Size(barWidth, barHeight),
            )
        }
    }
}
