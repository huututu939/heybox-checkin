package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextAlign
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
import com.heybox.checkin.ui.theme.AppRadius
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.glass
import com.heybox.checkin.work.MonthlyReportPush
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.YearMonth

/**
 * 月报页（Native）：一个自然月的完成率、月历、平台汇总和分享入口。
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
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        BackCircleButton(onBack = onBack)
        Spacer(Modifier.height(12.dp))
        Text(
            "月报",
            style = AppType.pageTitle,
            color = Ink.ink,
            modifier = Modifier.padding(start = 2.dp),
        )

        Spacer(Modifier.height(12.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .rightEdgeFade(Ink.canvas, 28.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 28.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                months.forEach { month ->
                    FilterChip(
                        label = month.label(),
                        selected = month == selected,
                        onClick = { selected = month },
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .glass(AppRadius.Hero, raised = true)
                .padding(horizontal = 18.dp, vertical = 16.dp),
        ) {
            Text("该月概况", style = AppType.sectionLabel, color = Ink.ink2)
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                if (report.isEmpty) {
                    Text("—", style = AppType.panelNumber, color = Ink.ink)
                } else {
                    OdometerNumber(
                        value = report.rate,
                        style = AppType.panelNumber,
                        color = Ink.ink,
                        fontSize = 64.sp,
                    )
                    Text(
                        "%",
                        style = AppType.panelUnit,
                        color = Ink.ink2,
                        modifier = Modifier.padding(start = 3.dp, bottom = 9.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    "完成率",
                    style = AppType.rowSub,
                    color = Ink.ink2,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            if (report.isEmpty) {
                Text(
                    "该月还没有记录",
                    style = AppType.rowSub,
                    color = Ink.ink2,
                )
            } else {
                FlowRow(verticalArrangement = Arrangement.Center) {
                    Text(
                        "${report.accounts.size} 个账号 · 共签到 ",
                        style = AppType.rowSub,
                        color = Ink.ink2,
                    )
                    OdometerNumber(
                        value = report.completed,
                        style = AppType.rowSub.copy(fontFeatureSettings = "tnum"),
                        color = Ink.ink2,
                        fontSize = 15.sp,
                    )
                    Text(
                        " 次 · 失败 ",
                        style = AppType.rowSub,
                        color = Ink.ink2,
                    )
                    OdometerNumber(
                        value = report.failed,
                        style = AppType.rowSub.copy(fontFeatureSettings = "tnum"),
                        color = Ink.ink2,
                        fontSize = 15.sp,
                    )
                    Text(
                        " 次",
                        style = AppType.rowSub,
                        color = Ink.ink2,
                    )
                }
            }
            if (report.unpaid > 0) {
                Spacer(Modifier.height(6.dp))
                val auditSource = remember { MutableInteractionSource() }
                Text(
                    "奖励未到账 ${report.unpaid} 天 · 查看对账",
                    style = AppType.rowSub.copy(fontWeight = FontWeight.SemiBold),
                    color = Ink.accentText,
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
                    style = AppType.caption,
                    color = Ink.ink2,
                )
            }
        }

        if (!report.isEmpty) {
            SectionLabel("该月日历", top = 18.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .glass(AppRadius.Panel, raised = true)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                MonthHeat(report)
            }

            SectionLabel("平台", top = 18.dp)
            ListPanel {
                report.platforms.forEachIndexed { index, platform ->
                    if (index > 0) RowDivider(inset = 60.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(30.dp), contentAlignment = Alignment.CenterStart) {
                            PlatformIcon(
                                platform = platform.platform,
                                iconSize = 20,
                                description = null,
                                boxed = false,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    platform.platform.label,
                                    style = AppType.rowTitle,
                                    color = Ink.ink,
                                )
                                Text(
                                    "${platform.done + platform.skipped}/${platform.expected}",
                                    style = AppType.rowValue,
                                    color = Ink.ink2,
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            ProgressBar(
                                if (platform.expected == 0) 0f
                                else (platform.done + platform.skipped).toFloat() / platform.expected,
                            )
                            // 完成天数已经由右上 N/M 和进度条表达，这里只留异常（失败 / 未到账）
                            val detail = buildString {
                                if (platform.failed > 0) append("失败 ${platform.failed} 次")
                                if (platform.unpaid > 0) {
                                    if (isNotEmpty()) append(" · ")
                                    append("未到账 ${platform.unpaid} 天")
                                }
                            }
                            if (detail.isNotEmpty()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    detail,
                                    style = AppType.caption,
                                    color = Ink.ink2,
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlowButton(
                text = if (busy) "正在处理…" else "分享长图",
                onClick = {
                    if (MonthlyReportPoster.share(context, report)) {
                        message = "长图已生成"
                    } else {
                        message = "生成长图失败"
                    }
                },
                enabled = !report.isEmpty && !busy,
                modifier = Modifier.weight(1f),
            )
            if (pushEnabled) {
                GlassButton(
                    text = if (busy) "正在推送…" else "推送到群",
                    onClick = {
                        busy = true
                        message = null
                        scope.launch {
                            val count = withContext(Dispatchers.IO) {
                                runCatching { MonthlyReportPush.sendNow(context, report) }.getOrDefault(0)
                            }
                            message = if (count > 0) "已推送到 $count 个渠道" else "没有已开启的推送渠道"
                            busy = false
                        }
                    },
                    enabled = !report.isEmpty && !busy,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        message?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = AppType.caption, color = Ink.ink2)
        }

        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun MonthHeat(report: MonthlyReport) {
    if (report.days.isEmpty()) {
        Text("该月还没有记录", style = AppType.rowSub, color = Ink.ink2)
        return
    }
    val offset = mondayIndex(report.year, report.month, 1)
    val cells = List<MonthDay?>(offset) { null } + report.days
    Column {
        Row(modifier = Modifier.fillMaxWidth()) {
            listOf("一", "二", "三", "四", "五", "六", "日").forEach {
                Text(
                    it,
                    style = AppType.caption,
                    color = Ink.ink2,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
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
        day.failed > 0 -> Ink.error.copy(alpha = 0.20f)
        day.done + day.skipped > 0 && day.missed == 0 -> Ink.ink.copy(alpha = 0.16f)
        day.done + day.skipped > 0 -> Ink.tint.copy(alpha = 0.24f)
        else -> Ink.well
    }
    val color = when {
        day.failed > 0 -> Ink.error
        day.done + day.skipped > 0 -> Ink.ink
        else -> Ink.ink2
    }
    Box(
        modifier = modifier
            .padding(2.dp)
            .aspectRatio(1f)
            .clip(RoundedCornerShape(8.dp))
            .background(fill),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            day.day.toString(),
            style = AppType.caption.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
            color = color,
            fontSize = 11.sp,
        )
    }
}

@Composable
private fun ProgressBar(fraction: Float) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Ink.well),
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .background(Ink.tint),
        )
    }
}

private fun YearMonth.label(): String = if (year == java.time.Year.now().value) "${monthValue}月" else "${year}年${monthValue}月"
