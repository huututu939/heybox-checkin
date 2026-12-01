package com.heybox.checkin.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.AccountSummary
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.SettingsExport
import com.heybox.checkin.data.SharedSettings
import com.heybox.checkin.data.backupImportSummary
import com.heybox.checkin.data.dayKey
import com.heybox.checkin.data.recordsFromJson
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext



/**
 * 设置页：自动、值守、通知、显示、其他五组。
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
    onAbout: () -> Unit,
    onManageAccounts: () -> Unit,
    onLogout: () -> Unit,
    store: SessionStore,
    onImport: (SharedSettings) -> Unit,
    onHistoryChanged: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 退出会清掉登录态、历史和定时，先问一句，免得误触
    var askLogout by remember { mutableStateOf(false) }
    var exportText by remember { mutableStateOf<String?>(null) }
    var importOpen by remember { mutableStateOf(false) }
    var selfCheckOpen by remember { mutableStateOf(false) }
    var pushOpen by remember { mutableStateOf(false) }
    // 弹窗里改了任一渠道后 +1：设置页那行的「已开启 N 个」要跟着重算
    var pushRevision by remember { mutableStateOf(0) }
    // 备份导入：选完文件先确认再写入；选错了给一句能行动的提示
    var pendingImport by remember { mutableStateOf<List<RunRecord>?>(null) }
    var importMessage by remember { mutableStateOf<String?>(null) }
    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // 读文件 + 解析放 IO 线程：一年备份上百 KB，主线程读会让界面顿一下
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        stream.readBytes().toString(Charsets.UTF_8)
                    }
                }.getOrNull()
            }
            val records = text?.let { recordsFromJson(it) }
            if (records.isNullOrEmpty()) {
                importMessage = "没有读到盒签备份。选「导出备份」生成的 JSON 文件。"
            } else {
                pendingImport = records
            }
        }
    }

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
        }

        GroupLabel("其他")
        Card {
            ChevronRow(
                text = "账号与登录",
                glyph = RowGlyph.Account,
                note = if (accounts.size > 1) "已登录 ${accounts.size} 个" else null,
                onClick = onManageAccounts,
            )
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("关于盒签", RowGlyph.Info, onClick = onAbout)
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("导出签到记录", RowGlyph.Table, onClick = {
                shareHistoryCsv(context, store.history(), store.load()?.session?.heyboxId?.takeLast(4))
            })
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("导出备份", RowGlyph.Export, onClick = {
                shareHistoryJson(context, store.history(), store.load()?.session?.heyboxId?.takeLast(4))
            })
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("导入备份", RowGlyph.Import, onClick = {
                // 文件选择器在系统侧：「最近任务隐藏」开启时离开瞬间任务可能被结束，
                // 选完回来回调就丢了——和其他外部跳转一样先置位
                com.heybox.checkin.ui.MainActivity.skipHideOnLeave = true
                pickBackup.launch(arrayOf("*/*"))
            })
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("导出配置", RowGlyph.Export, onClick = {
                exportText = SettingsExport.encode(SettingsExport.read(store))
            })
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("导入配置", RowGlyph.Import, onClick = { importOpen = true })
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("退出登录", RowGlyph.Exit, onClick = { askLogout = true })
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

    exportText?.let { text ->
        GlassDialog(onDismissRequest = { exportText = null }) {
            DialogTitle("导出配置")
            Spacer(Modifier.height(8.dp))
            DialogBody("复制这段文字，换台机器后在「导入配置」里粘贴。只含定时、外观、通知这些偏好，不含账号和密钥；分享开关只对当前账号生效。")
            Spacer(Modifier.height(10.dp))
            SelectionContainer {
                Text(text, style = NumberTiny, color = Ink.ink, fontSize = 11.sp, lineHeight = 17.sp)
            }
            DialogActions(
                primary = "复制",
                onPrimary = {
                    copyText(context, "盒签配置", text)
                    exportText = null
                },
                secondary = "关闭",
                onSecondary = { exportText = null },
            )
        }
    }

    if (importOpen) {
        val decoded = remember { SettingsExport.decode(readClipText(context).orEmpty()) }
        GlassDialog(onDismissRequest = { importOpen = false }) {
            DialogTitle("导入配置")
            Spacer(Modifier.height(8.dp))
            if (decoded == null) {
                DialogBody("剪贴板里没有盒签配置。先在旧机器的「导出配置」里复制一段，再回来。")
                DialogActions(
                    primary = "知道了",
                    onPrimary = { importOpen = false },
                    secondary = null,
                )
            } else {
                    DialogBody(
                        "将导入：\n" +
                            "每天自动签到 ${if (decoded.scheduled) "开启" else "关闭"}\n" +
                            "执行时段 ${"%02d:00".format(decoded.startHour)} – ${"%02d:00".format(decoded.endHour)}\n" +
                            "抽签样式 ${if (decoded.windowBias == SessionStore.WINDOW_BIAS_EARLY) "尽量早上" else "全天散布"}\n" +
                            "分享任务 ${decoded.shares.size} 项\n" +
                            "最近任务隐藏 ${if (decoded.hideFromRecents) "开启" else "关闭"}\n" +
                            "成功通知 ${if (decoded.successNotify) "开启" else "关闭"} · 夜间静音 ${if (decoded.nightQuiet) "开启" else "关闭"}\n" +
                            "外观 ${when (decoded.appearance) { "light" -> "白天"; "dark" -> "夜间"; else -> "跟随系统" }}",
                    )
                DialogActions(
                    primary = "导入",
                    onPrimary = {
                        onImport(decoded)
                        importOpen = false
                    },
                    secondary = "取消",
                    onSecondary = { importOpen = false },
                )
            }
        }
    }

    pendingImport?.let { records ->
        GlassDialog(onDismissRequest = { pendingImport = null }) {
            DialogTitle("导入备份")
            Spacer(Modifier.height(8.dp))
            // 全量历史 + 求交集只算一次，别在弹窗的每次重组里重读 JSON
            DialogBody(
                remember(pendingImport) {
                    backupImportSummary(records, store.history().map { dayKey(it.at) }.toSet())
                },
            )
            DialogActions(
                primary = "导入",
                onPrimary = {
                    store.mergeHistory(records)
                    pendingImport = null
                    onHistoryChanged()
                },
                secondary = "取消",
                onSecondary = { pendingImport = null },
            )
        }
    }

    importMessage?.let { message ->
        GlassDialog(onDismissRequest = { importMessage = null }) {
            DialogTitle("导入备份")
            Spacer(Modifier.height(8.dp))
            DialogBody(message)
            DialogActions(
                primary = "知道了",
                onPrimary = { importMessage = null },
                secondary = null,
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
