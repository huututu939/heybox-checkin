package com.heybox.checkin.ui

import androidx.compose.foundation.interaction.MutableInteractionSource

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.MonthDay
import com.heybox.checkin.data.MonthlyReport
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.buildMonthlyReport
import com.heybox.checkin.data.reportMonths
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberStyle
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.work.MonthlyReportPush
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.YearMonth

/**
 * 月报页：一个自然月的完成率、月历、平台汇总和分享入口。
 *
 * 只从本地历史算，不额外请求平台；默认当前月，可切到近 12 个月。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MonthlyReportScreen(
    accounts: List<AccountEntry>,
    dayStamp: Int,
    refreshTick: Int,
    previewHistory: Map<Platform, List<RunRecord>>? = null,
    onBack: () -> Unit,
    onOpenAudit: () -> Unit,
) {
    val context = LocalContext.current
    val histories by rememberAccountHistories(accounts, dayStamp, refreshTick, previewHistory)
    val months = remember { reportMonths() }
    var selected by remember { mutableStateOf(months.first()) }
    val report = remember(histories, accounts, selected, dayStamp) {
        buildMonthlyReport(accounts, histories, selected.year, selected.monthValue)
    }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val pushEnabled = remember { SessionStore(context).enabledPushCount() > 0 }

    BackHandler { onBack() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column {
                TextButton(onClick = onBack, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
                }
                Spacer(Modifier.height(8.dp))
                Text("月报", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
                Spacer(Modifier.height(3.dp))
                Text(
                    "这个月的签到与收益。",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.5.sp,
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            months.forEach { month ->
                FilterChip(
                    label = month.label(),
                    selected = month == selected,
                    onClick = { selected = month },
                )
            }
        }

        GroupLabel("本月概况", first = true)
        Card {
            Row(verticalAlignment = Alignment.Bottom) {
                if (report.isEmpty) {
                    Text(
                        "—",
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                } else {
                    OdometerNumber(
                        value = report.rate,
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                        suffix = "%",
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    "本月完成率",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.5.sp,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            Spacer(Modifier.height(6.dp))
            if (report.isEmpty) {
                Text(
                    "这个月还没有记录",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.5.sp,
                )
            } else {
                FlowRow(verticalArrangement = Arrangement.Center) {
                    Text(
                        "${report.accounts.size} 个账号 · 共签到 ",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.muted,
                        fontSize = 11.5.sp,
                    )
                    OdometerNumber(
                        value = report.completed,
                        style = NumberTiny,
                        color = Ink.muted,
                        fontSize = 11.5.sp,
                    )
                    Text(
                        " 次 · 失败 ",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.muted,
                        fontSize = 11.5.sp,
                    )
                    OdometerNumber(
                        value = report.failed,
                        style = NumberTiny,
                        color = Ink.muted,
                        fontSize = 11.5.sp,
                    )
                    Text(
                        " 次",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.muted,
                        fontSize = 11.5.sp,
                    )
                }
            }
            if (report.unpaid > 0) {
                Spacer(Modifier.height(5.dp))
                val auditSource = remember { MutableInteractionSource() }
                Text(
                    "奖励未到账 ${report.unpaid} 天 · 查看对账",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.accent,
                    fontSize = 11.5.sp,
                    modifier = Modifier
                        .pressScale(auditSource, pressedScale = 0.94f)
                        .clickable(interactionSource = auditSource, role = Role.Button, onClick = onOpenAudit),
                )
            }
            if (report.bestStreak != null) {
                val best = report.bestStreak!!
                Spacer(Modifier.height(5.dp))
                Text(
                    "最长连续 ${best.first} ${best.second} 天",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.sp,
                )
            }
        }

        GroupLabel("本月日历")
        Card {
            MonthHeat(report)
        }

        GroupLabel("平台")
        Card {
            if (report.platforms.isEmpty()) {
                Text("这个月还没有记录", style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 12.sp)
            } else {
                report.platforms.forEachIndexed { index, platform ->
                    if (index > 0) Spacer(Modifier.height(5.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PlatformIcon(platform = platform.platform, iconSize = 32)
                        Spacer(Modifier.width(11.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(platform.platform.label, style = MaterialTheme.typography.bodyMedium, color = Ink.ink)
                                Text(
                                    "${platform.done + platform.skipped}/${platform.expected}",
                                    style = NumberTiny,
                                    color = Ink.muted,
                                    fontSize = 11.sp,
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            ProgressBar(
                                if (platform.expected == 0) 0f
                                else (platform.done + platform.skipped).toFloat() / platform.expected,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                buildString {
                                    append("完成 ${platform.done + platform.skipped} 天")
                                    append(" · 失败 ${platform.failed} 次")
                                    if (platform.unpaid > 0) append(" · 未到账 ${platform.unpaid} 天")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.muted,
                                fontSize = 10.5.sp,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ActionButton(
                text = if (busy) "正在处理…" else "分享长图",
                primary = true,
                enabled = !report.isEmpty && !busy,
                modifier = Modifier.weight(1f),
            ) {
                if (MonthlyReportPoster.share(context, report)) {
                    message = "长图已生成"
                } else {
                    message = "生成长图失败"
                }
            }
            if (pushEnabled) {
                ActionButton(
                    text = if (busy) "正在推送…" else "推送到群",
                    primary = false,
                    enabled = !report.isEmpty && !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    busy = true
                    message = null
                    scope.launch {
                        val count = withContext(Dispatchers.IO) {
                            runCatching { MonthlyReportPush.sendNow(context, report) }.getOrDefault(0)
                        }
                        message = if (count > 0) "已推送到 $count 个渠道" else "没有已开启的推送渠道"
                        busy = false
                    }
                }
            }
        }
        message?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 11.sp)
        }

        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun MonthHeat(report: MonthlyReport) {
    if (report.days.isEmpty()) {
        Text("这个月还没有记录", style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 12.sp)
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
                    fontSize = 10.sp,
                    modifier = Modifier.weight(1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        cells.chunked(7).forEach { week ->
            Row(modifier = Modifier.fillMaxWidth()) {
                week.forEach { day ->
                    if (day == null) {
                        Spacer(Modifier.weight(1f))
                    } else {
                        HeatDay(day, Modifier.weight(1f))
                    }
                }
                repeat(7 - week.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun HeatDay(day: MonthDay, modifier: Modifier = Modifier) {
    val fill = when {
        day.failed > 0 -> Ink.error.copy(alpha = 0.18f)
        day.done + day.skipped > 0 && day.missed == 0 -> Ink.success.copy(alpha = 0.18f)
        day.done + day.skipped > 0 -> Ink.accent.copy(alpha = 0.16f)
        else -> Color.Transparent
    }
    val color = when {
        day.failed > 0 -> Ink.error
        day.done + day.skipped > 0 -> Ink.success
        else -> Ink.muted.copy(alpha = 0.45f)
    }
    Box(
        modifier = modifier
            .padding(2.dp)
            .aspectRatio(1f)
            .clip(RoundedCornerShape(9.dp))
            .background(fill),
        contentAlignment = Alignment.Center,
    ) {
        Text(day.day.toString(), style = NumberTiny, color = color, fontSize = 10.sp)
    }
}

@Composable
private fun ProgressBar(fraction: Float) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(5.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(Ink.raised),
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .background(Ink.accent),
        )
    }
}

@Composable
private fun ActionButton(
    text: String,
    primary: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .height(48.dp)
            .pressScale(source, pressedScale = 0.96f, enabled = enabled)
            .clip(RoundedCornerShape(16.dp))
            .background(if (primary) Ink.ink else Ink.raised)
            .then(
                if (enabled) {
                    Modifier.clickable(interactionSource = source, role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (!enabled) Ink.muted else if (primary) Ink.onInk else Ink.ink,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
        )
    }
}

private fun YearMonth.label(): String = if (year == java.time.Year.now().value) "${monthValue}月" else "${year}年${monthValue}月"
