package com.heybox.checkin.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberSmall
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass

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
    previewHistory: List<RunRecord>? = null,
    onOpenAccount: (com.heybox.checkin.data.AccountRef) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var selected by remember { mutableStateOf<com.heybox.checkin.data.AccountRef?>(null) }
    var dayDetail by remember { mutableStateOf<WeekCell?>(null) }
    val scroll = rememberScrollState()

    // 全部账号：每个账号今天与本月完成情况
    val now = remember(dayStamp) { System.currentTimeMillis() }
    // preview 模式给每个账号一份假历史，记录页才能看到真实排版
    val histories = remember(accounts, dayStamp, refreshTick, previewHistory) {
        if (previewHistory != null) {
            accounts.associate { entry -> entry.ref to previewHistory }
        } else {
            accounts.associate { entry -> entry.ref to AccountRegistry.history(context, entry.ref) }
        }
    }
    val selectedEntry = selected?.let { ref -> accounts.firstOrNull { it.ref == ref } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = TAB_BOTTOM),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column {
                Text(
                    "记录",
                    style = MaterialTheme.typography.headlineMedium,
                    color = Ink.ink,
                    fontSize = 22.sp,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    selectedEntry?.let { "${it.platform.label} · ${it.label}" } ?: "全部账号",
                    style = NumberTiny,
                    color = Ink.muted,
                    fontSize = 11.sp,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // 账号筛选：横向一排，选中哪个看哪个
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                label = "全部账号",
                selected = selected == null,
                onClick = { selected = null },
            )
            accounts.forEach { entry ->
                FilterChip(
                    label = entry.label,
                    selected = selected == entry.ref,
                    onClick = { selected = entry.ref },
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        if (selectedEntry == null) {
            // 总览：每个账号一行，本月完成天数与最近一次结果
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                accounts.forEach { entry ->
                    val history = histories[entry.ref].orEmpty()
                    // 这里写的是「本月完成」，就得按整月算，不能用最近 7 天
                    val cells = remember(history, dayStamp, refreshTick) {
                        currentMonthCells(history, now, com.heybox.checkin.data.SessionStore.HISTORY_DAYS)
                    }
                    val summary = remember(cells) { monthSummary(cells) }
                    OverviewRow(
                        entry = entry,
                        done = summary.done,
                        failed = summary.failed,
                        last = history.firstOrNull(),
                        onClick = { onOpenAccount(entry.ref) },
                    )
                }
            }
            if (accounts.isEmpty()) {
                Text(
                    "还没有账号",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.muted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        } else {
            val history = histories[selectedEntry.ref].orEmpty()
            val months = remember(history, dayStamp, refreshTick) {
                monthGrids(history, now, com.heybox.checkin.data.SessionStore.HISTORY_DAYS)
            }
            var month by remember(months) { mutableStateOf(months.firstOrNull()?.monthKey) }
            val grid = months.firstOrNull { it.monthKey == month } ?: months.firstOrNull()
            val summary = remember(grid) { monthSummary(grid?.days.orEmpty()) }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    "本月完成 ${summary.done} 天",
                    style = MaterialTheme.typography.titleMedium,
                    color = Ink.ink,
                    fontSize = 15.sp,
                )
                if (summary.failed > 0) {
                    Text(
                        "${summary.failed} 天失败",
                        style = NumberTiny,
                        color = Ink.error,
                        fontSize = 12.sp,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            MonthGrid(
                grid = grid,
                onSelect = { dayDetail = it },
            )
            // 小黑盒才有 H 币余额；其它平台的历史里没有可画的余额曲线
            if (selectedEntry.platform == com.heybox.checkin.data.Platform.HEYBOX) {
                BalanceTrend(history)
                Spacer(Modifier.height(12.dp))
            }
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
                    cell.expDelta?.let { append("\n经验 ${if (it >= 0) "+" else ""}$it") }
                    if (cell.coinDelta != 0L) {
                        append("\nH币 ${if (cell.coinDelta > 0) "+" else ""}${cell.coinDelta}")
                    }
                    cell.batteryDelta?.let { append("\n电池 ${if (it > 0) "+" else ""}$it") }
                    // 平台账号没有 H 币/电池，结果看平台自己的摘要；
                    // 失败时 summary 就是错误文案，别和下面的原因重复
                    if (cell.error.isNullOrBlank()) {
                        cell.summary?.takeIf { it.isNotBlank() }?.let { append("\n$it") }
                    }
                    if (cell.signUnpaid) append("\n签到奖励暂未入账")
                    cell.error?.takeIf { it.isNotBlank() }?.let { append("\n$it") }
                },
            )
            DialogActions(
                primary = "关闭",
                onPrimary = { dayDetail = null },
                secondary = null,
            )
        }
    }
}

/** 当前自然月的格子，用于「本月完成 N 天」的统计。 */
internal fun currentMonthCells(history: List<RunRecord>, now: Long, days: Int): List<WeekCell> {
    val calendar = java.util.Calendar.getInstance().apply { timeInMillis = now }
    val key = calendar.get(java.util.Calendar.YEAR) * 100 + calendar.get(java.util.Calendar.MONTH) + 1
    return weekCells(history, now, days).filter { it.monthKey == key }
}

/** 总览里的一行：一个账号本月做了多少天、最近一次结果。 */
@Composable
private fun OverviewRow(
    entry: AccountEntry,
    done: Int,
    failed: Int,
    last: RunRecord?,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .glass(RoundedCornerShape(20.dp), raised = false)
            .clickable(onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlatformIcon(platform = entry.platform, iconSize = 32)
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

@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        color = if (selected) Ink.ink else Ink.muted,
        fontSize = 12.sp,
        letterSpacing = 0.sp,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(if (selected) Ink.raised else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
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
            .glass(RoundedCornerShape(24.dp), raised = false)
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
