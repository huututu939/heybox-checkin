package com.heybox.checkin.ui

import android.app.AlarmManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.heybox.checkin.data.PermissionState
import com.heybox.checkin.core.HeyboxConfig
import com.heybox.checkin.BuildConfig
import com.heybox.checkin.data.AccountSummary
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.InboxFeed
import com.heybox.checkin.data.InboxMessage
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.SettingsExport
import com.heybox.checkin.data.UpdateCheck
import com.heybox.checkin.data.UpdateInfo
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.HistoryBackup
import com.heybox.checkin.data.backupImportSummary
import com.heybox.checkin.data.dayKey
import com.heybox.checkin.data.missStreak
import com.kyant.backdrop.backdrops.layerBackdrop
import com.heybox.checkin.ui.theme.LocalBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.heybox.checkin.work.CheckInService
import com.heybox.checkin.work.RunLock
import com.heybox.checkin.work.RunState
import com.heybox.checkin.work.Scheduler
import com.heybox.checkin.widget.Widgets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue



internal enum class HomeTab { Today, Settings }

internal data class Permissions(val notify: Boolean, val battery: Boolean, val exactAlarm: Boolean) {
    val readyCount: Int get() = listOf(notify, battery, exactAlarm).count { it }
}

/**
 * 自动签到的四个相关值总是成对出现（排程开关、下次触发、窗口起止），
 * 收成一份数据传递，避免页签函数一路挂八个散参数。
 */
internal data class AutoPlan(
    val scheduled: Boolean,
    val nextAt: Long,
    val startHour: Int,
    val endHour: Int,
    /** 当前账号被单独暂停：定时开着也不会执行。 */
    val paused: Boolean = false,
)

internal const val SHARE_POST = "1"
internal const val SHARE_GAME = "19"
internal const val SHARE_REVIEW = "31"
internal val SHARE_IDS = listOf(SHARE_POST, SHARE_GAME, SHARE_REVIEW)
internal val TAB_BOTTOM = 190.dp

/**
 * 首页拆成「今天 / 设置」两个页签：
 * 今天 = 状态 + 到账数字 + 下次时间 + 四个任务 + 七天记录，一屏放得下；
 * 设置 = 自动签到、值守、通知、显示、账号、数据与帮助。
 */
@Composable
internal fun HomeScreen(
    context: Context,
    store: SessionStore,
    config: HeyboxConfig,
    accounts: List<AccountSummary>,
    activeSlot: Int,
    appearance: String,
    darkTheme: Boolean,
    resumeTick: Int,
    previewExpired: Boolean = false,
    previewHistory: List<RunRecord>? = null,
    previewUpdate: UpdateInfo? = null,
    previewInbox: List<InboxMessage>? = null,
    onAppearanceChange: (String) -> Unit,
    onSwitchAccount: (Int) -> Unit,
    onAddAccount: () -> Unit,
    onRenameAccount: (Int, String) -> Unit,
    onReloginAccount: (Int) -> Unit,
    onTogglePauseAccount: (Int, Boolean) -> Unit,
    onLogout: () -> Unit,
) {
    var history by remember { mutableStateOf(previewHistory ?: recentHistory(store)) }
    // 两个账号的今日收益并列：切换账号时不用再进账号页逐个数
    var slotEarnings by remember { mutableStateOf<Map<Int, SlotEarning>>(emptyMap()) }
    var tab by remember { mutableStateOf(HomeTab.Today) }
    var showAbout by remember { mutableStateOf(false) }
    var showRecord by remember { mutableStateOf(false) }
    var showAccounts by remember { mutableStateOf(false) }
    var showFaq by remember { mutableStateOf(false) }
    var showData by remember { mutableStateOf(false) }
    var startupHelp by remember { mutableStateOf(false) }
    var askHideRecent by remember { mutableStateOf(false) }
    var plan by remember {
        mutableStateOf(
            AutoPlan(
                scheduled = previewHistory != null || store.scheduledEnabled(),
                nextAt = if (previewHistory != null) previewNextRun() else store.nextTrigger(),
                startHour = store.windowStart(),
                endHour = store.windowEnd(),
                paused = store.paused(),
            ),
        )
    }
    var expired by remember { mutableStateOf(store.sessionExpired() || previewExpired) }
    var hideRecent by remember { mutableStateOf(store.hideFromRecents()) }
    var successNotify by remember { mutableStateOf(store.successNotify()) }
    var nightQuiet by remember { mutableStateOf(store.nightQuiet()) }
    var windowBias by remember { mutableStateOf(store.windowBias()) }
    var enabledShares by remember {
        mutableStateOf(
            if (previewHistory != null) setOf(SHARE_POST, SHARE_GAME, SHARE_REVIEW) else store.enabledShares(),
        )
    }
    var permissions by remember { mutableStateOf(readPermissions(context)) }
    var error by remember { mutableStateOf<String?>(null) }
    var launching by remember { mutableStateOf(false) }
    var sawRunning by remember { mutableStateOf(false) }
    // 启动时自动查一次更新；失败就静默，别拿网络问题烦人
    var update by remember { mutableStateOf(previewUpdate) }
    var showPermissionHelp by remember { mutableStateOf(false) }
    // 公告从 docs/inbox.json 拉取；预置数据只给 debug 走查用，release 走真实缓存。
    var inbox by remember {
        mutableStateOf(previewInbox ?: InboxFeed.decodeCache(store.inboxCache()))
    }
    var inboxReadIds by remember {
        mutableStateOf(if (previewInbox != null) emptySet<String>() else store.inboxReadIds())
    }
    var inboxOpen by remember { mutableStateOf(previewInbox != null) }
    var inboxSyncing by remember { mutableStateOf(false) }
    var inboxCheckedAt by remember {
        mutableStateOf(if (previewInbox != null) System.currentTimeMillis() else store.inboxCheckedAt())
    }
    var inboxCheckOk by remember {
        mutableStateOf(if (previewInbox != null) true else store.inboxCheckOk())
    }
    val inboxScope = rememberCoroutineScope()
    val refreshInbox: () -> Unit = {
        if (previewInbox == null && !inboxSyncing) {
            inboxSyncing = true
            inboxScope.launch {
                try {
                    val result = InboxFeed.fetch()
                    val now = System.currentTimeMillis()
                    store.markInboxChecked(now, result.isSuccess)
                    inboxCheckedAt = now
                    inboxCheckOk = result.isSuccess
                    // 拉取失败只更新同步状态，保留上次缓存；别让一次断网把公告清空。
                    result.getOrNull()?.let { fresh ->
                        inbox = fresh
                        store.setInboxCache(InboxFeed.encodeCache(fresh))
                    }
                } finally {
                    inboxSyncing = false
                }
            }
        }
    }
    // 首启发现设备上已有自动备份时，弹窗问一次要不要恢复
    var foundBackup by remember { mutableStateOf<List<RunRecord>?>(null) }
    LaunchedEffect(Unit) {
        if (previewHistory != null || previewUpdate != null) return@LaunchedEffect
        // 12 小时内查过就不再打 GitHub：未认证接口 60 次/小时/IP，开关几次 App 就会撞 403。
        // 覆盖安装后 versionCode 变了，旧检查时间作废，立刻查一次。
        if (!UpdateCheck.shouldAutoCheck(
                lastCheckedAt = store.updateCheckedAt(),
                lastOk = store.updateCheckOk(),
                checkedVersion = store.updateCheckedVersion(),
                currentVersion = BuildConfig.VERSION_CODE,
            )
        ) {
            return@LaunchedEffect
        }
        val result = UpdateCheck.latest()
        store.markUpdateChecked(BuildConfig.VERSION_CODE, ok = result.isSuccess)
        result.onSuccess { info ->
            val skipped = info.tag == store.skippedVersion()
            if (!skipped && UpdateCheck.isNewer(info.tag, BuildConfig.VERSION_NAME)) update = info
        }
    }
    // 公告冷启动和回前台各查一次；成功 30 分钟内不重复，失败 10 分钟后重试。
    // 失败只改同步状态，缓存里的旧公告继续可读。
    LaunchedEffect(Unit) {
        if (previewInbox != null) return@LaunchedEffect
        // 冷启动强制查一次：用户打开 App 就应该看到新公告，不被上次的时间戳挡住。
        refreshInbox()
    }
    LaunchedEffect(resumeTick) {
        if (previewInbox != null) return@LaunchedEffect
        if (InboxFeed.shouldCheck(store.inboxCheckedAt(), store.inboxCheckOk())) refreshInbox()
    }
    // App 一直开着时，打开收件箱也补一次检查，不用杀进程重进。
    LaunchedEffect(inboxOpen) {
        if (inboxOpen && previewInbox == null &&
            InboxFeed.shouldCheck(store.inboxCheckedAt(), store.inboxCheckOk())
        ) {
            refreshInbox()
        }
    }
    val runningAny by RunState.running.collectAsState()
    val runningSlot by RunState.slot.collectAsState()
    // 另一个账号在后台跑时，当前账号页面不显示「执行中」
    val running = runningAny && runningSlot == activeSlot
    val stage by RunState.stage.collectAsState()
    val todayScroll = rememberScrollState()

    /** 自动签到开关 / 窗口变更影响所有账号，逐个重排；返回当前账号的下次时间给界面用。 */
    fun scheduleAll(): Long {
        if (previewHistory != null) return plan.nextAt
        var next = 0L
        store.accountSlots().forEach { slot ->
            val at = Scheduler.scheduleNext(context, slot)
            if (slot == activeSlot) next = at
        }
        return next
    }
    val settingsScroll = rememberScrollState()

    // 首次进首页时，如果还有权限没开，提醒一次（之后不再打扰）
    LaunchedEffect(Unit) {
        if (previewHistory == null && !store.permissionHelpSeen() && permissions.readyCount < 3) {
            showPermissionHelp = true
        }
    }

    // 重装 / 清数据后，设备里的自动备份是唯一完整历史——问一次要不要恢复。
    // 条件只看「问过没有」：本机已有 1 条失败记录也不能把提示锁死；
    // 本机不比备份少（老用户升级、备份本就是本机写出的）就静默跳过，不打扰
    LaunchedEffect(Unit) {
        if (previewHistory != null) return@LaunchedEffect
        val heyboxId = config.session.heyboxId
        if (store.backupHandled(heyboxId)) return@LaunchedEffect
        val records = withContext(Dispatchers.IO) { HistoryBackup.findBackup(context, heyboxId) } ?: return@LaunchedEffect
        if (store.history().size >= records.size) {
            store.markBackupHandled(heyboxId)
            return@LaunchedEffect
        }
        foundBackup = records
    }

    update?.let { info ->
        UpdateDialog(
            info = info,
            onDismiss = { update = null },
            onSkip = { store.skipVersion(info.tag) },
            resumeTick = resumeTick,
        )
    }

    // 值守设备可能整天不锁屏：过了午夜没有重组，「今天」就还挂在昨天。
    // 睡到下一个零点把自己叫醒一次。放在 showAbout/showRecord 的提前 return 之前——
    // 不然进了记录页 ticker 就离开组合，记录页跨午夜还是昨天的格子
    var dayTick by remember { mutableStateOf(dayKey(System.currentTimeMillis())) }
    LaunchedEffect(Unit) {
        if (previewHistory != null) return@LaunchedEffect
        while (true) {
            val midnight = java.util.Calendar.getInstance().apply {
                add(java.util.Calendar.DAY_OF_YEAR, 1)
                set(java.util.Calendar.HOUR_OF_DAY, 0)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis
            delay((midnight - System.currentTimeMillis()).coerceAtLeast(1_000L))
            dayTick = dayKey(System.currentTimeMillis())
        }
    }

    val inboxUnread = inbox.count { it.id !in inboxReadIds }
    // 收益摘要跟随账号、执行结束、回前台与跨天刷新；preview 只造和预览历史一致的数据
    LaunchedEffect(resumeTick, dayTick, running, accounts, history) {
        slotEarnings = if (previewHistory != null) {
            accounts.associate { account ->
                val current = account.slot == activeSlot
                account.slot to SlotEarning(
                    ranToday = current,
                    executed = current,
                    signed = current,
                    coinDelta = if (current) 300L else 0L,
                    unpaid = false,
                    paused = account.paused,
                )
            }
        } else {
            loadSlotEarnings(context, accounts, activeSlot, history, System.currentTimeMillis())
        }
    }
    val markInboxRead: (String) -> Unit = { id ->
        if (id !in inboxReadIds) {
            store.markInboxRead(id)
            inboxReadIds = store.inboxReadIds()
        }
    }
    val markAllInboxRead: () -> Unit = {
        store.markAllInboxRead(inbox.map { it.id })
        inboxReadIds = store.inboxReadIds()
    }

    if (inboxOpen) {
        InboxScreen(
            messages = inbox,
            readIds = inboxReadIds,
            syncing = inboxSyncing,
            lastCheckedAt = inboxCheckedAt,
            lastCheckOk = inboxCheckOk,
            onBack = { inboxOpen = false },
            onRefresh = refreshInbox,
            onMarkRead = markInboxRead,
            onMarkAllRead = markAllInboxRead,
            onOpenLink = { url -> openUrl(context, url) },
        )
        return
    }
    if (showAccounts) {
        AccountScreen(
            accounts = accounts,
            activeSlot = activeSlot,
            onBack = { showAccounts = false },
            onSwitch = { slot ->
                onSwitchAccount(slot)
                showAccounts = false
            },
            onAdd = { onAddAccount() },
            onRename = onRenameAccount,
            onRelogin = { slot ->
                onReloginAccount(slot)
                showAccounts = false
            },
            onTogglePause = { slot, paused ->
                onTogglePauseAccount(slot, paused)
                // 当前账号的状态就在这一屏上，改完要立刻反映，不能等下一次 resume
                if (slot == activeSlot) {
                    plan = plan.copy(
                        paused = paused,
                        nextAt = when {
                            paused -> 0L
                            previewHistory != null -> plan.nextAt
                            else -> store.nextTrigger()
                        },
                    )
                }
            },
            onLogout = {
                onLogout()
                showAccounts = false
            },
        )
        return
    }
    if (showAbout) {
        AboutScreen(onBack = { showAbout = false }, resumeTick = resumeTick)
        return
    }
    if (showFaq) {
        FaqScreen(onBack = { showFaq = false })
        return
    }
    if (showData) {
        DataScreen(
            store = store,
            onBack = { showData = false },
            onImport = { cfg ->
                SettingsExport.save(store, cfg)
                successNotify = cfg.successNotify
                nightQuiet = cfg.nightQuiet
                windowBias = cfg.windowBias
                enabledShares = store.enabledShares()
                hideRecent = cfg.hideFromRecents
                onAppearanceChange(cfg.appearance)
                plan = plan.copy(
                    scheduled = cfg.scheduled,
                    startHour = cfg.startHour,
                    endHour = cfg.endHour,
                    nextAt = if (cfg.scheduled) scheduleAll() else 0L,
                )
            },
            onHistoryChanged = { history = recentHistory(store) },
        )
        return
    }
    if (showRecord) {
        RecordScreen(
            history = history,
            dayStamp = dayTick,
            accountLabel = accounts.firstOrNull { it.slot == activeSlot }?.alias,
            onBack = { showRecord = false },
        )
        return
    }

    val now = System.currentTimeMillis()
    // 只有同一天的记录才能当「今天」用，否则跨天之后首页会挂着昨天的完成态和增量。
    // 从 history 派生而不是单独存一份：导入备份后两条数据源会短暂不一致
    val todayRecord = history.firstOrNull { isSameLocalDay(it.at, now) }
    val ranToday = todayRecord != null
    val shareDone = todayRecord?.let { run ->
        enabledShares.all { run.taskStates[it] == "finish" }
    } == true
    val status = when {
        running -> TodayStatus.RUNNING
        error != null -> TodayStatus.INCOMPLETE
        ranToday && todayRecord.signed == true && shareDone -> TodayStatus.DONE
        ranToday && todayRecord.signed == true -> TodayStatus.SIGNED
        ranToday && todayRecord.error != null -> TodayStatus.FAILED
        else -> TodayStatus.PENDING
    }
    // 这两行每次重组都会执行，包上 remember；key 带当天日期（午夜 tick 会变），跨天后自然重算
    val cells = remember(history, dayTick) { weekCells(history, now) }
    // 连续没签上也属于「今天该知道的事」：闹钟被 ROM 清掉不会留下失败记录，
    // 只靠记录页等用户自己翻是发现不了的
    val missed = remember(history, dayTick) { missStreak(history, now) }
    val lastFailure = history.firstOrNull { !it.signed && it.error != null }
    val lastReason = lastFailure?.error
    // 登录过期时横幅直接给「重新登录」，比让用户点进记录页自己判断有用
    val needsRelogin = FailureKind.from(lastFailure?.errorKind) == FailureKind.SESSION

    LaunchedEffect(resumeTick) {
        // 预览模式不碰真实状态：不重排闹钟、不覆盖假数据。
        if (previewHistory != null) return@LaunchedEffect
        permissions = readPermissions(context)
        val scheduledNow = store.scheduledEnabled()
        val stored = store.nextTrigger()
        val pausedNow = store.paused()
        val nextAtNow = if (scheduledNow && !pausedNow) {
            when {
                // 正在执行的那次会自己排下一次，这里别抢。
                RunLock.isBusy() || RunState.running.value -> stored
                // 未来的时间不要重新抽签，但要重新落一次闹钟：
                // force-stop / 系统清理会取消 AlarmManager 里的闹钟，只留下 prefs 里的时间。
                stored > System.currentTimeMillis() -> if (Scheduler.rearm(context, stored)) stored else 0L
                else -> Scheduler.scheduleNext(context)
            }
        } else {
            0L
        }
        plan = AutoPlan(scheduledNow, nextAtNow, store.windowStart(), store.windowEnd(), pausedNow)
        expired = store.sessionExpired()
        history = recentHistory(store)
        Widgets.refresh(context)
    }
    LaunchedEffect(running) {
        if (previewHistory != null) return@LaunchedEffect
        launching = false
        if (running) {
            sawRunning = true
            return@LaunchedEffect
        }
        plan = plan.copy(
            scheduled = store.scheduledEnabled(),
            nextAt = store.nextTrigger(),
            startHour = store.windowStart(),
            endHour = store.windowEnd(),
        )
        expired = store.sessionExpired()
        history = recentHistory(store)
        // 只在「这次界面亲眼看到过一次执行结束」后回填错误，
        // 避免冷启动时把昨天留下的失败文案又顶到横幅里。
        if (sawRunning) {
            val result = store.lastResult()
            error = if (result != null && (result.startsWith("失败") || result.startsWith("登录已过期"))) {
                result
            } else {
                null
            }
        }
        Widgets.refresh(context)
    }
    // 服务启动到 RunState 置位之间有个很短的窗口，按钮先锁住，避免连点拉起两次。
    LaunchedEffect(launching) {
        if (launching) {
            delay(2500)
            if (!RunState.isRunning(activeSlot)) launching = false
        }
    }

    val runNow: () -> Unit = {
        if (RunLock.isBusy()) {
            error = "已有一次任务在执行，本次忽略"
        } else {
            error = null
            launching = true
            runCatching { CheckInService.start(context, slot = activeSlot, force = true) }
                .onFailure {
                    launching = false
                    error = "无法启动执行服务：${describe(it)}"
                }
        }
    }

    val pageBackdrop = rememberLayerBackdrop()
    // 底栏要同时折射「页面内容」和「背景光斑」：只取页面层的话，空白处是透明的，玻璃会发灰
    val rootBackdrop = LocalBackdrop.current
    val barBackdrop = if (rootBackdrop != null) {
        rememberCombinedBackdrop(rootBackdrop, pageBackdrop)
    } else {
        pageBackdrop
    }
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .layerBackdrop(pageBackdrop),
        ) {
        when (tab) {
            HomeTab.Today -> TodayTab(
                config = config,
                accounts = accounts,
                slotEarnings = slotEarnings,
                activeSlot = activeSlot,
                status = status,
                running = running,
                expired = expired,
                plan = plan,
                today = todayRecord,
                cells = cells,
                enabledShares = enabledShares,
                error = error,
                launching = launching,
                stage = stage,
                missed = missed,
                lastReason = lastReason,
                needsRelogin = needsRelogin,
                inboxUnread = inboxUnread,
                scroll = todayScroll,
                onRelogin = { onReloginAccount(activeSlot) },
                onSwitchAccount = onSwitchAccount,
                onManageAccounts = { showAccounts = true },
                onRun = runNow,
                onShowRecord = { showRecord = true },
                onToggleShare = { id ->
                    val enabled = store.shareTaskEnabled(id)
                    store.setShareTaskEnabled(id, !enabled)
                    enabledShares = store.enabledShares()
                },
                onInbox = { inboxOpen = true },
            )

            HomeTab.Settings -> SettingsTab(
                plan = plan,
                accounts = accounts,
                activeSlot = activeSlot,
                permissions = permissions,
                hideRecent = hideRecent,
                appearance = appearance,
                successNotify = successNotify,
                nightQuiet = nightQuiet,
                error = error,
                scroll = settingsScroll,
                onToggleScheduled = { enabled ->
                    store.setScheduled(enabled)
                    plan = plan.copy(
                        scheduled = enabled,
                        nextAt = if (enabled) {
                            scheduleAll()
                        } else {
                            Scheduler.cancelAll(context)
                            0L
                        },
                    )
                },
                onWindow = { newStart, newEnd ->
                    store.setWindow(newStart, newEnd)
                    plan = plan.copy(
                        startHour = newStart,
                        endHour = newEnd,
                        nextAt = if (plan.scheduled) scheduleAll() else plan.nextAt,
                    )
                },
                windowBias = windowBias,
                onWindowBias = { style ->
                    store.setWindowBias(style)
                    windowBias = style
                    // 已排定的闹钟还按旧样式抽的时刻，换样式就重抽一次
                    plan = plan.copy(
                        nextAt = if (plan.scheduled) scheduleAll() else plan.nextAt,
                    )
                },
                onToggleHideRecent = { enabled ->
                    if (enabled) {
                        askHideRecent = true
                    } else {
                        store.setHideFromRecents(false)
                        hideRecent = false
                    }
                },
                onSuccessNotify = { enabled ->
                    store.setSuccessNotify(enabled)
                    successNotify = enabled
                },
                onNightQuiet = { enabled ->
                    store.setNightQuiet(enabled)
                    nightQuiet = enabled
                },
                onFix = { target ->
                    when (target) {
                        "notify" -> openAppSettings(context)
                        "battery" -> requestIgnoreBattery(context)
                        "alarm" -> requestExactAlarm(context)
                    }
                },
                onAutostart = { startupHelp = true },
                onAppearanceChange = onAppearanceChange,
                onFaq = { showFaq = true },
                onAbout = { showAbout = true },
                onManageAccounts = { showAccounts = true },
                onData = { showData = true },
                onLogout = onLogout,
                store = store,
            )
        }
        }

        LiquidBottomBar(
            modifier = Modifier.align(Alignment.BottomCenter),
            backdrop = barBackdrop,
            tab = tab,
            darkTheme = darkTheme,
            onTab = { tab = it },
        )

        if (showPermissionHelp) {
        PermissionHelpDialog(
            permissions = permissions,
            onGoSettings = {
                showPermissionHelp = false
                store.markPermissionHelpSeen()
                tab = HomeTab.Settings
            },
            onDismiss = {
                showPermissionHelp = false
                store.markPermissionHelpSeen()
            },
        )
    }

    if (askHideRecent) {
            GlassDialog(onDismissRequest = { askHideRecent = false }) {
                DialogTitle("先在最近任务里锁定盒签")
                Spacer(Modifier.height(10.dp))
                DialogBody(
                    "开启后，离开 App 时会结束任务，多任务里不再留下盒签卡片。\n\n" +
                        "请先在最近任务里长按盒签卡片并锁定，再回来开启：没锁定时卡片直接消失，" +
                        "系统可能顺手把进程一起回收，定时闹钟也会失效，只能重新打开 App 补排。\n\n" +
                        "锁定后点下面的按钮。",
                )
                DialogActions(
                    primary = "已锁定，开启",
                    onPrimary = {
                        store.setHideFromRecents(true)
                        hideRecent = true
                        askHideRecent = false
                    },
                    onSecondary = { askHideRecent = false },
                )
            }
        }

        if (startupHelp) {
            StartupHelpDialog(
                onDismiss = { startupHelp = false },
                onOpenSettings = {
                    startupHelp = false
                    openStartupSettings(context)
                },
            )
        }

        foundBackup?.let { records ->
            GlassDialog(onDismissRequest = {
                store.markBackupHandled(config.session.heyboxId)
                foundBackup = null
            }) {
                DialogTitle("发现签到备份")
                Spacer(Modifier.height(10.dp))
                DialogBody(
                    remember(foundBackup) {
                        backupImportSummary(records, store.history().map { dayKey(it.at) }.toSet())
                    },
                )
                DialogActions(
                    primary = "导入",
                    onPrimary = {
                        store.mergeHistory(records)
                        store.markBackupHandled(config.session.heyboxId)
                        history = recentHistory(store)
                        Widgets.refresh(context)
                        foundBackup = null
                    },
                    secondary = "不用",
                    onSecondary = {
                        store.markBackupHandled(config.session.heyboxId)
                        foundBackup = null
                    },
                )
            }
        }
    }
}

/* ------------------------------------------------------------------ 今天 */

/** 历史为空时（旧版本只存了一份最近记录）退回用那一条补位，避免「最近七天」直接空着。 */
private fun recentHistory(store: SessionStore): List<RunRecord> =
    store.history().ifEmpty { listOfNotNull(store.loadRun()) }

/**
 * 每个账号在今天留下的一条记录（只看同一天的）。
 * 当前账号用页面里已经读好的历史，另一个账号直接读它自己的槽位。
 */
private fun loadSlotEarnings(
    context: Context,
    accounts: List<AccountSummary>,
    activeSlot: Int,
    activeHistory: List<RunRecord>,
    now: Long,
): Map<Int, SlotEarning> = accounts.associate { account ->
    val record = if (account.slot == activeSlot) {
        activeHistory.firstOrNull { isSameLocalDay(it.at, now) }
    } else {
        SessionStore(context, account.slot).history().firstOrNull { isSameLocalDay(it.at, now) }
    }
    account.slot to SlotEarning(
        ranToday = record != null,
        executed = record?.executed == true,
        signed = record?.signed == true,
        coinDelta = record?.coinDelta ?: 0L,
        unpaid = record?.signUnpaid == true,
        paused = account.paused,
    )
}

internal fun readPermissions(context: Context): Permissions = Permissions(
    notify = PermissionState.notificationsAllowed(context),
    battery = PermissionState.batteryAllowed(context),
    exactAlarm = PermissionState.exactAlarmAllowed(context),
)

internal fun requestIgnoreBattery(context: Context) {
    val manager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    if (manager.isIgnoringBatteryOptimizations(context.packageName)) return
    startActivityKept(
        context,
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

internal fun requestExactAlarm(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    if (manager.canScheduleExactAlarms()) return
    startActivityKept(
        context,
        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

internal fun openAppSettings(context: Context) {
    startActivityKept(
        context,
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

/** 各家 ROM 的自启动页都不是公开 API：按最常见的几个组件名依次尝试，全部失败就退回应用详情。 */
internal fun openStartupSettings(context: Context) {
    val candidates = listOf(
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
        ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
        ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
        ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
    )
    for (component in candidates) {
        val launched = startActivityKept(
            context,
            Intent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        if (launched) return
    }
    openAppSettings(context)
}
