package com.heybox.checkin.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.MonthDay
import com.heybox.checkin.data.MonthlyReport
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.buildMonthlyReport
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberSmall
import com.heybox.checkin.ui.theme.NumberStyle
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 记录页的进场编排：跟今天页同一套语言，只是内容不同。
 *
 * 汇总卡先落 → 完成率数上去 → 热力按周翻开 → 月报入口滑进来 →
 * 筛选条与记录行依次淡入。每一步都错开，不抢彼此的戏。
 */
private const val MonthCardStartMs = 120f

/** 热力格子：按周错开落。 */
private const val HeatStartMs = 240f
private const val HeatStepMs = 40f

/** 月报入口：最后滑进来。 */
private const val ReportEntryStartMs = 360f

/** 筛选条与记录行。 */
private const val ChipsStartMs = 280f
private const val RowsStartMs = 400f
private const val RowsStepMs = 28f

/**
 * 记录页：全部账号总览 + 单账号明细。
 *
 * 总览回答「这个月怎么样」，单账号回答「这一天到底发生了什么」。
 * 两个层级用同一套日历格子，不另造一套图表。
 */
@Composable
internal fun RecordsTab(
    accounts: List<AccountEntry>,
    dayStamp: Int,
    /** 每次执行结束 +1：停在记录页时也能立刻看到新记录 */
    refreshTick: Int = 0,
    previewHistory: Map<Platform, List<RunRecord>>? = null,
    onOpenAccount: (com.heybox.checkin.data.AccountRef) -> Unit,
    onOpenReport: () -> Unit = {},
    /** 「奖励未到账」那一行点进去直接开对账页。 */
    onOpenAudit: () -> Unit = {},
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var selected by remember { mutableStateOf<com.heybox.checkin.data.AccountRef?>(null) }
    var dayDetail by remember { mutableStateOf<WeekCell?>(null) }
    val scroll = rememberLazyListState()
    // 进场编排：跟今天页同一套语言——完成率数上去、热力像日历一样翻开。
    val scale = rememberMotionScale()
    val stage = rememberEnterStage(scale)

    // 全部账号：每个账号今天与本月完成情况
    val now = remember(dayStamp) { System.currentTimeMillis() }
    // 全部账号的历史：整年 JSON 有几百 KB，解析要放在后台。
    // 缓存命中时先显示缓存（不闪），后台解析完再换新的。
    val histories by produceState(
        accounts.associate { entry ->
            entry.ref to if (previewHistory != null) {
                // 走查数据按平台分开造：要看的正是「这个平台自己的口径」
                previewHistory[entry.platform].orEmpty()
            } else {
                AccountRegistry.cachedHistory(context, entry.ref).orEmpty()
            }
        },
        accounts, dayStamp, refreshTick, previewHistory,
    ) {
        if (previewHistory == null) {
            value = withContext(Dispatchers.IO) {
                accounts.associate { entry -> entry.ref to AccountRegistry.history(context, entry.ref) }
            }
        }
    }
    val selectedEntry = selected?.let { ref -> accounts.firstOrNull { it.ref == ref } }

    // 本月汇总：完成率、热力、未到账天数，都从同一份历史算出来。
    // 以前这些只在月报页里，而月报入口只是记录页右上角一个 12sp 的小字。
    val report = remember(histories, accounts, dayStamp, refreshTick) {
        val base = java.time.LocalDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(now),
            LocalZone,
        )
        buildMonthlyReport(accounts, histories, base.year, base.monthValue, now)
    }

    // 选中某个账号时的月历与走势：先算好，列表项里只管画。
    // （remember 只能在 @Composable 的作用域里调，列表项内部不行。）
    val selectedHistory = selectedEntry?.let { histories[it.ref].orEmpty() } ?: emptyList()
    val selectedMonths = remember(selectedHistory, dayStamp, refreshTick) {
        if (selectedEntry == null) emptyList()
        else monthGrids(selectedHistory, now, com.heybox.checkin.data.SessionStore.HISTORY_DAYS)
    }
    var month by remember(selectedMonths) { mutableStateOf(selectedMonths.firstOrNull()?.monthKey) }
    val selectedGrid = selectedMonths.firstOrNull { it.monthKey == month } ?: selectedMonths.firstOrNull()
    val selectedSummary = remember(selectedGrid) { monthSummary(selectedGrid?.days.orEmpty()) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 20.dp, end = 20.dp, top = 6.dp),
        state = scroll,
    ) {
        item(key = "title") {
            Column(
                modifier = Modifier.graphicsLayer {
                    // 标题层：最先落下来
                    val p = stageAt(stage.value, 0f, 0, 0f, EnterTimeline.TitleMs.toFloat())
                    alpha = p
                    translationY = (1f - p) * -10.dp.toPx()
                },
            ) {
                Text(
                    "记录",
                    style = MaterialTheme.typography.headlineMedium,
                    color = Ink.ink,
                    fontSize = 22.sp,
                )
                // 选中某个账号时在标题下留个名字：筛选条会横向滚走，选中态可能不在屏幕上
                selectedEntry?.let { entry ->
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "${entry.platform.label} · ${entry.label}",
                        style = NumberTiny,
                        color = Ink.muted,
                        fontSize = 11.sp,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        item(key = "month") {
            MonthSummaryCard(
                report = report,
                onOpenAudit = onOpenAudit,
                onOpenReport = onOpenReport,
                stage = stage,
            )
            Spacer(Modifier.height(6.dp))
        }

        item(key = "chips") {
            // 账号筛选：横向一排，选中哪个看哪个
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        val p = stageAt(
                            stage.value,
                            ChipsStartMs,
                            0,
                            0f,
                            DropMs.toFloat(),
                        )
                        alpha = p
                        translationY = (1f - p) * 8.dp.toPx()
                    }
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    label = "全部账号",
                    selected = selected == null,
                    onClick = { selected = null },
                )
                accounts.forEach { entry ->
                    // 只写账号名的话，两个同名账号分不出谁是谁：
                    // 前面挂平台图标，同平台再撞名就加个序号。
                    val sameLabel = accounts.count { it.label == entry.label }
                    val order = accounts.indexOfFirst { it.label == entry.label && it.ref == entry.ref } + 1
                    FilterChip(
                        label = if (sameLabel > 1) "${entry.label} · $order" else entry.label,
                        selected = selected == entry.ref,
                        onClick = { selected = entry.ref },
                        leading = { PlatformMark(entry.platform) },
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        if (selectedEntry == null) {
            // 总览：每个账号一行，本月完成天数与最近一次结果
            itemsIndexed(
                items = accounts,
                key = { _, entry -> entry.ref.id },
            ) { index, entry ->
                if (index > 0) Spacer(Modifier.height(10.dp))
                val history = histories[entry.ref].orEmpty()
                // 这里写的是「本月完成」，就得按整月算，不能用最近 7 天
                val cells = remember(history, dayStamp, refreshTick) {
                    currentMonthCells(history, now)
                }
                val summary = remember(cells) { monthSummary(cells) }
                OverviewRow(
                    entry = entry,
                    done = summary.done,
                    failed = summary.failed,
                    last = history.firstOrNull(),
                    onClick = { onOpenAccount(entry.ref) },
                    modifier = Modifier.graphicsLayer {
                        // 记录行依次淡入上移
                        val p = stageAt(
                            stage.value,
                            RowsStartMs,
                            index,
                            RowsStepMs,
                            DropMs.toFloat(),
                        )
                        alpha = p
                        translationY = (1f - p) * 10.dp.toPx()
                    },
                )
            }
            if (accounts.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "还没有账号",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Ink.muted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
        } else {
            item(key = "summary") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Text(
                        "本月完成 ${selectedSummary.done} 天",
                        style = MaterialTheme.typography.titleMedium,
                        color = Ink.ink,
                        fontSize = 15.sp,
                    )
                    if (selectedSummary.failed > 0) {
                        Text(
                            "${selectedSummary.failed} 天失败",
                            style = NumberTiny,
                            color = Ink.error,
                            fontSize = 12.sp,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            item(key = "grid") {
                MonthGrid(
                    grid = selectedGrid,
                    onSelect = { dayDetail = it },
                )
            }
            // 这个账号攒下来的东西：
            // 有余额的画余额线（小黑盒 H 币、B 站 B 币），其余画每天拿到多少。
            rewardTrend(selectedEntry.platform, selectedHistory)?.let { trend ->
                item(key = "trend") {
                    RewardTrendCard(trend)
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
        // 底栏是浮在内容上面的玻璃：留白放在列表末尾（而不是列表容器的 padding），
        // 这样内容才能滑到栏底下去——那正是玻璃该有的样子。
        item(key = "tail") { Spacer(Modifier.height(TAB_BOTTOM)) }
    }

    dayDetail?.let { cell ->
        GlassDialog(onDismissRequest = { dayDetail = null }) {
            DialogTitle("${cell.month}月${cell.day}日")
            Spacer(Modifier.height(6.dp))
            DialogBody(
                buildString {
                    append(
                        when (cell.state) {
                            DayState.DONE -> "已完成"
                            DayState.SKIPPED -> "当天已由其它入口完成"
                            DayState.FAILED -> "没有签上"
                            DayState.NONE -> "没有记录"
                        },
                    )
                    cell.time?.let { append(" · $it") }
                },
            )
            // 明细：各平台自己的口径，一行一项。
            // 小黑盒是经验/盒币/电池，别的平台是它自己的收益（经验、成长值、果豆…）。
            // 摘要里明细之外的信息（失败几个吧、游戏名单、奖励物品）跟着摘要走；
            // 失败时摘要就是错误文案，别和下面的原因重复。
            RewardRows.lines(cell.platform, cell)
                .filter { cell.error.isNullOrBlank() || it.detail }
                .forEach { line ->
                    Spacer(Modifier.height(4.dp))
                    DialogBody(line.text, color = if (line.detail) Ink.ink else Ink.muted)
                }
            if (cell.signUnpaid) {
                Spacer(Modifier.height(4.dp))
                DialogBody("签到奖励暂未入账", color = Ink.accent)
            }
            cell.error?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(4.dp))
                DialogBody(it, color = Ink.error)
            }
            DialogActions(
                primary = "关闭",
                onPrimary = { dayDetail = null },
                secondary = null,
            )
        }
    }
}

/**
 * 首屏的「本月」汇总卡：完成率 + 本月热力 + 两个出口。
 *
 * 以前这些结论只在月报页里，而月报入口是记录页右上角一个 12sp 的小字链接，
 * 想看「这个月怎么样」得先找到那个小字。现在首屏直接给结论，
 * 月报入口也摆在这张卡里，不另开一条细线。
 */
@Composable
private fun MonthSummaryCard(
    report: MonthlyReport,
    onOpenAudit: () -> Unit,
    onOpenReport: () -> Unit,
    stage: Animatable<Float, AnimationVector1D>? = null,
) {
    Card(
        modifier = Modifier.graphicsLayer {
            // 汇总卡落下来，里面才有东西可数
            val st = stage
            if (st != null) {
                val p = stageAt(st.value, MonthCardStartMs, 0, 0f, DropMs.toFloat())
                val frame = dropFrameAt(p)
                alpha = (p / 0.42f).coerceAtMost(1f)
                translationY = frame.lift.dp.toPx()
                scaleX = frame.scaleX
                scaleY = frame.scaleY
            }
        },
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.width(92.dp)) {
                if (report.isEmpty) {
                    Text(
                        "—",
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                } else {
                    // 完成率从 0 数到位：到位那一下有咔哒感
                    RollingNumber(
                        value = report.rate,
                        delayMs = EnterTimeline.NumberStartMs,
                        durationMs = EnterTimeline.NumberMs,
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                        suffix = "%",
                    )
                }
                Text(
                    "本月完成率",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.sp,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "签到 ${report.completed} 次",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.sp,
                )
                Text(
                    "失败 ${report.failed} 次",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.sp,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                MiniMonthHeat(report, stage)
                Spacer(Modifier.height(6.dp))
                Text(
                    "${report.month} 月 · 已完成的日子",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.sp,
                )
            }
        }
        if (report.unpaid > 0) {
            HorizontalDivider(color = Ink.line, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onOpenAudit),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(Ink.error),
                )
                Spacer(Modifier.width(9.dp))
                Text(
                    "奖励未到账 ${report.unpaid} 天",
                    style = MaterialTheme.typography.titleMedium,
                    color = Ink.ink,
                    fontSize = 14.sp,
                )
                Spacer(Modifier.weight(1f))
                Text("›", color = Ink.muted, fontSize = 16.sp)
            }
        }
        HorizontalDivider(color = Ink.line, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    // 月报入口最后滑进来：它是这张卡上唯一的出口，得让人看见
                    val st = stage
                    if (st != null) {
                        val p = stageAt(st.value, ReportEntryStartMs, 0, 0f, DropMs.toFloat())
                        alpha = p
                        translationY = (1f - p) * 10.dp.toPx()
                    }
                }
                .clickable(role = Role.Button, onClick = onOpenReport),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RowIcon(RowGlyph.Document, iconSize = 18.dp)
            Spacer(Modifier.width(11.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "${report.month} 月月报",
                    style = MaterialTheme.typography.titleMedium,
                    color = Ink.ink,
                    fontSize = 14.sp,
                )
                Text(
                    "平台分布与分享长图",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.sp,
                )
            }
            Text("›", color = Ink.muted, fontSize = 16.sp)
        }
    }
}

/** 本月的热力格子：只画状态，不写数字——概览要的是一眼看全，不是逐格读。 */
@Composable
private fun MiniMonthHeat(
    report: MonthlyReport,
    stage: Animatable<Float, AnimationVector1D>? = null,
) {
    if (report.days.isEmpty()) {
        Text(
            "这个月还没有记录",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.sp,
        )
        return
    }
    val offset = mondayIndex(report.year, report.month, 1)
    val cells = List<MonthDay?>(offset) { null } + report.days
    Column {
        Row(modifier = Modifier.fillMaxWidth()) {
            listOf("一", "二", "三", "四", "五", "六", "日").forEach {
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = Ink.muted,
                    fontSize = 9.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        // 按周错开落：像日历一页一页翻过去。
        // 按格子逐个来要 3 秒，太拖。
        cells.chunked(7).forEachIndexed { week, days ->
            Row(modifier = Modifier.fillMaxWidth()) {
                days.forEach { day ->
                    if (day == null) {
                        Spacer(Modifier.weight(1f))
                    } else {
                        MiniHeatDay(day, Modifier.weight(1f), stage, week)
                    }
                }
                repeat(7 - days.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun MiniHeatDay(
    day: MonthDay,
    modifier: Modifier = Modifier,
    stage: Animatable<Float, AnimationVector1D>? = null,
    week: Int = 0,
) {
    val fill = when {
        day.failed > 0 -> Ink.error.copy(alpha = 0.18f)
        day.done + day.skipped > 0 && day.missed == 0 -> Ink.success.copy(alpha = 0.24f)
        day.done + day.skipped > 0 -> Ink.accent.copy(alpha = 0.18f)
        else -> Color.Transparent
    }
    Box(
        modifier = modifier
            .padding(1.5.dp)
            .aspectRatio(1f)
            .graphicsLayer {
                val st = stage
                if (st != null) {
                    val p = stageAt(st.value, HeatStartMs, week, HeatStepMs, DropMs.toFloat())
                    val frame = dropFrameAt(p, distance = 8f)
                    alpha = (p / 0.42f).coerceAtMost(1f)
                    translationY = frame.lift.dp.toPx()
                    scaleX = frame.scaleX
                    scaleY = frame.scaleY
                }
            }
            .clip(RoundedCornerShape(5.dp))
            .background(fill),
    )
}

/** 筛选胶囊前面的平台标记：同名账号靠它分辨。 */
@Composable
private fun PlatformMark(platform: Platform) {
    val tint = platform.tint()
    Box(
        modifier = Modifier
            .size(16.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(tint.copy(alpha = 0.18f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            platform.label.take(1),
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * 当前自然月的格子，用于「本月完成 N 天」的统计。
 *
 * 只要当月：以前摊满 365 天再过滤，十几个账号就是一万多格白算——
 * 而这一格是每个账号都要算一遍的。
 */
internal fun currentMonthCells(history: List<RunRecord>, now: Long): List<WeekCell> {
    val base = java.time.LocalDateTime.ofInstant(
        java.time.Instant.ofEpochMilli(now),
        LocalZone,
    )
    val today = base.toLocalDate()
    return weekCellsFrom(history, today.withDayOfMonth(1), today.dayOfMonth, base)
}

/** 总览里的一行：一个账号本月做了多少天、最近一次结果。 */
@Composable
private fun OverviewRow(
    entry: AccountEntry,
    done: Int,
    failed: Int,
    last: RunRecord?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .glass(20.dp, raised = false)
            .clickable(onClick = onClick, role = Role.Button)
            .padding(horizontal = 15.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlatformIcon(platform = entry.platform, iconSize = 32, description = entry.platform.label)
        Spacer(Modifier.width(11.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                entry.label,
                style = MaterialTheme.typography.titleMedium,
                color = Ink.ink,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                when {
                    last == null -> "还没有记录"
                    last.error != null -> last.error
                    last.summary != null -> last.summary
                    last.signed -> "最近一次已完成"
                    else -> "最近一次未完成"
                },
                style = NumberTiny,
                color = if (last?.error != null) Ink.error else Ink.muted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                "$done 天",
                style = NumberSmall,
                color = if (done > 0) Ink.ink else Ink.muted,
                fontSize = 14.sp,
            )
            if (failed > 0) {
                Spacer(Modifier.height(2.dp))
                Text(
                    "失败 $failed",
                    style = NumberTiny,
                    color = Ink.error,
                    fontSize = 11.sp,
                )
            }
        }
    }
}

/** 一个月的日历格子：颜色就是状态。 */
@Composable
private fun MonthGrid(grid: MonthGrid?, onSelect: (WeekCell) -> Unit) {
    if (grid == null) {
        Text(
            "还没有记录",
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.muted,
            fontSize = 13.sp,
        )
        return
    }
    val weekHeader = listOf("一", "二", "三", "四", "五", "六", "日")
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 14.dp, vertical = 16.dp),
    ) {
        Text(
            grid.label,
            style = MaterialTheme.typography.titleMedium,
            color = Ink.ink,
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
        )
        Spacer(Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            weekHeader.forEach { label ->
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = Ink.muted,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        grid.cells.chunked(7).forEach { week ->
            Row(modifier = Modifier.fillMaxWidth()) {
                week.forEach { cell ->
                    if (cell == null) {
                        Spacer(Modifier.weight(1f))
                    } else {
                        GridDay(cell = cell, onClick = { onSelect(cell) }, modifier = Modifier.weight(1f))
                    }
                }
                repeat(7 - week.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun GridDay(cell: WeekCell, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val fill = when (cell.state) {
        DayState.DONE -> Ink.success.copy(alpha = 0.18f)
        DayState.SKIPPED -> Ink.accent.copy(alpha = 0.16f)
        DayState.FAILED -> Ink.error.copy(alpha = 0.16f)
        DayState.NONE -> Color.Transparent
    }
    val numberColor = when (cell.state) {
        DayState.DONE -> Ink.success
        DayState.SKIPPED -> Ink.ink.copy(alpha = 0.55f)
        DayState.FAILED -> Ink.error
        DayState.NONE -> Ink.muted.copy(alpha = 0.45f)
    }
    Column(
        modifier = modifier
            .padding(2.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(fill)
            .clickable(enabled = cell.state != DayState.NONE, onClick = onClick)
            .padding(vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            cell.day.toString(),
            style = NumberTiny,
            color = numberColor,
            fontSize = 11.sp,
        )
        Spacer(Modifier.height(3.dp))
        Box(
            Modifier
                .size(3.dp)
                .clip(CircleShape)
                .background(if (cell.today) Ink.accent else Color.Transparent),
        )
    }
}
