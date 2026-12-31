package com.heybox.checkin.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import com.heybox.checkin.data.ACHIEVEMENTS
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.AchievementStore
import com.heybox.checkin.data.AchievementStored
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * 记录页的进场编排时间线（毫秒，未按系统动画倍率缩放）。
 *
 * 汇总卡先落 → 完成率数上去 → 热力按周翻开 → 月报入口滑进来 →
 * 筛选胶囊与记录行依次跟上。每一项走自己的弹簧，不再共用一条进度线。
 */
private object RecordsMotion {
    const val WindowMs = 1600
    const val TitleStartMs = 0
    const val MonthCardStartMs = 70
    const val RateStartMs = 150
    const val HeatStartMs = 150
    const val HeatWeekStepMs = 48
    const val HeatColStepMs = 6
    const val ChipsStartMs = 240
    const val ChipStepMs = 30
    const val ReportEntryStartMs = 360
    const val RowsStartMs = 300
    const val RowStepMs = 38
}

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
    onOpenAchievements: () -> Unit = {},
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var selected by remember { mutableStateOf<com.heybox.checkin.data.AccountRef?>(null) }
    var dayDetail by remember { mutableStateOf<WeekCell?>(null) }
    val scroll = rememberLazyListState()
    // 进场：每项自己的弹簧 + 闸门决定延迟多久；每次切进这一页都从零播一遍
    val gate = rememberEnterGate(RecordsMotion.WindowMs)
    val bounce = rememberBounceOverscroll()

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
    val achievementStore = remember { AchievementStore(context) }
    val achievementStored by produceState<AchievementStored?>(null, refreshTick) {
        value = withContext(Dispatchers.IO) { achievementStore.stored() }
    }
    val selectedEntry = selected?.let { ref -> accounts.firstOrNull { it.ref == ref } }
    // 选中的账号被删掉后清掉筛选，别让筛选条停在「没有选中项」、也别让同槽位新账号意外命中
    LaunchedEffect(accounts) {
        val ref = selected
        if (ref != null && accounts.none { it.ref == ref }) selected = null
    }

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

    ProvideEnterGate(gate) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 20.dp, end = 20.dp, top = 6.dp),
        state = scroll,
        overscrollEffect = bounce,
    ) {
        item(key = "title") {
            val titleEnter = rememberEnter(key = "title", startMs = RecordsMotion.TitleStartMs)
            Column(
                modifier = Modifier.enterReveal(titleEnter, distance = 12.dp, fromScale = 0.99f),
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
            )
            Spacer(Modifier.height(6.dp))
        }

        item(key = "achievements") {
            val data = achievementStored
            val latest = data?.unlockedAt?.maxByOrNull { it.value }?.key
                ?.let { id -> ACHIEVEMENTS.firstOrNull { it.id == id } }
            AchievementEntryCard(
                unlocked = data?.unlockedAt?.size ?: 0,
                total = ACHIEVEMENTS.size,
                latest = latest,
                hasNew = data?.unlockedAt?.keys?.any { it !in data.seen } == true,
                onClick = onOpenAchievements,
            )
            Spacer(Modifier.height(14.dp))
        }

        item(key = "chips") {
            val chipsEnter = rememberEnter(key = "chips", startMs = RecordsMotion.ChipsStartMs)
            // 账号筛选：横向一排，选中哪个看哪个
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .enterReveal(chipsEnter, distance = 10.dp, fromScale = 0.98f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val allEnter = rememberEnter(key = "chip_all", startMs = RecordsMotion.ChipsStartMs)
                Box(Modifier.enterReveal(allEnter, distance = 10.dp, fromScale = 0.94f)) {
                    FilterChip(
                        label = "全部账号",
                        selected = selected == null,
                        onClick = { selected = null },
                    )
                }
                accounts.forEachIndexed { idx, entry ->
                    // 只写账号名的话，两个同名账号分不出谁是谁：
                    // 前面挂平台图标，同平台再撞名就加个序号。
                    val sameLabel = accounts.count { it.label == entry.label }
                    val order = accounts.indexOfFirst { it.label == entry.label && it.ref == entry.ref } + 1
                    val chipEnter = rememberEnter(
                        key = "chip_${entry.ref.id}",
                        startMs = RecordsMotion.ChipsStartMs,
                        stepMs = RecordsMotion.ChipStepMs,
                        index = idx + 1,
                    )
                    Box(Modifier.enterReveal(chipEnter, distance = 10.dp, fromScale = 0.94f)) {
                        FilterChip(
                            label = if (sameLabel > 1) "${entry.label} · $order" else entry.label,
                            selected = selected == entry.ref,
                            onClick = { selected = entry.ref },
                            leading = { PlatformMark(entry.platform) },
                        )
                    }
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
                val rowEnter = rememberEnter(
                    key = "row_${entry.ref.id}",
                    startMs = RecordsMotion.RowsStartMs,
                    stepMs = RecordsMotion.RowStepMs,
                    index = index,
                )
                OverviewRow(
                    entry = entry,
                    // 「由其它入口完成」的跳过也算完成，与月报/完成率口径一致
                    done = summary.done + summary.skipped,
                    failed = summary.failed,
                    last = history.firstOrNull(),
                    onClick = { onOpenAccount(entry.ref) },
                    modifier = Modifier.enterReveal(rowEnter, distance = 10.dp, fromScale = 0.98f),
                )
            }
            if (accounts.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "还没有账号 · 到「今天」页底部添加平台",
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "本月完成 ",
                            style = MaterialTheme.typography.titleMedium,
                            color = Ink.ink,
                            fontSize = 15.sp,
                        )
                        OdometerNumber(
                            value = selectedSummary.done + selectedSummary.skipped,
                            style = NumberSmall,
                            color = Ink.ink,
                            fontSize = 15.sp,
                        )
                        Text(
                            " 天",
                            style = MaterialTheme.typography.titleMedium,
                            color = Ink.ink,
                            fontSize = 15.sp,
                        )
                    }
                    if (selectedSummary.failed > 0) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OdometerNumber(
                                value = selectedSummary.failed,
                                style = NumberTiny,
                                color = Ink.error,
                                fontSize = 12.sp,
                            )
                            Text(
                                " 天失败",
                                style = NumberTiny,
                                color = Ink.error,
                                fontSize = 12.sp,
                            )
                        }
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
) {
    val cardEnter = rememberEnter(key = "month", startMs = RecordsMotion.MonthCardStartMs)
    val gate = LocalEnterGate.current
    val rateDelay = remember {
        gate?.consume("rate", RecordsMotion.RateStartMs)
    }
    val entryEnter = rememberEnter(key = "reportEntry", startMs = RecordsMotion.ReportEntryStartMs)
    val auditSource = remember { MutableInteractionSource() }
    val entrySource = remember { MutableInteractionSource() }
        Card(
            modifier = Modifier.enterReveal(cardEnter, distance = 22.dp, fromScale = 0.96f),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                // 最小宽度保持原布局；大字号下允许这列变宽，100% 和 % 才不会被右边裁掉
                Column(modifier = Modifier.widthIn(min = 92.dp)) {
                if (report.isEmpty) {
                    Text(
                        "—",
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                } else {
                    // 完成率从 0 数到位：到位那一下有咔哒感
                    OdometerNumber(
                        value = report.rate,
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                        suffix = "%",
                        startDelayMs = rateDelay,
                    )
                }
                Text(
                    "本月完成率",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.sp,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "签到 ",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.muted,
                        fontSize = 11.sp,
                    )
                    OdometerNumber(
                        value = report.completed,
                        style = NumberTiny,
                        color = Ink.muted,
                        fontSize = 11.sp,
                        startDelayMs = rateDelay,
                    )
                    Text(
                        " 次",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.muted,
                        fontSize = 11.sp,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "失败 ",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.muted,
                        fontSize = 11.sp,
                    )
                    OdometerNumber(
                        value = report.failed,
                        style = NumberTiny,
                        color = Ink.muted,
                        fontSize = 11.sp,
                        startDelayMs = rateDelay,
                    )
                    Text(
                        " 次",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.muted,
                        fontSize = 11.sp,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.End,
            ) {
                MiniMonthHeat(report)
                // 月报入口收成卡内一颗胶囊：仍在卡里，不再占一整行 + 一条分割线
                Row(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .enterReveal(entryEnter, distance = 10.dp, fromScale = 0.99f)
                        .pressScale(entrySource, pressedScale = 0.95f)
                        .clickable(interactionSource = entrySource, role = Role.Button, onClick = onOpenReport)
                        .padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .border(1.dp, Ink.line, RoundedCornerShape(999.dp))
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RowIcon(RowGlyph.Document, iconSize = 13.dp)
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "${report.month} 月月报",
                            color = Ink.ink,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.width(3.dp))
                        Text("›", color = Ink.muted, fontSize = 13.sp)
                    }
                }
            }
        }
        if (report.unpaid > 0) {
            HorizontalDivider(color = Ink.line, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .pressScale(auditSource, pressedScale = 0.98f)
                    .clickable(interactionSource = auditSource, role = Role.Button, onClick = onOpenAudit),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(Ink.error),
                )
                Spacer(Modifier.width(9.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "奖励未到账 ",
                        style = MaterialTheme.typography.titleMedium,
                        color = Ink.ink,
                        fontSize = 14.sp,
                    )
                    OdometerNumber(
                        value = report.unpaid,
                        style = NumberSmall,
                        color = Ink.ink,
                        fontSize = 14.sp,
                    )
                    Text(
                        " 天",
                        style = MaterialTheme.typography.titleMedium,
                        color = Ink.ink,
                        fontSize = 14.sp,
                    )
                }
                Spacer(Modifier.weight(1f))
                Text("›", color = Ink.muted, fontSize = 16.sp)
            }
        }
    }
}

/** 本月的热力格子：只画状态，不写数字——概览要的是一眼看全，不是逐格读。 */
@Composable
private fun MiniMonthHeat(report: MonthlyReport) {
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
        // 按格子逐个来要 3 秒，太拖；同一周内只再略微错开一点点。
        cells.chunked(7).forEachIndexed { week, days ->
            Row(modifier = Modifier.fillMaxWidth()) {
                days.forEachIndexed { col, day ->
                    if (day == null) {
                        Spacer(Modifier.weight(1f))
                    } else {
                        MiniHeatDay(day, Modifier.weight(1f), week, col)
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
    week: Int = 0,
    col: Int = 0,
) {
    val fill = when {
        day.failed > 0 -> Ink.error.copy(alpha = 0.18f)
        day.done + day.skipped > 0 && day.missed == 0 -> Ink.success.copy(alpha = 0.24f)
        day.done + day.skipped > 0 -> Ink.accent.copy(alpha = 0.18f)
        else -> Color.Transparent
    }
    val enter = rememberEnter(
        key = "heat_${day.day}",
        startMs = RecordsMotion.HeatStartMs + week * RecordsMotion.HeatWeekStepMs,
        stepMs = RecordsMotion.HeatColStepMs,
        index = col,
    )
    val desc = when {
        day.failed > 0 -> "${day.day}日 失败"
        day.done + day.skipped > 0 && day.missed == 0 -> "${day.day}日 已完成"
        day.done + day.skipped > 0 -> "${day.day}日 部分完成"
        else -> "${day.day}日 无记录"
    }
    Box(
        modifier = modifier
            .padding(1.5.dp)
            .aspectRatio(1f)
            .enterReveal(enter, distance = 8.dp, fromScale = 0.25f)
            .clip(RoundedCornerShape(5.dp))
            .background(fill)
            .semantics { contentDescription = desc },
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
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.975f)
            .glass(20.dp, raised = false)
            .clickable(interactionSource = source, onClick = onClick, role = Role.Button)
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                OdometerNumber(
                    value = done,
                    style = NumberSmall,
                    color = if (done > 0) Ink.ink else Ink.muted,
                    fontSize = 14.sp,
                )
                Text(
                    " 天",
                    style = NumberSmall,
                    color = if (done > 0) Ink.ink else Ink.muted,
                    fontSize = 14.sp,
                )
            }
            if (failed > 0) {
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "失败 ",
                        style = NumberTiny,
                        color = Ink.error,
                        fontSize = 11.sp,
                    )
                    OdometerNumber(
                        value = failed,
                        style = NumberTiny,
                        color = Ink.error,
                        fontSize = 11.sp,
                    )
                }
            }
        }
    }
}

/** 一个月的日历格子：颜色就是状态；右上角「周 / 月」把整月收成选中日所在的一周。 */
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
    val scale = rememberMotionScale()
    val weeks = remember(grid) { grid.cells.chunked(7) }
    var expanded by rememberSaveable(grid.monthKey) { mutableStateOf(true) }
    var selectedDay by rememberSaveable(grid.monthKey) { mutableStateOf<Int?>(null) }
    val focusDay = selectedDay
        ?: grid.cells.firstOrNull { it?.today == true }?.day
        ?: grid.cells.lastOrNull { it != null && it.state != DayState.NONE }?.day
        ?: grid.cells.firstOrNull { it != null }?.day
        ?: 1
    val focusWeek = weeks.indexOfFirst { week -> week.any { it?.day == focusDay } }.coerceAtLeast(0)
    var hiddenRows by remember(grid.monthKey) { mutableStateOf(emptySet<Int>()) }
    LaunchedEffect(expanded, grid.monthKey, focusWeek) {
        val stepMs = Motion.scaledMs(28, scale).toLong()
        val order = weeks.indices.sortedBy { abs(it - focusWeek) }
        if (!expanded) {
            hiddenRows = emptySet()
            for (i in order) {
                if (i == focusWeek) continue
                if (stepMs > 0L) delay(stepMs)
                hiddenRows = hiddenRows + i
            }
        } else {
            val toReveal = order.filter { it in hiddenRows }
            for (i in toReveal) {
                if (stepMs > 0L) delay(stepMs)
                hiddenRows = hiddenRows - i
            }
        }
    }
    val weekHeader = listOf("一", "二", "三", "四", "五", "六", "日")
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 14.dp, vertical = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                grid.label,
                style = MaterialTheme.typography.titleMedium,
                color = Ink.ink,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                modifier = Modifier.weight(1f),
            )
            Row(
                modifier = Modifier
                    .background(Ink.raised, RoundedCornerShape(9.dp))
                    .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                MonthWeekToggle("周", selected = !expanded) { expanded = false }
                MonthWeekToggle("月", selected = expanded) { expanded = true }
            }
        }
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
        weeks.forEachIndexed { weekIndex, week ->
            val isFocus = weekIndex == focusWeek
            AnimatedVisibility(
                visible = weekIndex !in hiddenRows && (expanded || isFocus),
                enter = expandVertically(
                    animationSpec = MotionToken.Settle.spec(scale),
                    expandFrom = Alignment.Top,
                ) + fadeIn(MotionToken.Control.spec(scale)) +
                    scaleIn(MotionToken.Bounce.spec(scale), initialScale = 0.96f),
                exit = shrinkVertically(
                    animationSpec = MotionToken.Settle.spec(scale),
                    shrinkTowards = Alignment.Top,
                ) + fadeOut(MotionToken.Control.spec(scale)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateContentSize(MotionToken.Control.spec(scale)),
                ) {
                    week.forEach { cell ->
                        if (cell == null) {
                            Spacer(Modifier.weight(1f))
                        } else {
                            GridDay(
                                cell = cell,
                                big = !expanded && isFocus,
                                selected = cell.day == selectedDay,
                                onClick = {
                                    selectedDay = cell.day
                                    onSelect(cell)
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    repeat(7 - week.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun MonthWeekToggle(label: String, selected: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .pressScale(source, pressedScale = 0.92f)
            .clickable(interactionSource = source, indication = null, role = Role.Tab, onClick = onClick)
            .semantics {
                this.selected = selected
                stateDescription = if (selected) "已选中" else "未选中"
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(7.dp))
                .background(if (selected) Ink.surface else Color.Transparent)
                .padding(horizontal = 9.dp, vertical = 4.dp),
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) Ink.ink else Ink.muted,
                fontSize = 10.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
    }
}

@Composable
private fun GridDay(
    cell: WeekCell,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    big: Boolean = false,
    selected: Boolean = false,
) {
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
        DayState.NONE -> Ink.muted.copy(alpha = 0.65f)
    }
    val stateText = when (cell.state) {
        DayState.DONE -> "已完成"
        DayState.SKIPPED -> "已由其它入口完成"
        DayState.FAILED -> "失败"
        DayState.NONE -> "没有记录"
    }
    val source = remember { MutableInteractionSource() }
    Column(
        modifier = modifier
            .pressScale(source, pressedScale = 0.94f)
            .padding(if (big) 3.dp else 2.dp)
            .clip(RoundedCornerShape(if (big) 11.dp else 9.dp))
            .background(fill)
            .then(
                if (selected) {
                    Modifier.border(1.5.dp, Ink.accent, RoundedCornerShape(if (big) 11.dp else 9.dp))
                } else {
                    Modifier
                },
            )
            .clickable(
                interactionSource = source,
                enabled = cell.state != DayState.NONE,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { stateDescription = stateText }
            .padding(vertical = if (big) 11.dp else 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            cell.day.toString(),
            style = NumberTiny,
            color = numberColor,
            fontSize = if (big) 12.5.sp else 11.sp,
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
