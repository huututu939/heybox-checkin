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
import com.heybox.checkin.data.AccountSummary
import com.heybox.checkin.data.SessionStore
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
    accounts: List<AccountSummary>,
    activeSlot: Int,
    permissions: Permissions,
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
    onFix: (String) -> Unit,
    onAutostart: () -> Unit,
    onAppearanceChange: (String) -> Unit,
    onFaq: () -> Unit,
    onAbout: () -> Unit,
    onManageAccounts: () -> Unit,
    onData: () -> Unit,
    onLogout: () -> Unit,
    store: SessionStore,
) {
    val context = LocalContext.current
    // 退出会清掉登录态、历史和定时，先问一句，免得误触
    var askLogout by remember { mutableStateOf(false) }
    var selfCheckOpen by remember { mutableStateOf(false) }
    var pushOpen by remember { mutableStateOf(false) }
    // 弹窗里改了任一渠道后 +1：设置页那行的「已开启 N 个」要跟着重算
    var pushRevision by remember { mutableStateOf(0) }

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
                Column(modifier = Modifier.weight(1f)) {
                    Text("每天自动签到", style = MaterialTheme.typography.titleMedium, color = Ink.ink)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        when {
                            plan.scheduled && plan.nextAt > 0L -> "下次 ${formatTime(plan.nextAt)} · 每天重新随机"
                            plan.scheduled -> "已开启，但系统暂未允许排定 · 检查精确闹钟权限"
                            else -> "关闭中 · 不会自动执行"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.muted,
                        fontSize = 11.5.sp,
                    )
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
            Spacer(Modifier.height(8.dp))
            Text(
                if (windowBias == SessionStore.WINDOW_BIAS_EARLY) "时刻偏向时段开头，多数日子更早签完"
                else "时刻在时段内均匀随机",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.sp,
            )
        }

        GroupLabel("值守")
        Card {
            PermissionRow("通知权限", permissions.notify, PermGlyph.Bell, onClick = { onFix("notify") })
            PermissionRow("忽略电池优化", permissions.battery, PermGlyph.Battery, onClick = { onFix("battery") })
            PermissionRow("精确闹钟", permissions.exactAlarm, PermGlyph.Alarm, onClick = { onFix("alarm") })
            PermissionRow("自启动 / 后台运行", null, PermGlyph.Power, onClick = onAutostart)
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("运行自检", RowGlyph.Check, onClick = { selfCheckOpen = true })
        }

        GroupLabel("通知")
        Card {
            ToggleRow(
                title = "签到成功后通知",
                note = "关闭后只提醒失败和连续漏签",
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
                note = "签到成功或失败都推到群里",
                status = if (enabledPush > 0) "已开启 $enabledPush 个" else "未开启",
                onClick = { pushOpen = true },
            )
        }

        Spacer(Modifier.height(10.dp))
        Card {
            ToggleRow(title = "最近任务隐藏", note = null, checked = hideRecent, onChange = onToggleHideRecent)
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

        GroupLabel("账号")
        Card {
            ChevronRow(
                text = "账号与登录",
                glyph = RowGlyph.Account,
                note = if (accounts.size > 1) "已登录 ${accounts.size} 个" else null,
                onClick = onManageAccounts,
            )
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("退出登录", RowGlyph.Exit, onClick = { askLogout = true })
        }

        GroupLabel("数据")
        Card {
            ChevronRow(
                text = "数据与备份",
                glyph = RowGlyph.Export,
                note = "导出记录、备份与配置",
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

    if (askLogout) {
        GlassDialog(onDismissRequest = { askLogout = false }) {
            DialogTitle(if (accounts.size > 1) "退出这个账号？" else "退出登录？")
            Spacer(Modifier.height(10.dp))
            DialogBody(
                if (accounts.size > 1) {
                    "只会退出当前账号：它的登录态、签到历史和排程会一起清掉，另一个账号继续自动签到。"
                } else {
                    "会清掉当前账号的登录态、签到历史和排程，自动签到也会停下；重新登录后要再设一次。"
                },
            )
            DialogActions(
                primary = "退出",
                onPrimary = {
                    askLogout = false
                    onLogout()
                },
                onSecondary = { askLogout = false },
                danger = true,
            )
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
}
