package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.NextKindText
import com.heybox.checkin.data.RecentActivity
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.keepAliveSnapshot
import com.heybox.checkin.data.recentActivity
import com.heybox.checkin.data.watchdogRegistered
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberStyle
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.work.RunState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 运行状态页：把「今晚会不会跑、今天跑没跑、出问题怎么修」放在一页里。
 *
 * 这里只做**本地状态**汇总，不在这里跑登录态探测；需要完整诊断时点
 * 「运行完整自检」，复用设置页的 [SelfCheckDialog]。
 */
@Composable
internal fun RunStatusScreen(
    plan: AutoPlan,
    accounts: List<AccountEntry>,
    states: Map<AccountRef, AccountCardState>,
    permissions: Permissions,
    resumeTick: Int,
    previewHistory: Map<com.heybox.checkin.data.Platform, List<RunRecord>>? = null,
    onBack: () -> Unit,
    onFix: (String) -> Unit,
    onKeepAlive: () -> Unit,
    onRewardAudit: () -> Unit,
    onOpenAccount: (AccountRef) -> Unit,
) {
    val context = LocalContext.current
    val store = remember { SessionStore(context) }
    var selfCheckOpen by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis()
    val running by RunState.running.collectAsStateWithLifecycle()
    val runningRef by RunState.account.collectAsStateWithLifecycle()
    val stage by RunState.stage.collectAsStateWithLifecycle()
    val runningEntry = runningRef?.let { ref -> accounts.firstOrNull { it.ref == ref } }
    var activity by remember { mutableStateOf<RecentActivity?>(null) }
    var latestFailure by remember { mutableStateOf<Pair<AccountEntry, RunRecord>?>(null) }
    val watchdogOk = remember(resumeTick) { watchdogRegistered(context) }
    val watchdogLast = remember(resumeTick) { store.watchdogLastAt() }

    // 历史解析放 IO：一年 × 多账号不能在主线程扫。
    LaunchedEffect(accounts, resumeTick, previewHistory) {
        val result = withContext(Dispatchers.IO) {
            val histories = accounts.map { entry ->
                previewHistory?.get(entry.platform) ?: AccountRegistry.history(context, entry.ref)
            }
            val recent = recentActivity(histories, System.currentTimeMillis())
            val failure = accounts.mapIndexedNotNull { index, entry ->
                histories.getOrNull(index)
                    ?.firstOrNull { it.error != null && System.currentTimeMillis() - it.at <= 7L * 24 * 3600_000 }
                    ?.let { entry to it }
            }.maxByOrNull { it.second.at }
            recent to failure
        }
        activity = result.first
        latestFailure = result.second
    }

    BackHandler { onBack() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onBack, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }
        Spacer(Modifier.height(10.dp))
        Text("运行状态", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
        Spacer(Modifier.height(3.dp))
        Text(
            "下一次什么时候跑、今天跑没跑，一页看清。",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.5.sp,
        )

        GroupLabel("下一次执行", first = true)
        Card {
            when {
                accounts.isEmpty() -> {
                    Text("还没有账号", style = MaterialTheme.typography.titleMedium, color = Ink.ink)
                    Spacer(Modifier.height(4.dp))
                    Text("先添加一个平台，登录后才会排定时。", style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 11.5.sp)
                }
                !plan.scheduled -> {
                    Text("自动签到已关闭", style = MaterialTheme.typography.titleMedium, color = Ink.ink)
                    Spacer(Modifier.height(4.dp))
                    Text("打开自动签到后才会排定时。", style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 11.5.sp)
                }
                plan.nextAt <= 0L -> {
                    Text("尚未排定", style = MaterialTheme.typography.titleMedium, color = Ink.error)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "检查精确闹钟权限；打开 App 后会自动重排。",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.muted,
                        fontSize = 11.5.sp,
                    )
                }
                NextKindText.isExpired(plan.nextAt, now) -> {
                    Text("上次的闹钟已过期", style = MaterialTheme.typography.titleMedium, color = Ink.error)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "打开 App 会自动重排；也可以到「今天」页手动执行一次。",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.muted,
                        fontSize = 11.5.sp,
                    )
                }
                else -> {
                    Text(formatTime(plan.nextAt), style = NumberStyle, color = Ink.ink, fontSize = 30.sp)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "${NextKindText.describe(plan.nextKind)} · 执行时段 ${hourLabel(plan.startHour)} – ${hourLabel(plan.endHour)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.muted,
                        fontSize = 11.5.sp,
                    )
                }
            }
        }

        GroupLabel("今天")
        Card {
            val counted = accounts.filter { states[it.ref]?.kind != AccountState.PAUSED }
            val done = counted.count { states[it.ref]?.kind == AccountState.DONE }
            val failed = counted.count { states[it.ref]?.kind == AccountState.FAILED }
            val pending = counted.count { states[it.ref]?.kind == AccountState.PENDING }
            val expired = counted.count { states[it.ref]?.kind == AccountState.EXPIRED }
            Row(verticalAlignment = Alignment.Bottom) {
                Text("$done / ${counted.size}", style = NumberStyle, color = Ink.ink, fontSize = 30.sp)
                Spacer(Modifier.padding(start = 8.dp))
                Text("已完成", style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 12.sp)
            }
            Spacer(Modifier.height(5.dp))
            Text(
                if (counted.isEmpty()) {
                    "还没有账号"
                } else {
                    buildList {
                        if (failed > 0) add("失败 $failed")
                        if (pending > 0) add("待执行 $pending")
                        if (expired > 0) add("登录过期 $expired")
                        val paused = accounts.count { states[it.ref]?.kind == AccountState.PAUSED }
                        if (paused > 0) add("暂停 $paused")
                    }.joinToString(" · ").ifBlank { "今天的账号都已处理" }
                },
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.5.sp,
            )
            if (running && runningEntry != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "正在执行 · ${runningEntry.platform.label} · ${runningEntry.label}${stage.takeIf { it.isNotBlank() }?.let { "：$it" } ?: ""}",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.accent,
                    fontSize = 11.5.sp,
                )
            }
        }

        GroupLabel("最近 7 天")
        Card {
            val current = activity
            if (current == null) {
                Text("统计中…", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
            } else {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        current.successRate?.let { "$it%" } ?: "—",
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.padding(start = 8.dp))
                    Text("成功率", style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 12.sp)
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    "完成 ${current.done} · 失败 ${current.failed} · ${current.missedDays} 天完全没跑",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.5.sp,
                )
            }
        }

        GroupLabel("值守")
        Card {
            PermissionRow("通知权限", permissions.notify, PermGlyph.Bell, onClick = { onFix("notify") })
            PermissionRow("忽略电池优化", permissions.battery, PermGlyph.Battery, onClick = { onFix("battery") })
            PermissionRow("精确闹钟", permissions.exactAlarm, PermGlyph.Alarm, onClick = { onFix("alarm") })
            val keepAlive = remember(resumeTick) { keepAliveSnapshot(context, store) }
            ChevronRow(
                text = "保活向导",
                glyph = RowGlyph.Check,
                note = "自启动、后台限制与最近任务",
                status = if (keepAlive.pendingCount == 0) "已就绪" else "还差 ${keepAlive.pendingCount} 项",
                onClick = onKeepAlive,
            )
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow(
                text = "奖励对账",
                glyph = RowGlyph.Check,
                note = "签到奖励有没有到账",
                onClick = onRewardAudit,
            )
            HorizontalDivider(color = Ink.line, thickness = 1.dp, modifier = Modifier.padding(vertical = 10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("值守看门狗", style = MaterialTheme.typography.bodyMedium, color = Ink.ink, modifier = Modifier.weight(1f))
                Text(
                    if (watchdogOk) "已注册" else "未注册",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (watchdogOk) Ink.success else Ink.error,
                    fontSize = 12.sp,
                )
            }
            Spacer(Modifier.height(5.dp))
            Text(
                if (watchdogLast > 0) "上次检查 ${formatTime(watchdogLast)}" else "还没有看门狗检查记录",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.sp,
            )
            HorizontalDivider(color = Ink.line, thickness = 1.dp, modifier = Modifier.padding(vertical = 6.dp))
            ChevronRow("运行完整自检", RowGlyph.Check, onClick = { selfCheckOpen = true })
        }

        latestFailure?.let { (entry, record) ->
            GroupLabel("最近一次失败")
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${entry.platform.label} · ${entry.label}",
                        style = MaterialTheme.typography.titleMedium,
                        color = Ink.ink,
                        modifier = Modifier.weight(1f),
                    )
                    Text(formatTime(record.at), style = NumberTiny, color = Ink.muted, fontSize = 11.sp)
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    FailureKind.from(record.errorKind).label + " · " + (record.error ?: "没有留下原因"),
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.error,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(8.dp))
                SmallAction("去修复", Ink.error) { onOpenAccount(entry.ref) }
            }
        }

        Spacer(Modifier.height(30.dp))
    }

    if (selfCheckOpen) {
        SelfCheckDialog(context) { selfCheckOpen = false }
    }
}
