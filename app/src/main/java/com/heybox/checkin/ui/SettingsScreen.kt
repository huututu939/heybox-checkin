package com.heybox.checkin.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.keepAliveSnapshot
import com.heybox.checkin.ui.theme.Ink
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember



/**
 * 设置页：自动、值守、通知、显示、账号、数据、帮助七组。
 * 常用开关留在首页；导出导入、账号管理、常见问题收进各自二级页。
 * 行组件与对话框在 [SettingsWidgets.kt]，这里只负责组织和业务文案。
 */
@Composable
internal fun SettingsTab(
    plan: AutoPlan,
    accounts: List<AccountEntry>,
    hideRecent: Boolean,
    appearance: String,
    successNotify: Boolean,
    nightQuiet: Boolean,
    windowBias: String,
    error: String?,
    scroll: ScrollState,
    onToggleScheduled: (Boolean) -> Unit,
    onWindow: (Int, Int) -> Unit,
    onWindowBias: (String) -> Unit,
    onToggleHideRecent: (Boolean) -> Unit,
    onSuccessNotify: (Boolean) -> Unit,
    onNightQuiet: (Boolean) -> Unit,
    onAppearanceChange: (String) -> Unit,
    onFaq: () -> Unit,
    onAbout: () -> Unit,
    onManageAccounts: () -> Unit,
    onData: () -> Unit,
    onStatus: () -> Unit,
    onKeepAlive: () -> Unit,
    onRewardAudit: () -> Unit,
    store: SessionStore,
    /** 当前时间，用来判断「下次执行」是不是已经过期。 */
    now: Long = System.currentTimeMillis(),
) {
    val context = LocalContext.current
    var selfCheckOpen by remember { mutableStateOf(false) }
    var pushOpen by remember { mutableStateOf(false) }
    // 弹窗里改了任一渠道后 +1：设置页那行的「已开启 N 个」要跟着重算
    var pushRevision by remember { mutableStateOf(0) }
    var tileGuideOpen by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 150.dp),
    ) {
        Text("设置", style = MaterialTheme.typography.headlineMedium, color = Ink.ink)

        GroupLabel("自动", first = true)
        Card {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val state = when {
                    accounts.isEmpty() -> "还没有账号，添加后才会排定时"
                    !plan.scheduled -> ""
                    // nextAt 只统计「真的会跑」的账号；为 0 时要说清楚是哪种原因，
                    // 别让登录过期的用户跑去翻精确闹钟权限
                    plan.nextAt <= 0L && accounts.any { it.expired } ->
                        "有账号登录过期 · 重新登录后恢复排定"
                    plan.nextAt <= 0L && accounts.none { it.hasCredentials } ->
                        "账号还没登录 · 登录后才会排定时"
                    plan.nextAt <= 0L && accounts.all { it.paused } ->
                        "账号已暂停 · 恢复后才会排定"
                    plan.nextAt <= 0L -> "已开启，但系统暂未允许排定 · 检查精确闹钟权限"
                    // 时间已经过去：闹钟多半被系统清掉了。实话说清楚，
                    // 别让用户盯着一个不会再触发的时间。
                    com.heybox.checkin.data.NextKindText.isExpired(plan.nextAt, now) ->
                        "上次的闹钟已过期 · 打开 App 会重排"
                    else -> "下次 ${formatTime(plan.nextAt)} · " +
                        com.heybox.checkin.data.NextKindText.describe(plan.nextKind)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("每天自动签到", style = MaterialTheme.typography.titleMedium, color = Ink.ink)
                    if (state.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            state,
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.muted,
                            fontSize = 11.5.sp,
                        )
                    }
                }
                Switch(
                    checked = plan.scheduled,
                    onCheckedChange = onToggleScheduled,
                    colors = switchColors(),
                )
            }
            HorizontalDivider(color = Ink.line, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
            Text("执行时段", style = MaterialTheme.typography.labelSmall, color = Ink.muted)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HourStepper(
                    label = "开始",
                    hour = plan.startHour,
                    canDec = plan.startHour > 0,
                    canInc = plan.startHour + 2 <= plan.endHour,
                    modifier = Modifier.weight(1f),
                    onChange = { onWindow(it, plan.endHour) },
                )
                HourStepper(
                    label = "结束",
                    hour = plan.endHour,
                    canDec = plan.endHour - 2 >= plan.startHour,
                    canInc = plan.endHour < 24,
                    modifier = Modifier.weight(1f),
                    onChange = { onWindow(plan.startHour, it) },
                )
            }
            HorizontalDivider(color = Ink.line, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
            Text("抽签样式", style = MaterialTheme.typography.labelSmall, color = Ink.muted)
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Ink.raised, RoundedCornerShape(14.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SegmentedOption("全天散布", windowBias == SessionStore.WINDOW_BIAS_UNIFORM, Modifier.weight(1f)) {
                    onWindowBias(SessionStore.WINDOW_BIAS_UNIFORM)
                }
                SegmentedOption("尽量早上", windowBias == SessionStore.WINDOW_BIAS_EARLY, Modifier.weight(1f)) {
                    onWindowBias(SessionStore.WINDOW_BIAS_EARLY)
                }
            }
        }

        GroupLabel("值守")
        Card {
            val keepAlive = keepAliveSnapshot(context, store)
            ChevronRow(
                text = "保活向导",
                glyph = RowGlyph.Check,
                note = "通知、电池、自启动，按机型检查",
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
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("运行状态", RowGlyph.Info, note = "下一次、今天和近 7 天", onClick = onStatus)
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("运行自检", RowGlyph.Check, onClick = { selfCheckOpen = true })
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow(
                text = "快捷设置磁贴",
                glyph = RowGlyph.Check,
                note = "下拉通知栏两次 → 编辑 → 盒签",
                onClick = { tileGuideOpen = true },
            )
        }

        GroupLabel("通知")
        Card {
            ToggleRow(
                title = "签到成功后通知",
                note = "关闭时只提醒失败和漏签",
                checked = successNotify,
                onChange = onSuccessNotify,
            )
            HorizontalDivider(color = Ink.line, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
            ToggleRow(
                title = "夜间静音",
                note = "${SessionStore.QUIET_START_HOUR}:00 – 次日 ${SessionStore.QUIET_END_HOUR}:00 的成功通知不弹，失败照常",
                checked = nightQuiet,
                onChange = onNightQuiet,
            )
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            val enabledPush = remember(pushRevision) { store.enabledPushCount() }
            ChevronRow(
                text = "推送渠道",
                note = "推到群机器人",
                status = if (enabledPush > 0) "已开启 $enabledPush 个" else "未开启",
                onClick = { pushOpen = true },
            )
        }

        GroupLabel("显示")
        Card {
            Text("外观", style = MaterialTheme.typography.labelSmall, color = Ink.muted)
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Ink.raised, RoundedCornerShape(14.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SegmentedOption("跟随系统", appearance == "auto", Modifier.weight(1f)) { onAppearanceChange("auto") }
                SegmentedOption("白天", appearance == "light", Modifier.weight(1f)) { onAppearanceChange("light") }
                SegmentedOption("夜间", appearance == "dark", Modifier.weight(1f)) { onAppearanceChange("dark") }
            }
            HorizontalDivider(color = Ink.line, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
            ToggleRow(title = "最近任务隐藏", note = null, checked = hideRecent, onChange = onToggleHideRecent)
        }

        GroupLabel("账号与平台")
        Card {
            ChevronRow(
                text = "账号与登录",
                glyph = RowGlyph.Account,
                note = if (accounts.size > 1) "已登录 ${accounts.size} 个" else null,
                onClick = onManageAccounts,
            )
        }

        GroupLabel("数据")
        Card {
            ChevronRow(
                text = "数据与备份",
                glyph = RowGlyph.Export,
                onClick = onData,
            )
        }

        GroupLabel("帮助")
        Card {
            ChevronRow("常见问题", RowGlyph.Info, onClick = onFaq)
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("关于盒签", RowGlyph.Info, onClick = onAbout)
        }

        error?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }

    if (selfCheckOpen) {
        SelfCheckDialog(context, onClose = { selfCheckOpen = false })
    }

    if (pushOpen) {
        PushDialog(
            store = store,
            onClose = { pushOpen = false },
            onChanged = { pushRevision++ },
        )
    }

    if (tileGuideOpen) {
        GlassDialog(onDismissRequest = { tileGuideOpen = false }) {
            DialogTitle("把盒签放进快捷设置")
            Spacer(Modifier.height(10.dp))
            DialogBody("加好之后，下拉通知栏就能直接看到今天的签到进度，点一下就签。")
            Spacer(Modifier.height(12.dp))
            Text("1  下拉通知栏两次，展开完整快捷设置", style = MaterialTheme.typography.bodyMedium, color = Ink.ink)
            Spacer(Modifier.height(6.dp))
            Text("2  点右下角编辑按钮", style = MaterialTheme.typography.bodyMedium, color = Ink.ink)
            Spacer(Modifier.height(6.dp))
            Text("3  把「盒签」拖到第一屏", style = MaterialTheme.typography.bodyMedium, color = Ink.ink)
            Spacer(Modifier.height(14.dp))
            Text(
                "部分机型需要在系统里允许「盒签」后台活动，否则磁贴点不动。",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.5.sp,
            )
            DialogActions(
                primary = "知道了",
                onPrimary = { tileGuideOpen = false },
                secondary = null,
            )
        }
    }
}
