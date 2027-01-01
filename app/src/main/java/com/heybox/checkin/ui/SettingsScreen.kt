package com.heybox.checkin.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.keepAliveSnapshot
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember



/**
 * 设置页：自动、通知、显示、工具、更多五组。
 *
 * 分组是按「多久用一次」排的，不是按功能模块：每天要看的开关在前，
 * 排查问题的工具在「工具」，低频的四个入口收成一张 2×2 网格。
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
    onAppearanceChange: (String, Offset?) -> Unit,
    onFaq: () -> Unit,
    onAbout: () -> Unit,
    onManageAccounts: () -> Unit,
    onData: () -> Unit,
    onStatus: () -> Unit,
    onKeepAlive: () -> Unit,
    onRewardAudit: () -> Unit,
    onSearch: () -> Unit = {},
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
    val bounce = rememberBounceOverscroll()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll, overscrollEffect = bounce)
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 150.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                ToolbarPill(
                    text = "盒签 ${com.heybox.checkin.BuildConfig.VERSION_NAME}",
                    icon = { RowIcon(RowGlyph.Shield, iconSize = 14.dp) },
                )
            }
            Spacer(Modifier.width(8.dp))
            ToolbarCircle(onClick = onSearch, description = "搜索") {
                SearchGlyph(Modifier.size(19.dp), Ink.ink)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "设置",
            style = AppType.pageTitle,
            color = Ink.ink,
            modifier = Modifier.padding(start = 2.dp),
        )

        GroupLabel("自动", first = true)
        Card {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .padding(horizontal = 18.dp, vertical = 8.dp),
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
                    Text("每天自动签到", style = AppType.rowTitle, color = Ink.ink)
                    if (state.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            state,
                            style = AppType.rowSub,
                            color = Ink.ink2,
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                AppSwitch(
                    checked = plan.scheduled,
                    onCheckedChange = onToggleScheduled,
                    contentDescription = "每天自动签到",
                )
            }
            RowDivider(inset = 18.dp)
            Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                Text("执行时段", style = AppType.rowTitle, color = Ink.ink)
                Spacer(Modifier.height(10.dp))
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    // 大字号或窄屏时两个步进器上下排：横排时 44dp 触控区会把
                    // 时间数字和按钮挤出卡片。411dp 屏在 1.0 字号下内容区约 335dp，仍走横排。
                    val stack = LocalDensity.current.fontScale > 1.3f || maxWidth < 315.dp
                    val startStepper: @Composable (Modifier) -> Unit = { m ->
                        HourStepper(
                            label = "开始",
                            hour = plan.startHour,
                            canDec = plan.startHour > 0,
                            canInc = plan.startHour + 2 <= plan.endHour,
                            modifier = m,
                            onChange = { onWindow(it, plan.endHour) },
                        )
                    }
                    val endStepper: @Composable (Modifier) -> Unit = { m ->
                        HourStepper(
                            label = "结束",
                            hour = plan.endHour,
                            canDec = plan.endHour - 2 >= plan.startHour,
                            canInc = plan.endHour < 24,
                            modifier = m,
                            onChange = { onWindow(plan.startHour, it) },
                        )
                    }
                    if (stack) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            startStepper(Modifier.fillMaxWidth())
                            endStepper(Modifier.fillMaxWidth())
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            startStepper(Modifier.weight(1f))
                            endStepper(Modifier.weight(1f))
                        }
                    }
                }
            }
            RowDivider(inset = 18.dp)
            Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                Text("抽签样式", style = AppType.rowTitle, color = Ink.ink)
                Spacer(Modifier.height(10.dp))
                val biasOptions = listOf(
                    SessionStore.WINDOW_BIAS_UNIFORM to "全天散布",
                    SessionStore.WINDOW_BIAS_EARLY to "尽量早上",
                )
                SegmentedControl(
                    options = biasOptions,
                    selected = biasOptions.firstOrNull { it.first == windowBias } ?: biasOptions[0],
                    onSelect = { onWindowBias(it.first) },
                    label = { it.second },
                )
            }
        }

        GroupLabel("通知")
        Card {
            ToggleRow(
                title = "签到成功后通知",
                note = "关闭后只提醒失败和漏签",
                checked = successNotify,
                onChange = onSuccessNotify,
            )
            RowDivider(inset = 18.dp)
            ToggleRow(
                title = "夜间静音",
                note = "${SessionStore.QUIET_START_HOUR}:00–${SessionStore.QUIET_END_HOUR}:00 成功不提醒，失败照常",
                checked = nightQuiet,
                onChange = onNightQuiet,
            )
            RowDivider(inset = 18.dp)
            val enabledPush = remember(pushRevision) { store.enabledPushCount() }
            ChevronRow(
                text = "推送渠道",
                status = if (enabledPush > 0) "已开启 $enabledPush 个" else "未开启",
                onClick = { pushOpen = true },
            )
        }

        GroupLabel("显示")
        Card {
            Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                Text("外观", style = AppType.rowTitle, color = Ink.ink)
                Spacer(Modifier.height(10.dp))
                val appearanceCenters = remember { mutableStateMapOf<String, Offset>() }
                val appearanceOptions = listOf(
                    "auto" to "跟随系统",
                    "light" to "白天",
                    "dark" to "夜间",
                )
                SegmentedControl(
                    options = appearanceOptions,
                    selected = appearanceOptions.firstOrNull { it.first == appearance } ?: appearanceOptions[0],
                    onSelect = { (mode, _) -> onAppearanceChange(mode, appearanceCenters[mode]) },
                    label = { it.second },
                    optionModifier = { (mode, _) ->
                        Modifier.onGloballyPositioned { coords ->
                            appearanceCenters[mode] = coords.localToRoot(
                                Offset(coords.size.width / 2f, coords.size.height / 2f),
                            )
                        }
                    },
                )
            }
            RowDivider(inset = 18.dp)
            ToggleRow(title = "最近任务隐藏", note = null, checked = hideRecent, onChange = onToggleHideRecent)
        }

        GroupLabel("工具")
        Card {
            val keepAlive = keepAliveSnapshot(context, store)
            // 这一组以前叫「值守」，但里面装的是五个不同性质的工具入口，
            // 「值守」两个字盖不住。名字改成「工具」，图形也各归各：
            // 以前五个入口有四个用同一个对勾，用户只能靠读文字分辨。
            ChevronRow(
                text = "保活向导",
                glyph = RowGlyph.Shield,
                status = if (keepAlive.pendingCount == 0) "已就绪" else "还差 ${keepAlive.pendingCount} 项",
                onClick = onKeepAlive,
            )
            RowDivider(inset = 18.dp)
            ChevronRow("奖励对账", RowGlyph.Scale, onClick = onRewardAudit)
            RowDivider(inset = 18.dp)
            ChevronRow("运行状态", RowGlyph.Pulse, onClick = onStatus)
            RowDivider(inset = 18.dp)
            ChevronRow("运行自检", RowGlyph.Search, onClick = { selfCheckOpen = true })
            RowDivider(inset = 18.dp)
            ChevronRow("快捷设置磁贴", RowGlyph.Tiles, onClick = { tileGuideOpen = true })
        }

        GroupLabel("更多")
        EntryGrid(
            items = listOf(
                EntryItem("accounts", "账号与平台", RowGlyph.Account),
                EntryItem("data", "数据与备份", RowGlyph.Box),
                EntryItem("faq", "常见问题", RowGlyph.Question),
                EntryItem("about", "关于盒签", RowGlyph.Info),
            ),
        ) { item ->
            when (item.id) {
                "accounts" -> onManageAccounts()
                "data" -> onData()
                "faq" -> onFaq()
                "about" -> onAbout()
            }
        }

        error?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, style = AppType.note, color = Ink.error)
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
            Text("1  下拉通知栏两次，展开完整快捷设置", style = AppType.rowSub, color = Ink.ink)
            Spacer(Modifier.height(6.dp))
            Text("2  点右下角编辑按钮", style = AppType.rowSub, color = Ink.ink)
            Spacer(Modifier.height(6.dp))
            Text("3  把「盒签」拖到第一屏", style = AppType.rowSub, color = Ink.ink)
            Spacer(Modifier.height(14.dp))
            Text(
                "部分机型需要在系统里允许「盒签」后台活动，否则磁贴点不动。",
                style = AppType.caption,
                color = Ink.ink2,
            )
            DialogActions(
                primary = "知道了",
                onPrimary = { tileGuideOpen = false },
                secondary = null,
            )
        }
    }
}
