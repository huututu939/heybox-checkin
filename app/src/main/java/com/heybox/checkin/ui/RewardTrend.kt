package com.heybox.checkin.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.dayKey
import com.heybox.checkin.ui.theme.AppRadius
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import kotlin.math.abs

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
    /** 每日趋势对应的日期文案（和 [points] 一一对应）；余额趋势没有。 */
    val labels: List<String>? = null,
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
    // vivo 社区：每天签到领到的积分
    Platform.VIVO -> dailyTrend(history, 30, "每日积分") { it.rewards["points"] }
    // 再漫画：每天签到领到的积分
    Platform.ZAIMANHUA -> dailyTrend(history, 30, "每日积分") { it.rewards["points"] }
    // 起点读书：点币是余额，画折线
    Platform.QIDIAN -> balanceTrend(history, "点币余额 · 近一年") { it.balance }
    // 百度网盘：积分是余额，画折线；老记录没有余额就退回每日成长值
    Platform.BAIDUPAN -> balanceTrend(history, "积分余额 · 近一年") { it.balance }
        ?: dailyTrend(history, 30, "每日成长值") { it.rewards["growth"] }
    // WorkBuddy：积分余额折线；老记录没有余额就退回每日积分
    Platform.WORKBUDDY -> balanceTrend(history, "积分余额 · 近一年") { it.balance }
        ?: dailyTrend(history, 30, "每日积分") { it.rewards["credit"] }
    // OPPO商城：积分余额折线；老记录没有余额就退回每日积分
    Platform.OPPO -> balanceTrend(history, "积分余额 · 近一年") { it.balance }
        ?: dailyTrend(history, 30, "每日积分") { it.rewards["points"] }
    // 自定义配方不进走势图
    Platform.CUSTOM -> null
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
    val dates = (0 until days).map { index -> today.minusDays((days - 1 - index).toLong()) }
    val points = dates.map { date ->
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
        labels = dates.map { "${it.monthValue} 月 ${it.dayOfMonth} 日" },
    )
}

/** 走势图那张卡。 */
@Composable
internal fun RewardTrendCard(trend: RewardTrend) {
    var picked by remember(trend) { mutableStateOf<Int?>(null) }
    val shownValue = picked?.let { trend.points.getOrNull(it) } ?: trend.value
    val shownNote = picked?.let { trend.labels?.getOrNull(it) ?: "第 ${it + 1} 天" } ?: trend.note
    val valuePop = rememberPopScale(shownValue, amplitude = 0.07f)
    Spacer(Modifier.height(14.dp))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(AppRadius.Hero, raised = true)
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Column {
                Text(trend.title, style = AppType.sectionLabel, color = Ink.ink2)
                Spacer(Modifier.height(2.dp))
                Text(
                    shownValue.toString(),
                    style = AppType.keyWord,
                    color = Ink.ink,
                    modifier = Modifier.graphicsLayer {
                        scaleX = valuePop.value
                        scaleY = valuePop.value
                    },
                )
            }
            if (picked == null) {
                trend.delta?.let { delta ->
                    Text(
                        if (delta >= 0) "+$delta" else "$delta",
                        style = AppType.rowValue,
                        color = Ink.ink2,
                    )
                }
            }
            shownNote?.let {
                Text(it, style = AppType.rowSub, color = Ink.ink2)
            }
        }
        Spacer(Modifier.height(12.dp))
        if (trend.asBars) {
            BarChart(
                values = trend.points,
                picked = picked,
                onPick = { picked = it },
            )
        } else {
            LineChart(trend.points)
        }
    }
}

/** 折线：余额走势。琥珀实线 + 柔光面积，末点是白环琥珀 now 点。 */
@Composable
private fun LineChart(values: List<Long>) {
    val line = Ink.tint
    val glow = Ink.glow
    val fillTop = glow.copy(alpha = 0.42f)
    val disc = if (Ink.isDark) Ink.surface else Color.White
    val min = values.minOrNull() ?: 0L
    val max = values.maxOrNull() ?: 0L
    val span = (max - min).coerceAtLeast(1L)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .semantics {
                contentDescription = "近 ${values.size} 天余额走势，最低 $min，最高 $max"
            },
    ) {
        val stepX = size.width / (values.size - 1).coerceAtLeast(1)
        // 上下各留 5dp，避免圆角笔触与 now 点被裁掉
        val inset = 5.dp.toPx()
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
            style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        // 起点：空心小圆
        val first = points.first()
        drawCircle(disc, radius = 3.5.dp.toPx(), center = first)
        drawCircle(line, radius = 3.5.dp.toPx(), center = first, style = Stroke(width = 1.5.dp.toPx()))
        // 末点（now）：光晕 + 白盘 + 琥珀点
        val last = points.last()
        drawCircle(glow.copy(alpha = 0.55f), radius = 14.dp.toPx(), center = last)
        drawCircle(disc, radius = 5.5.dp.toPx(), center = last)
        drawCircle(line, radius = 2.6.dp.toPx(), center = last)
    }
}

/** 选中哪根柱：x 落进哪一格就是哪根。 */
internal fun barIndexAt(x: Float, width: Float, count: Int): Int {
    if (count <= 0 || width <= 0f) return -1
    return (x / (width / count)).toInt().coerceIn(0, count - 1)
}

/**
 * 柱子重排时这一根的进度：从选中柱向两边错开，最多晚 32%。
 *
 * [progress] 是 0→1 的总进度。
 */
internal fun barMorphProgress(progress: Float, index: Int, picked: Int?, count: Int): Float {
    if (count <= 1) return progress.coerceIn(0f, 1f)
    val origin = picked ?: (count - 1) / 2
    val maxDist = maxOf(origin, count - 1 - origin).coerceAtLeast(1)
    val dist = abs(index - origin)
    val delay = 0.32f * dist / maxDist
    return ((progress - delay) / (1f - 0.32f)).coerceIn(0f, 1f)
}

/**
 * 柱状：每天一根。
 *
 * 值为 0 的那天留一个底色的小柱——空着才看得出哪天漏签。
 * 按住/左右拖动会选中离手指最近的那根：柱子加宽增亮、邻柱让位，
 * 松手 1.4 秒后回到合计。
 */
@Composable
private fun BarChart(values: List<Long>, picked: Int?, onPick: (Int?) -> Unit) {
    val scale = rememberMotionScale()
    val scope = rememberCoroutineScope()
    val ink = Ink.ink
    val accent = Ink.tint
    val empty = Ink.well
    val max = values.maxOrNull() ?: 0L
    val morph = remember { Animatable(1f) }
    val lens = remember { Animatable(0f) }
    var clearJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(values, scale) {
        if (scale <= 0f || values.isEmpty()) {
            morph.snapTo(1f)
            return@LaunchedEffect
        }
        morph.snapTo(0f)
        morph.animateTo(1f, Motion.springSpec(0.45f, 0.86f, scale))
    }
    LaunchedEffect(picked, scale) {
        if (scale <= 0f) {
            lens.snapTo(if (picked != null) 1f else 0f)
            return@LaunchedEffect
        }
        lens.animateTo(if (picked != null) 1f else 0f, Motion.springSpec(0.38f, 0.86f, scale))
    }

    val pickedNote = picked?.let { i ->
        values.getOrNull(i)?.let { v -> "，第 ${i + 1} 天 $v" }
    }.orEmpty()
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .semantics {
                contentDescription = "每日奖励柱状图，共 ${values.size} 天，最高 $max$pickedNote"
            }
            .pointerInput(values.size, scale) {
                val widthPx = size.width.toFloat()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    clearJob?.cancel()
                    onPick(barIndexAt(down.position.x, widthPx, values.size).takeIf { it >= 0 })
                    var lifted = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            lifted = true
                            break
                        }
                        change.consume()
                        onPick(barIndexAt(change.position.x, widthPx, values.size).takeIf { it >= 0 })
                    }
                    if (lifted) {
                        clearJob?.cancel()
                        clearJob = scope.launch {
                            val wait = if (scale <= 0f) 1400L else Motion.scaledMs(1400, scale).toLong()
                            delay(wait)
                            onPick(null)
                        }
                    }
                }
            },
    ) {
        if (values.isEmpty()) return@Canvas
        val n = values.size
        val slot = size.width / n
        // 柱子要细：30 根挤满宽度会糊成一堵墙，看不出哪天有值
        val baseBar = (slot * 0.45f).coerceAtMost(6.dp.toPx()).coerceAtLeast(1f)
        val inset = 3.dp.toPx()
        val usable = (size.height - inset * 2).coerceAtLeast(1f)
        val lensAmount = lens.value.coerceIn(0f, 1f)
        values.forEachIndexed { index, value ->
            val p = barMorphProgress(morph.value, index, picked, n)
            val ratio = if (max <= 0L) 0f else value.toFloat() / max
            val selected = picked == index
            var barWidth = baseBar * (1f + if (selected) 0.55f * lensAmount else 0f)
            val minH = if (value > 0L) 2.dp.toPx() else 1.dp.toPx()
            val barHeight = (usable * ratio * p).coerceAtLeast(minH * p)
            val gap = slot - barWidth
            var x = slot * index + gap / 2
            if (picked != null && !selected) {
                val dist = index - picked
                x += (if (dist > 0) 1f else -1f) *
                    (2.6.dp.toPx() / (1f + abs(dist) * 0.8f)).coerceAtMost(slot * 0.22f) * lensAmount
            }
            val alpha = when {
                value <= 0L -> 1f
                picked == null -> 0.55f
                selected -> 1f
                else -> 0.55f - 0.30f * lensAmount
            }
            val barColor = when {
                value <= 0L -> empty
                picked == index -> accent
                else -> ink
            }
            drawRoundRect(
                color = barColor.copy(alpha = alpha.coerceAtLeast(0.15f)),
                topLeft = Offset(x, inset + usable - barHeight),
                size = Size(barWidth, barHeight),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                    barWidth / 2f,
                    barWidth / 2f,
                ),
            )
        }
    }
}
