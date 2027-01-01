package com.heybox.checkin.ui

import android.app.AlarmManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.LocalAtmosphere
import com.heybox.checkin.ui.theme.nativeAtmosphere
import kotlin.math.abs
import kotlinx.coroutines.launch
import com.heybox.checkin.core.platform.PlatformRecordSync
import com.heybox.checkin.core.platform.mihoyo.mihoyoGameNames
import com.heybox.checkin.data.BackupRestore
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.ACHIEVEMENTS
import com.heybox.checkin.data.AchievementCenter
import com.heybox.checkin.data.AchievementDef
import com.heybox.checkin.data.AchievementRarity
import com.heybox.checkin.data.AchievementStore
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.ApkInstaller
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.AutoUpdate
import com.heybox.checkin.data.HistoryBackup
import com.heybox.checkin.data.InboxFeed
import com.heybox.checkin.data.InboxMessage
import com.heybox.checkin.data.KNOWN_GAMES
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.data.RomFamily
import com.heybox.checkin.data.romFamily
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.SettingsExport
import com.heybox.checkin.data.SessionHealth
import com.heybox.checkin.data.UpdateCheck
import com.heybox.checkin.data.UpdateInfo
import com.heybox.checkin.data.decodeUpdateInfo
import com.heybox.checkin.data.encode
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.backupImportSummary
import com.heybox.checkin.data.dayKey
import com.heybox.checkin.data.missStreak
import com.heybox.checkin.ui.theme.LocalBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.heybox.checkin.work.CheckInService
import com.heybox.checkin.work.RunLock
import com.heybox.checkin.work.RunState
import com.heybox.checkin.work.Scheduler
import com.heybox.checkin.widget.Widgets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal const val SHARE_POST = "1"
internal const val SHARE_GAME = "19"
internal const val SHARE_REVIEW = "31"
internal val SHARE_IDS = listOf(SHARE_POST, SHARE_GAME, SHARE_REVIEW)

/**
 * 两次经验补账之间的最小间隔。
 *
 * B 站经验是服务端异步结算的：任务刚做完时流水里常常还没有那笔，
 * 隔一两分钟才出现。补账查得太早会白查一次，所以留个间隔再查；
 * 但也不能太长——半小时的间隔会让「经验已经到账、记录还写着未入账」持续小半天。
 */
private const val EXP_SYNC_GAP_MS = 5 * 60_000L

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
    /** 下次执行是哪种排班；见 [com.heybox.checkin.data.NextKind]。 */
    val nextKind: String = com.heybox.checkin.data.NextKind.NONE,
)

internal data class Permissions(val notify: Boolean, val battery: Boolean, val exactAlarm: Boolean) {
    val readyCount: Int get() = listOf(notify, battery, exactAlarm).count { it }
}

/**
 * 首页的二级页。
 *
 * 一次只显示一个；切换时用 [AnimatedContent] 过渡，
 * [order] 决定是「推进下一层」还是「退回上一层」。
 */
private sealed interface HomePage {
    data object Main : HomePage
    data object Inbox : HomePage
    data class Detail(val entry: AccountEntry) : HomePage
    data object Accounts : HomePage
    data object About : HomePage
    data object Faq : HomePage
    data object Data : HomePage
    data object Status : HomePage
    data object KeepAlive : HomePage
    data object RewardAudit : HomePage
    data object MonthlyReport : HomePage
    data object Gains : HomePage
    data object Achievements : HomePage
    data class AnnualReport(val year: Int) : HomePage
    data object Transfer : HomePage
    data object Picker : HomePage
    data class Login(val platform: Platform) : HomePage
    data class Custom(val slot: Int? = null) : HomePage
}

/**
 * 首页：今天 / 记录 / 设置三个页签。
 *
 * 今天页是统一签到看板——所有平台的所有账号平铺在一屏；
 * 点某张卡进该账号的详情，平台差异都在那一层里。
 */
@Composable
internal fun HomeScreen(
    context: Context,
    store: SessionStore,
    accounts: List<AccountEntry>,
    appearance: String,
    darkTheme: Boolean,
    resumeTick: Int,
    /** 页面内容的后景，由 App 层创建：弹窗也要折射它，所以不在这儿另开一份。 */
    pageBackdrop: com.kyant.backdrop.backdrops.LayerBackdrop,
    previewHistory: Map<Platform, List<RunRecord>>? = null,
    /** 走查用：今天每个账号各自的记录。收益按账号合并，不能按平台共用一份。 */
    previewToday: Map<AccountRef, RunRecord>? = null,
    previewUpdate: UpdateInfo? = null,
    previewInbox: List<InboxMessage>? = null,
    /** 走查用：直接落在指定页签，不点也能看。 */
    previewTab: HomeTab? = null,
    /** 走查用：假装正在执行，检查执行中的界面。 */
    previewRunning: Boolean = false,
    /** 走查用：循环演示「待执行 → 执行中 → 已完成」，专门看完成那一刻的动效。 */
    previewMotion: Boolean = false,
    /** 走查用：所有账号都已完成（看「重跑全部」长按按钮与全完成首屏）。 */
    previewAllDone: Boolean = false,
    /** 走查用：直接打开运行状态页。 */
    previewStatus: Boolean = false,
    /** 走查用：直接打开保活向导。 */
    previewKeepAlive: Boolean = false,
    /** 走查用：保活向导显示哪一类 ROM 文案（xiaomi/vivo/...）。 */
    previewKeepAliveRom: String? = null,
    /** 走查用：直接打开奖励对账页。 */
    previewAudit: Boolean = false,
    /** 走查用：直接打开月报页。 */
    previewReport: Boolean = false,
    /** 走查用：直接打开成就页。 */
    previewAchievements: Boolean = false,
    /** 走查用：直接弹成就全屏庆祝（演示合并 3 枚）。 */
    previewAchievementCelebration: Boolean = false,
    /** 走查用：直接弹成就胶囊提示。 */
    previewAchievementToast: Boolean = false,
    /** 走查用：直接打开今年年度报告。 */
    previewAnnual: Boolean = false,
    /** 走查用：直接打开全局搜索层。 */
    previewSearch: Boolean = false,
    /** 走查用：全局搜索层的初始关键词。 */
    previewSearchQuery: String? = null,
    /** 走查用：直接打开换机迁移页；可指定 home/send/passphrase/scan/preview/result。 */
    previewMigration: String? = null,
    /** 从通知进来时打开奖励对账页一次。 */
    openAuditRequest: Boolean = false,
    onOpenAuditConsumed: () -> Unit = {},
    /** 从月报通知进来时打开月报页一次。 */
    openReportRequest: Boolean = false,
    onOpenReportConsumed: () -> Unit = {},
    onAppearanceChange: (String, Offset?) -> Unit,
    onAccountsChanged: () -> Unit,
    onAddPlatform: (Platform) -> Unit,
    onLoggedInPlatform: (Platform, Map<String, String>, String, String?) -> Unit,
    reloginRequest: AccountRef? = null,
    onReloginRequestConsumed: () -> Unit = {},
    repairRequest: AccountRef? = null,
    onRepairRequestConsumed: () -> Unit = {},
    /** 桌面快捷方式进来时要做的事；run_all / status / record。 */
    shortcutRequest: String? = null,
    onShortcutConsumed: () -> Unit = {},
    openStatusRequest: Boolean = false,
    onOpenStatusConsumed: () -> Unit = {},
    /** 小黑盒登录成功后回到今天根页，避免停留在进入登录前的二级页。 */
    resetToMainTick: Int = 0,
    onReloginAccount: (AccountRef) -> Unit,
    onLogoutAccount: (AccountRef) -> Unit,
) {
    var tab by remember { mutableStateOf(previewTab ?: HomeTab.Today) }
    var detailRef by remember { mutableStateOf<AccountRef?>(null) }
    var showInbox by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showFaq by remember { mutableStateOf(false) }
    var showData by remember { mutableStateOf(false) }
    var showStatus by remember { mutableStateOf(previewStatus) }
    var showKeepAlive by remember { mutableStateOf(previewKeepAlive) }
    var showAudit by remember { mutableStateOf(previewAudit) }
    var showReport by remember { mutableStateOf(previewReport) }
    var showGains by remember { mutableStateOf(false) }
    var showAchievements by remember { mutableStateOf(previewAchievements) }
    var searchOpen by remember { mutableStateOf(previewSearch) }
    var annualYear by remember {
        mutableStateOf<Int?>(if (previewAnnual) java.time.LocalDate.now().year else null)
    }
    var showTransfer by remember { mutableStateOf(previewMigration != null) }
    var showAccounts by remember { mutableStateOf(false) }
    var showPicker by remember { mutableStateOf(false) }
    var showCustom by remember { mutableStateOf(false) }
    // 从账号详情直接打开某条自定义配方时带上槽位；null 表示从列表进入
    var customSlot by remember { mutableStateOf<Int?>(null) }
    var loginPlatform by remember { mutableStateOf<Platform?>(null) }
    // 重登时复用同一个账号槽位；null 表示这是「添加新账号」
    var reloginRef by remember { mutableStateOf<AccountRef?>(null) }
    var askHideRecent by remember { mutableStateOf(false) }
    var foundBackup by remember { mutableStateOf<BackupRestore.Plan?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    var plan by remember {
        val initial = if (previewHistory != null) {
            previewNextRun() to com.heybox.checkin.data.NextKind.MAIN
        } else {
            earliestNext(context, accounts)
        }
        mutableStateOf(
            AutoPlan(
                scheduled = previewHistory != null || store.scheduledEnabled(),
                nextAt = initial.first,
                startHour = store.windowStart(),
                endHour = store.windowEnd(),
                paused = false,
                nextKind = initial.second,
            ),
        )
    }
    var permissions by remember { mutableStateOf(readPermissions(context)) }
    var hideRecent by remember { mutableStateOf(store.hideFromRecents()) }
    var successNotify by remember { mutableStateOf(store.successNotify()) }
    var nightQuiet by remember { mutableStateOf(store.nightQuiet()) }
    var windowBias by remember { mutableStateOf(store.windowBias()) }
    var enabledShares by remember {
        mutableStateOf(if (previewHistory != null) setOf(SHARE_POST, SHARE_GAME, SHARE_REVIEW) else store.enabledShares())
    }
    // 分享开关是按小黑盒账号（槽位）存的：详情页要读对应槽位，不能都读 0 号槽
    var sharesRevision by remember { mutableStateOf(0) }
    // 上次运行留下的「已知新版本」：进程被杀也不丢，预下载能接着来
    val restoredUpdate = remember {
        if (previewUpdate != null) {
            previewUpdate
        } else {
            decodeUpdateInfo(store.pendingUpdate())?.takeIf { info ->
                info.tag != store.skippedVersion() &&
                    UpdateCheck.isNewer(info.tag, com.heybox.checkin.BuildConfig.VERSION_NAME)
            }
        }
    }
    var update by remember { mutableStateOf(previewUpdate) }
    // 已知的新版本。弹窗点「稍后」后仍留着：切到 Wi-Fi 或重新回到 App 时自动预下载。
    var pendingUpdate by remember { mutableStateOf(previewUpdate ?: restoredUpdate) }
    var showPermissionHelp by remember { mutableStateOf(false) }
    var inbox by remember {
        mutableStateOf(previewInbox ?: InboxFeed.decodeCache(store.inboxCache()))
    }
    // 反馈邮箱从仓库的收件箱 JSON 下发并缓存在本机；换邮箱不用发版
    var feedbackEmail by remember {
        mutableStateOf(
            previewInbox?.let { InboxFeed.feedbackEmailFrom(it) }
                ?: com.heybox.checkin.data.sanitizeFeedbackEmail(store.feedbackEmail()),
        )
    }
    var inboxReadIds by remember {
        mutableStateOf(if (previewInbox != null) emptySet<String>() else store.inboxReadIds())
    }
    var inboxOpen by remember { mutableStateOf(previewInbox != null) }
    var inboxSyncing by remember { mutableStateOf(false) }
    var inboxCheckedAt by remember { mutableStateOf(if (previewInbox != null) System.currentTimeMillis() else store.inboxCheckedAt()) }
    var inboxCheckOk by remember { mutableStateOf(if (previewInbox != null) true else store.inboxCheckOk()) }
    val inboxScope = rememberCoroutineScope()

    // 值守设备可能整天不锁屏：过了午夜没有重组，「今天」就还挂在昨天
    var dayTick by remember { mutableStateOf(dayKey(System.currentTimeMillis())) }
    // 一次执行结束后要让卡片状态重新算：RunState 落回 false 时 +1
    var dataTick by remember { mutableStateOf(0) }
    // 走查用的待执行时刻：两小时后的整分。假账号没有真闹钟，卡片与顶部汇总共用这一个值，
    // 免得两处各写一套显得对不上；晚上走查正好能看到跨天的「M/d HH:mm」。
    val previewPendingAt = remember(previewHistory) {
        (System.currentTimeMillis() / 60_000L + 120) * 60_000L
    }
    // B 站经验是异步结算的：回到 App 时补一次账，别让当天记录一直停在「经验 +0」。
    // 半小时最多试一次，免得来回切 App 反复打接口。
    var lastExpSync by remember { mutableStateOf(0L) }
    // 「执行 N」点下到服务真正置位之间有一个空窗，双击会起两条串行循环
    var startingAll by remember { mutableStateOf(false) }

    /** 起服务失败：当场用胶囊提示告诉用户，别只在设置页留一行永远不消的红字。 */
    fun reportStartFailure(failure: Throwable) {
        val text = "无法启动执行服务：${describe(failure)}"
        error = text
        ToastCenter.show(context, text, ToastKind.Error)
    }

    LaunchedEffect(resumeTick) {
        if (previewHistory != null) return@LaunchedEffect
        val now = System.currentTimeMillis()
        if (now - lastExpSync < EXP_SYNC_GAP_MS) return@LaunchedEffect
        if (!PlatformRecordSync.pending(context)) return@LaunchedEffect
        lastExpSync = now
        // 查到经验落账才算补完；没查到就等下次回前台再查一次
        if (PlatformRecordSync.refreshToday(context)) dataTick++
    }
    // 运行态：哪个账号在跑、跑到哪一步。放在 states 之前，卡片要用它。
    val runningAny by RunState.running.collectAsStateWithLifecycle()
    val runningAccount by RunState.account.collectAsStateWithLifecycle()
    val stage by RunState.stage.collectAsStateWithLifecycle()
    // 走查用：预览时假造一个正在跑的账号，执行中的界面才看得见
    val previewRunningRef = remember(previewRunning, accounts) {
        if (!previewRunning) null
        else accounts.firstOrNull { it.ref == AccountRef(Platform.BILIBILI, 0) }?.ref
            ?: accounts.firstOrNull()?.ref
    }
    val runningRef = runningAccount ?: previewRunningRef
    val running = (runningAny && runningRef != null) || previewRunning

    // 走查用：每 2.6 秒推一格，循环演一遍完成动效（含收起与展开）
    var motionPhase by remember { mutableStateOf(0) }
    LaunchedEffect(previewMotion) {
        while (previewMotion) {
            delay(2600)
            motionPhase = (motionPhase + 1) % 3
        }
    }

    // 每个账号今天的状态；平台差异在 [accountState] 里消化
    val states = remember(
        accounts, resumeTick, previewHistory, dataTick, runningRef, stage, dayTick, motionPhase,
    ) {
        if (previewHistory != null) {
            val base = if (previewAllDone) {
                accounts.associate { entry ->
                    entry.ref to AccountCardState(AccountState.DONE, "已完成", "09:12")
                }
            } else {
                previewStates(accounts, previewPendingAt)
            }
            val target = accounts.firstOrNull { it.hasCredentials && !it.paused }?.ref
            if (previewMotion && target != null) {
                base + (target to when (motionPhase) {
                    0 -> AccountCardState(AccountState.PENDING, "", "08:40")
                    1 -> AccountCardState(AccountState.RUNNING, "正在签到…")
                    else -> AccountCardState(AccountState.DONE, "经验 +90 · H币 +300", "09:12")
                })
            } else {
                base
            }
        } else {
            accounts.associate { entry ->
                entry.ref to if (entry.ref == runningRef) {
                    AccountCardState(AccountState.RUNNING, stage.ifBlank { "正在执行…" })
                } else {
                    accountState(context, entry)
                }
            }
        }
    }

    // 今天各账号的记录：收益卡和搜索里的「只看有收益」都从这一份取，避免两边口径不同。
    val todayRecords = remember(accounts, previewToday, previewHistory, dataTick, dayTick, runningRef) {
        if (previewToday != null) {
            previewToday
        } else {
            accounts.mapNotNull { entry ->
                AccountRegistry.todayRecord(context, entry.ref)?.let { entry.ref to it }
            }.toMap()
        }
    }
    // 今天各平台的收益：按平台一行，同平台的多个账号合并。
    // 没签成的记录没有收益可言。
    val gains = remember(todayRecords) {
        todayGains(todayRecords.filterValues { it.signed && it.error == null })
    }
    val gainRefs = remember(todayRecords) { todayGainRefs(todayRecords) }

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
                    result.getOrNull()?.let { fresh ->
                        inbox = fresh.messages
                        store.setInboxCache(InboxFeed.encodeCache(fresh.messages))
                        fresh.feedbackEmail?.let { email ->
                            store.setFeedbackEmail(email)
                            feedbackEmail = email
                        }
                    }
                } finally {
                    inboxSyncing = false
                }
            }
        }
    }

    LaunchedEffect(resumeTick) {
        if (previewHistory != null || previewUpdate != null) return@LaunchedEffect
        if (UpdateCheck.shouldAutoCheck(
                lastCheckedAt = store.updateCheckedAt(),
                lastOk = store.updateCheckOk(),
                checkedVersion = store.updateCheckedVersion(),
                currentVersion = com.heybox.checkin.BuildConfig.VERSION_CODE,
            )
        ) {
            val result = UpdateCheck.latest()
            store.markUpdateChecked(com.heybox.checkin.BuildConfig.VERSION_CODE, ok = result.isSuccess)
            result.onSuccess { info ->
                val skipped = info.tag == store.skippedVersion()
                if (!skipped && UpdateCheck.isNewer(info.tag, com.heybox.checkin.BuildConfig.VERSION_NAME)) {
                    pendingUpdate = info
                    update = info
                    store.setPendingUpdate(info.encode())
                } else {
                    // 已经是最新 / 用户跳过了这个版本：不再留着预下载
                    pendingUpdate = null
                    store.setPendingUpdate(null)
                }
            }
        }
        // 已知的新版本就补下：回到 App、刚连上 Wi-Fi 都走这里。重复调用是安全的，
        // 移动网络下 start 会直接跳过，等用户在弹窗里主动点。
        pendingUpdate?.let { info ->
            withContext(Dispatchers.IO) { AutoUpdate.start(context, info) }
        }
    }
    // 登录态体检：每天第一次打开 App 时问一遍「这些凭据还在不在」。
    // 问出来的结果会写进账号状态（明确失效才标过期），所以跑完要重读账号列表。
    LaunchedEffect(resumeTick) {
        if (previewHistory != null) return@LaunchedEffect
        withContext(Dispatchers.IO) { SessionHealth.runIfDue(context) }
        onAccountsChanged()
    }
    // 上次运行已经把包装好了（文件在缓存里）：这次启动直接把「安装」摆出来，
    // 不用等六小时后的下一次检查。
    LaunchedEffect(restoredUpdate) {
        val info = restoredUpdate ?: return@LaunchedEffect
        if (previewHistory != null || update != null) return@LaunchedEffect
        // 从「有新版本」通知点进来：包还没下好也要把更新弹窗摆出来，
        // 否则用户点完通知会以为没反应。extra 只消费一次。
        val fromNotification = runCatching {
            val activity = context as? ComponentActivity
            val hit = activity?.intent?.getBooleanExtra(MainActivity.EXTRA_OPEN_UPDATE, false) == true
            if (hit) activity?.intent?.removeExtra(MainActivity.EXTRA_OPEN_UPDATE)
            hit
        }.getOrDefault(false)
        val ready = withContext(Dispatchers.IO) { ApkInstaller.cachedApk(context, info.tag) != null }
        if (ready || fromNotification) update = info
    }
    // 停在 App 里从移动网络切到 Wi-Fi 时也开始预下载：resumeTick 只在回到前台时变，
    // 得监听默认网络的能力变化才接得住这一幕。
    LaunchedEffect(pendingUpdate) {
        val info = pendingUpdate ?: return@LaunchedEffect
        if (previewHistory != null) return@LaunchedEffect
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return@LaunchedEffect
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(
                network: Network,
                capabilities: NetworkCapabilities,
            ) {
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) {
                    AutoUpdate.start(context, info)
                }
            }
        }
        runCatching { manager.registerDefaultNetworkCallback(callback) }
        try {
            awaitCancellation()
        } finally {
            runCatching { manager.unregisterNetworkCallback(callback) }
        }
    }
    // 走查模式完全离线：不连 Gitee/GitHub，截图与 UI 测试才稳定
    LaunchedEffect(Unit) {
        if (previewInbox == null && previewHistory == null) refreshInbox()
    }
    LaunchedEffect(resumeTick) {
        if (previewInbox == null && previewHistory == null &&
            InboxFeed.shouldCheck(store.inboxCheckedAt(), store.inboxCheckOk())
        ) {
            refreshInbox()
        }
    }
    LaunchedEffect(inboxOpen) {
        if (inboxOpen && previewInbox == null &&
            InboxFeed.shouldCheck(store.inboxCheckedAt(), store.inboxCheckOk())
        ) {
            refreshInbox()
        }
    }
    // 打开关于页时如果缓存过期，顺手把反馈邮箱和公告刷新一下
    LaunchedEffect(showAbout) {
        if (showAbout && previewInbox == null && previewHistory == null &&
            InboxFeed.shouldCheck(store.inboxCheckedAt(), store.inboxCheckOk())
        ) {
            refreshInbox()
        }
    }

    val runScope = rememberCoroutineScope()
    // 史诗及以上/隐藏勋章解锁时用全屏庆祝一次性展示；普通/稀有只走顶部胶囊
    var achievementCelebration by remember {
        mutableStateOf<List<AchievementDef>>(
            if (previewAchievementCelebration) {
                val ids = setOf("dayAll18", "perfect7", "restThenBack")
                ACHIEVEMENTS.filter { it.id in ids }
            } else {
                emptyList()
            },
        )
    }
    LaunchedEffect(previewAchievementToast) {
        if (previewAchievementToast) {
            ToastCenter.show(context, "点亮「完美一周」", ToastKind.Achievement, holdMs = 120_000)
        }
    }
    LaunchedEffect(runningAny) {
        if (!runningAny && previewHistory == null) {
            dataTick++
            // 执行可能把账号标成「登录已过期」：重读账号列表，卡片/详情才会出现「重登」
            onAccountsChanged()
            val pending = pendingAchievementAnnouncements(context)
            if (pending.isNotEmpty()) {
                val high = pending.any {
                    it.rarity.ordinal >= AchievementRarity.EPIC.ordinal || it.hidden
                }
                if (high) {
                    achievementCelebration = pending
                } else {
                    val text = if (pending.size == 1) "点亮「${pending.first().title}」"
                    else "点亮 ${pending.size} 枚勋章"
                    ToastCenter.show(context, text, ToastKind.Achievement, holdMs = 2600)
                }
            }
        }
    }
    // 回到前台时补一次成就检查：后台跑完但 App 当时没打开的，在这里补提示。
    LaunchedEffect(resumeTick) {
        if (previewHistory == null) {
            val pending = pendingAchievementAnnouncements(context)
            if (pending.isNotEmpty()) {
                val high = pending.any {
                    it.rarity.ordinal >= AchievementRarity.EPIC.ordinal || it.hidden
                }
                if (high) {
                    achievementCelebration = pending
                } else {
                    val text = if (pending.size == 1) "点亮「${pending.first().title}」"
                    else "点亮 ${pending.size} 枚勋章"
                    ToastCenter.show(context, text, ToastKind.Achievement, holdMs = 2600)
                }
            }
        }
    }
    val todayScroll = rememberScrollState()
    val settingsScroll = rememberScrollState()

    /** 自动签到开关 / 窗口变更影响所有账号，逐个重排。 */
    fun scheduleAll(): Pair<Long, String> {
        if (previewHistory != null) return plan.nextAt to plan.nextKind
        val list = AccountRegistry.all(context)
        list.forEach { entry ->
            when {
                // 没有凭据（登出/重登中）不排：闹钟到点会被跳过、next_trigger 还留着过期时间
                !entry.hasCredentials -> Scheduler.cancel(context, entry.ref)
                // 登录已过期只保留到明天的周期，不产生当天的无效唤醒
                entry.expired -> Scheduler.scheduleNext(context, entry.ref, skipToday = true)
                else -> Scheduler.scheduleNext(context, entry.ref)
            }
        }
        // 界面上要显示所有账号里最早的一次，而不是 detailRef 对应账号的时间
        return earliestNext(context, list)
    }

    /** 配置导入 / 换机迁移落库之后，刷新界面状态并重排闹钟。 */
    fun applyImportedSettingsUi(cfg: com.heybox.checkin.data.SharedSettings) {
        // 导入可能关了汇总、也改了一批账号；让汇总按新配置重新判断
        if (store.pushDigest() || store.pushInbox().isNotEmpty()) {
            CheckInService.startDigest(context)
        }
        hideRecent = store.hideFromRecents()
        successNotify = cfg.successNotify
        nightQuiet = cfg.nightQuiet
        windowBias = cfg.windowBias
        enabledShares = store.enabledShares()
        onAppearanceChange(cfg.appearance, null)
        // scheduleAll 会重排所有账号，只能调一次；关掉定时则要真的把闹钟撤掉，
        // 否则导入后闹钟仍在，和设置页开关的行为对不上
        val next = if (cfg.scheduled) {
            scheduleAll()
        } else {
            Scheduler.cancelAll(context)
            (0L to com.heybox.checkin.data.NextKind.NONE)
        }
        plan = plan.copy(
            scheduled = cfg.scheduled,
            startHour = cfg.startHour,
            endHour = cfg.endHour,
            nextAt = next.first,
            nextKind = next.second,
        )
    }

    LaunchedEffect(Unit) {
        if (previewHistory == null && !store.permissionHelpSeen() && permissions.readyCount < 3) {
            showPermissionHelp = true
        }
    }

    // 重装 / 清数据后，设备里的自动备份是唯一完整历史——按账号问一次要不要恢复。
    // accounts 变化也要重查：用户重新登录第一个账号后，备份里的这个账号才有 key 可认领。
    LaunchedEffect(accounts) {
        if (previewHistory != null) return@LaunchedEffect
        val plan = withContext(Dispatchers.IO) { BackupRestore.pending(context) } ?: return@LaunchedEffect
        foundBackup = plan
    }

    // 历史预热：记录页、详情页、导出都要整年历史。
    // 以前是「打开页面时在主线程解析」，第一次打开记录页就是一次可见的卡顿；
    // 现在提前在后台解析好，之后界面再问就是零成本。
    LaunchedEffect(Unit) {
        if (previewHistory == null) AccountRegistry.warmHistories(context)
    }

    update?.let { info ->
        UpdateDialog(
            info = info,
            onDismiss = { update = null },
            onSkip = {
                store.skipVersion(info.tag)
                pendingUpdate = null
                store.setPendingUpdate(null)
                AutoUpdate.cancel(info.tag)
            },
            resumeTick = resumeTick,
        )
    }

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

    /**
     * 收起所有二级页与搜索层。
     *
     * 通知/快捷方式要直接落到目标页；二级页是按固定优先级叠起来的，
     * 只要还有任何一层没关，它就可能排在目标页前面，把用户挡在旧页面上。
     */
    fun closeSecondaryPages() {
        inboxOpen = false
        showPicker = false
        showCustom = false
        customSlot = null
        loginPlatform = null
        reloginRef = null
        detailRef = null
        showAccounts = false
        showAbout = false
        showFaq = false
        showData = false
        showStatus = false
        showKeepAlive = false
        showAudit = false
        showReport = false
        showGains = false
        showAchievements = false
        annualYear = null
        showTransfer = false
        searchOpen = false
    }

    // 小黑盒登录页是压在首页上的弹层：成功后由宿主递增此计数，把首页收回今天根页
    LaunchedEffect(resetToMainTick) {
        if (resetToMainTick > 0) {
            closeSecondaryPages()
            tab = HomeTab.Today
        }
    }

    // 通知栏点「重新登录」带过来的账号：进页面后直接开对应登录流程，
    // 先收起其它二级页，否则它们排在 loginPlatform 之前 return，通知就到不了登录页
    LaunchedEffect(reloginRequest) {
        val ref = reloginRequest ?: return@LaunchedEffect
        onReloginRequestConsumed()
        closeSecondaryPages()
        if (ref.platform == Platform.HEYBOX) {
            onReloginAccount(ref)
        } else {
            reloginRef = ref
            loginPlatform = ref.platform
        }
    }

    // 失败通知的「查看处理」：只落到账号详情，不清凭据，也不打开登录流程
    LaunchedEffect(repairRequest) {
        val ref = repairRequest ?: return@LaunchedEffect
        onRepairRequestConsumed()
        if (accounts.any { it.ref == ref }) {
            closeSecondaryPages()
            detailRef = ref
        }
    }

    // 未执行提醒点进来：直接看运行状态
    LaunchedEffect(openStatusRequest) {
        if (!openStatusRequest) return@LaunchedEffect
        onOpenStatusConsumed()
        closeSecondaryPages()
        showStatus = true
    }

    // 奖励对账提醒点进来：直接看对账页
    LaunchedEffect(openAuditRequest) {
        if (!openAuditRequest) return@LaunchedEffect
        onOpenAuditConsumed()
        closeSecondaryPages()
        showAudit = true
    }

    // 月报通知点进来：直接看月报页
    LaunchedEffect(openReportRequest) {
        if (!openReportRequest) return@LaunchedEffect
        onOpenReportConsumed()
        closeSecondaryPages()
        showReport = true
    }

    // 桌面长按图标弹出的快捷方式：立即执行 / 运行状态 / 签到记录
    LaunchedEffect(shortcutRequest) {
        val action = shortcutRequest ?: return@LaunchedEffect
        onShortcutConsumed()
        closeSecondaryPages()
        when (action) {
            // 运行状态
            "status" -> showStatus = true
            // 签到记录：切到记录页签
            "record" -> tab = HomeTab.Record
            // 立即执行：执行由 MainActivity 触发，这里只把界面切回今天页
            else -> tab = HomeTab.Today
        }
    }

    val inboxUnread = inbox.count { it.id !in inboxReadIds }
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

        val detail = detailRef?.let { ref -> accounts.firstOrNull { it.ref == ref } }


    LaunchedEffect(resumeTick) {
        if (previewHistory != null) return@LaunchedEffect
        permissions = readPermissions(context)
        val scheduledNow = store.scheduledEnabled()
        val pausedNow = detailRef?.let { AccountRegistry.paused(context, it) } ?: false
        // 逐个账号确认闹钟：被 ROM 清掉的重新落一次，时间已过的重新抽。
        // 只按 0 号槽的 next_trigger 操作会把这个号的时间写到别的账号上。
        //
        // 每个账号要两次 AlarmManager binder 往返 + 一次 prefs 写，还有 JobScheduler 查询，
        // 十几个账号就是几十次 binder 往返——挪到后台，别把「回到前台」那一帧卡住。
        val next = withContext(Dispatchers.IO) {
            if (scheduledNow && !(RunLock.isBusy() || RunState.running.value)) {
                val now = System.currentTimeMillis()
                accounts.forEach { entry ->
                    val ref = entry.ref
                    if (AccountRegistry.paused(context, ref) || !entry.hasCredentials) return@forEach
                    val at = AccountRegistry.nextTrigger(context, ref)
                    when {
                        entry.expired -> Scheduler.scheduleNext(context, ref, skipToday = true)
                        at <= 0L || at <= now -> Scheduler.scheduleNext(context, ref)
                        else -> Scheduler.rearm(context, at, ref)
                    }
                }
            }
            if (scheduledNow) earliestNext(context, accounts) else (0L to com.heybox.checkin.data.NextKind.NONE)
        }
        plan = AutoPlan(
            scheduled = scheduledNow,
            nextAt = next.first,
            startHour = store.windowStart(),
            endHour = store.windowEnd(),
            paused = pausedNow,
            nextKind = next.second,
        )
        // 上面可能刚重抽/补写了各账号的 next_trigger。卡片是在这个 effect 之前算的，
        // 不递增就还显示修正前的旧时刻，得等下一次重组才刷新。
        dataTick++
        // 小组件刷新要读各账号的历史（以前是整年 365 条），放后台
        withContext(Dispatchers.IO) { Widgets.refresh(context) }
    }
    LaunchedEffect(running) {
        if (previewHistory != null) return@LaunchedEffect
        if (running) return@LaunchedEffect
        val next = withContext(Dispatchers.IO) { earliestNext(context, accounts) }
        plan = plan.copy(
            scheduled = store.scheduledEnabled(),
            nextAt = next.first,
            startHour = store.windowStart(),
            endHour = store.windowEnd(),
            nextKind = next.second,
        )
        withContext(Dispatchers.IO) { Widgets.refresh(context) }
    }

    // 有二级页时，首页这个返回键要让位——不然按返回会把页签切走，而不是关掉二级页
    val secondaryVisible = inboxOpen || showPicker || showCustom || loginPlatform != null ||
        detailRef != null || showAccounts || showAbout || showFaq || showData || showStatus || showKeepAlive ||
        showAudit || showReport || showTransfer || showGains || showAchievements || annualYear != null || searchOpen

    // 不在「今天」页时，系统返回先回今天，而不是直接退出 App
    BackHandler(enabled = tab != HomeTab.Today && !secondaryVisible) { tab = HomeTab.Today }

    // Native 氛围档位：今天（且没有二级页 / 搜索）用 Scenic，其余页 Quiet
    val atmosphere = LocalAtmosphere.current
    val scenic = tab == HomeTab.Today && !secondaryVisible
    androidx.compose.runtime.SideEffect { atmosphere.scenic = scenic }

    val pendingCount = accounts.count {
        val kind = states[it.ref]?.kind
        kind == AccountState.PENDING || kind == AccountState.FAILED
    }
    val pausedCount = accounts.count { states[it.ref]?.kind == AccountState.PAUSED }
    // 只在待执行账号里找最近的一次：已完成的账号排的是明天，混进来反而误导。
    // 失败的不算——它的卡片显示的是原因，右侧时刻会让人误以为是「下次重试」。
    val soonestPending = remember(accounts, states, previewHistory) {
        if (previewHistory != null) {
            // 走查：假账号没有真闹钟，用卡片上那个假时刻，两处才不会打架
            previewPendingAt
        } else {
            val now = System.currentTimeMillis()
            accounts.mapNotNull { entry ->
                if (states[entry.ref]?.kind != AccountState.PENDING) return@mapNotNull null
                AccountRegistry.nextTrigger(context, entry.ref).takeIf { it > now }
            }.minOrNull()
        }
    }
    val nextText = when {
        // 进度说「签了几个」，这里只说下一次什么时候跑；待签到/要处理由 Hero 状态行自己报
        pendingCount > 0 && soonestPending != null ->
            "下次 ${formatClock(soonestPending, System.currentTimeMillis())}"
        pendingCount > 0 -> ""
        accounts.isEmpty() -> ""
        // 要处理已经显示在 Hero 状态行里，不再重复一句「有账号需要重新登录」
        states.values.any { it.kind == AccountState.EXPIRED || it.kind == AccountState.NONE } -> ""
        // 暂停的账号没有待执行，但也不能算「全部已完成」——它今天可能压根没跑
        pausedCount > 0 && pausedCount == accounts.size -> "全部账号已暂停"
        pausedCount > 0 -> "另有 $pausedCount 个账号已暂停"
        else -> ""
    }

    // 「执行 N」和「一键执行」共用同一段串行循环，避免两份逻辑跑偏
    val runAccounts: (List<AccountRef>) -> Unit = { targets ->
        if (!startingAll && !RunLock.isBusy() && !RunState.running.value && targets.isNotEmpty()) {
            startingAll = true
            runScope.launch {
                try {
                    for (ref in targets) {
                        // 等上一次真正跑完。
                        // 放在后台等：原来在主线程上每 400ms 醒一次，
                        // 一次签到十几秒就是几十次唤醒，每次都要重组一遍卡片。
                        withContext(Dispatchers.IO) { while (RunLock.isBusy()) delay(400) }
                        runCatching { CheckInService.start(context, ref, force = true) }
                            .onSuccess { error = null }
                            .onFailure { reportStartFailure(it) }
                        // 等服务真正接住这次执行，再等它跑完
                        delay(700)
                        withContext(Dispatchers.IO) { while (RunLock.isBusy()) delay(400) }
                        dataTick++
                    }
                } finally {
                    startingAll = false
                }
            }
        }
    }

    // 页面：按「子页在前、父页在后」的顺序列出还立着的页，第一个是正在看的，
    // 第二个就是拖返时露出来的那层。子页打开时不要清掉父页开关，返回才能一级一级退。
    val login = loginPlatform
    val pageStack: List<HomePage> = buildList {
        if (inboxOpen) add(HomePage.Inbox)
        if (showCustom) add(HomePage.Custom(customSlot))
        if (login != null) add(HomePage.Login(login))
        if (detail != null) add(HomePage.Detail(detail))
        if (showPicker) add(HomePage.Picker)
        if (showAccounts) add(HomePage.Accounts)
        if (showAbout) add(HomePage.About)
        if (showFaq) add(HomePage.Faq)
        if (showTransfer) add(HomePage.Transfer)
        if (showData) add(HomePage.Data)
        if (showStatus) add(HomePage.Status)
        if (showKeepAlive) add(HomePage.KeepAlive)
        if (showAudit) add(HomePage.RewardAudit)
        if (showReport) add(HomePage.MonthlyReport)
        if (showGains) add(HomePage.Gains)
        // 年度报告是从成就页里点开的层，必须排在成就页前面（栈顶在前）；
        // 否则 HomePageHost 会把成就页当成当前页，卡片点了没反应。
        if (annualYear != null) add(HomePage.AnnualReport(annualYear!!))
        if (showAchievements) add(HomePage.Achievements)
    }
    // 跟各页自己的 onBack 做同一件事：把这一页的开关关掉
    val dismissPage: (HomePage) -> Unit = { p ->
        when (p) {
            HomePage.Inbox -> inboxOpen = false
            HomePage.Picker -> showPicker = false
            is HomePage.Custom -> {
                showCustom = false
                customSlot = null
            }
            is HomePage.Login -> {
                loginPlatform = null
                reloginRef = null
            }
            is HomePage.Detail -> {
                detailRef = null
            }
            HomePage.Accounts -> showAccounts = false
            HomePage.About -> showAbout = false
            HomePage.Faq -> showFaq = false
            HomePage.Transfer -> showTransfer = false
            HomePage.Data -> showData = false
            HomePage.Status -> showStatus = false
            HomePage.KeepAlive -> showKeepAlive = false
            HomePage.RewardAudit -> showAudit = false
            HomePage.MonthlyReport -> showReport = false
            HomePage.Gains -> showGains = false
            HomePage.Achievements -> {
                showAchievements = false
                dataTick++
            }
            is HomePage.AnnualReport -> annualYear = null
            HomePage.Main -> Unit
        }
    }

    // 页面：一次只显示一个。自己管转场 —— 弹簧推入/退回，还能从屏幕左边缘跟手拖返。
    val renderPage: @Composable (HomePage) -> Unit = { p ->
        when (p) {
            HomePage.Inbox -> {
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
            }
            is HomePage.Custom -> {
            CustomRecipeScreen(
                initialSlot = p.slot,
                onBack = {
                    showCustom = false
                    customSlot = null
                },
                onAccountsChanged = { onAccountsChanged() },
            )
            }
            HomePage.Picker -> {
            PlatformPickerScreen(
                used = accounts.groupingBy { it.platform }.eachCount(),
                customUsed = accounts.count { it.platform == Platform.CUSTOM },
                onCustom = { customSlot = null; showCustom = true },
                onBack = { showPicker = false },
                onPick = { platform ->
                    reloginRef = null
                    if (platform == Platform.HEYBOX) {
                        // 小黑盒只走手机号验证码登录：交给宿主切到原生登录页，
                        // 千万别落到 PlatformLoginScreen 里变成网页登录
                        onAddPlatform(platform)
                    } else {
                        loginPlatform = platform
                    }
                },
            )
            }
            is HomePage.Login -> {
                val platform = p.platform
                PlatformLoginScreen(
                platform = platform,
                onBack = {
                    loginPlatform = null
                    reloginRef = null
                },
                onLoggedIn = { cookies, accountId, displayName ->
                    val target = reloginRef
                    if (target != null) {
                        // 重登：写回原账号，别新开一个槽位
                        val store = com.heybox.checkin.data.PlatformStore(context)
                        val existing = store.findRef(platform, accountId)
                        if (existing != null && existing != target) {
                            // 登录成了另一个槽位里已有的账号：合并到既有槽位，删掉当前槽位，避免同身份两份账号
                            Scheduler.cancel(context, target)
                            store.remove(target)
                            store.saveCookies(existing, cookies, displayName)
                            store.clearExpired(existing)
                            store.clearExpiresAt(existing)
                            if (!AccountRegistry.ranToday(context, existing) &&
                                SessionStore(context).scheduledEnabled()
                            ) {
                                Scheduler.scheduleNext(context, existing)
                            }
                        } else {
                            val oldId = store.accountSummaries().firstOrNull { it.ref == target }?.accountId
                            // 重登可能换了账号：把元数据一起更新，别一直挂着旧昵称/旧 ID
                            store.updateIdentity(target, accountId, displayName)
                            if (oldId != null && oldId != accountId) {
                                // 槽位换了账号：先撤掉旧账号的闹钟，再按新账号重排
                                Scheduler.cancel(context, target)
                            }
                            store.saveCookies(target, cookies, displayName)
                            store.clearExpired(target)
                            // 重新登录后，上一次记的到期时间不再作数
                            store.clearExpiresAt(target)
                            if (!AccountRegistry.ranToday(context, target) && SessionStore(context).scheduledEnabled()) {
                                Scheduler.scheduleNext(context, target)
                            }
                        }
                        onAccountsChanged()
                    } else {
                        onLoggedInPlatform(platform, cookies, accountId, displayName)
                    }
                    loginPlatform = null
                    reloginRef = null
                    showPicker = false
                },
            )
            }
            is HomePage.Detail -> {
                val detail = p.entry
            // 历史要记着：以前每次重组都重新取一次，下面那个按 history 记的
            // remember 每次都不命中，365 天的格子跟着重算一遍
            val history = remember(detail.ref, previewHistory, dataTick) {
                if (previewHistory != null) previewHistory[detail.platform].orEmpty()
                else AccountRegistry.history(context, detail.ref)
            }
            val record = history.firstOrNull { AccountRegistry.sameLocalDay(it.at, System.currentTimeMillis()) }
            val cells = remember(history, dayTick) { weekCells(history, System.currentTimeMillis()) }
            // 开关状态放在这里：只写存储不刷新状态的话，点完开关要等下一次重组才有反应
            var detailOptions by remember(detail.ref, dataTick) {
                mutableStateOf(AccountRegistry.options(context, detail.ref))
            }
            // 走查用：假数据里的 B 站账号固定显示「执行中」，方便看进度反馈
            val previewDetailRunning = previewHistory != null && detail.ref == AccountRef(Platform.BILIBILI, 0)
            // 分享开关跟随当前打开的小黑盒账号，而不是固定的 0 号槽
            val detailShares = remember(detail.ref, sharesRevision, enabledShares) {
                when {
                    detail.platform != Platform.HEYBOX -> emptySet()
                    previewHistory != null -> enabledShares
                    else -> SessionStore(context, detail.slot).enabledShares()
                }
            }
            AccountDetailScreen(
                entry = detail,
                record = record,
                options = detailOptions,
                cells = cells,
                enabledShares = detailShares,
                running = previewDetailRunning || (running && runningRef == detail.ref),
                busy = running,
                stage = if (previewDetailRunning) "正在观看视频…" else stage,
                onBack = { detailRef = null },
                onRun = {
                    runCatching { CheckInService.start(context, detail.ref, force = true) }
                        .onSuccess { error = null }
                        .onFailure { reportStartFailure(it) }
                },
                onRelogin = {
                    if (detail.platform == Platform.HEYBOX) {
                        onReloginAccount(detail.ref)
                    } else {
                        reloginRef = detail.ref
                        loginPlatform = detail.platform
                    }
                },
                onOpenCustomRecipe = if (detail.platform == Platform.CUSTOM) {
                    {
                        customSlot = detail.ref.slot
                        showCustom = true
                    }
                } else {
                    null
                },
                onTogglePause = { paused ->
                    AccountRegistry.setPaused(context, detail.ref, paused)
                    if (paused) {
                        Scheduler.cancel(context, detail.ref)
                    } else if (store.scheduledEnabled() && AccountRegistry.hasCredentials(context, detail.ref)) {
                        Scheduler.scheduleNext(context, detail.ref)
                    }
                    onAccountsChanged()
                },
                onDelete = {
                    onLogoutAccount(detail.ref)
                    detailRef = null
                },
                onToggleShare = { id ->
                    val shareStore = SessionStore(context, detail.slot)
                    shareStore.setShareTaskEnabled(id, !shareStore.shareTaskEnabled(id))
                    sharesRevision++
                },
                onToggleOption = { key, on ->
                    val next = when {
                        key == "watch" -> detailOptions.copy(watch = on)
                        key == "share" -> detailOptions.copy(share = on)
                        key == "manga" -> detailOptions.copy(manga = on)
                        key == "vip" -> detailOptions.copy(vip = on)
                        key == "bbs" -> detailOptions.copy(bbsSign = on)
                        key == "auto_renew" -> detailOptions.copy(autoRenew = on)
                        key == "vip_sign" -> detailOptions.copy(vipSign = on)
                        key == "growth" -> detailOptions.copy(growth = on)
                        // 按游戏开关：米游社 / 森空岛 / 库街区共用 games 一个字段
                        key in KNOWN_GAMES -> detailOptions.copy(
                            games = if (on) detailOptions.games + key else detailOptions.games - key,
                        )
                        else -> detailOptions
                    }
                    detailOptions = next
                    AccountRegistry.setOptions(context, detail.ref, next)
                },
                onMaxForumsChange = { value ->
                    detailOptions = detailOptions.copy(maxForums = value)
                    AccountRegistry.setOptions(context, detail.ref, detailOptions)
                },
            )
            }
            HomePage.Accounts -> {
            AccountScreen(
                accounts = accounts,
                onBack = { showAccounts = false },
                onAdd = { reloginRef = null; showPicker = true },
                onRelogin = { ref ->
                    if (ref.platform == Platform.HEYBOX) {
                        onReloginAccount(ref)
                    } else if (ref.platform == Platform.CUSTOM) {
                        customSlot = ref.slot
                        showCustom = true
                    } else {
                        reloginRef = ref
                        loginPlatform = ref.platform
                    }
                },
                onTogglePause = { ref, paused ->
                    AccountRegistry.setPaused(context, ref, paused)
                    if (paused) {
                        Scheduler.cancel(context, ref)
                    } else if (store.scheduledEnabled() && AccountRegistry.hasCredentials(context, ref)) {
                        Scheduler.scheduleNext(context, ref)
                    }
                    // 暂停/恢复会改变「今天还该不该等」，让汇总重新判断一次
                    if (store.pushDigest() || store.pushInbox().isNotEmpty()) {
                        CheckInService.startDigest(context)
                    }
                    onAccountsChanged()
                },
                onLogout = { ref ->
                    showAccounts = false
                    onLogoutAccount(ref)
                },
                onRename = { ref, name ->
                    // 走查时账号是硬编码的假数据，不写存储：刷新后假数据会被真的空列表顶掉
                    if (previewHistory == null) {
                        AccountRegistry.setAlias(context, ref, name)
                        onAccountsChanged()
                    }
                },
            )
            }
            HomePage.About -> {
            AboutScreen(
                onBack = { showAbout = false },
                resumeTick = resumeTick,
                feedbackEmail = feedbackEmail,
                feedbackSyncing = inboxSyncing,
                onRefreshFeedback = { refreshInbox() },
            )
            }
            HomePage.Faq -> {
            FaqScreen(onBack = { showFaq = false })
            }
            HomePage.Transfer -> {
            MigrationScreen(
                preview = previewMigration,
                onBack = { showTransfer = false },
                onImported = { cfg ->
                    applyImportedSettingsUi(cfg)
                    onAccountsChanged()
                },
                onDone = {
                    showTransfer = false
                    showData = false
                    tab = HomeTab.Today
                    onAccountsChanged()
                },
            )
            }
            HomePage.Data -> {
            DataScreen(
                store = store,
                onBack = { showData = false },
                onImport = { cfg ->
                    SettingsExport.save(context, store, cfg)
                    applyImportedSettingsUi(cfg)
                },
                onHistoryChanged = { onAccountsChanged() },
                onOpenTransfer = { showTransfer = true },
            )
            }
            HomePage.Status -> {
            RunStatusScreen(
                plan = plan,
                accounts = accounts,
                states = states,
                resumeTick = resumeTick,
                refreshTick = dataTick,
                previewHistory = previewHistory,
                onBack = { showStatus = false },
                onOpenAccount = { ref ->
                    detailRef = ref
                },
            )
            }
            HomePage.KeepAlive -> {
                KeepAliveScreen(
                    resumeTick = resumeTick,
                    preview = previewKeepAlive,
                    previewRom = previewKeepAliveRom,
                    onBack = { showKeepAlive = false },
                )
            }
            HomePage.RewardAudit -> {
                RewardAuditScreen(
                    accounts = accounts,
                    dayStamp = dayTick,
                    refreshTick = dataTick,
                    previewHistory = previewHistory,
                    onBack = { showAudit = false },
                    onOpenAccount = { ref ->
                        detailRef = ref
                    },
                )
            }
            HomePage.MonthlyReport -> {
                MonthlyReportScreen(
                    accounts = accounts,
                    dayStamp = dayTick,
                    refreshTick = dataTick,
                    previewHistory = previewHistory,
                    onBack = { showReport = false },
                    onOpenAudit = {
                        showAudit = true
                    },
                )
            }
            HomePage.Gains -> {
                TodayGainsScreen(
                    gains = gains,
                    onBack = { showGains = false },
                )
            }
            HomePage.Achievements -> {
                AchievementScreen(
                    accounts = accounts,
                    dayStamp = dayTick,
                    refreshTick = dataTick,
                    previewHistory = previewHistory,
                    onBack = {
                        showAchievements = false
                        dataTick++
                    },
                    onOpenAnnualReport = { year -> annualYear = year },
                )
            }
            is HomePage.AnnualReport -> {
                AnnualReportScreen(
                    accounts = accounts,
                    dayStamp = dayTick,
                    refreshTick = dataTick,
                    year = p.year,
                    previewHistory = previewHistory,
                    onBack = { annualYear = null },
                )
            }
            HomePage.Main -> {
        Box(modifier = Modifier.fillMaxSize()) {
            PageContentLayer(pageBackdrop) {
                val tabScale = rememberMotionScale()
                AnimatedContent(
                    targetState = tab,
                    transitionSpec = {
                        // 页签切换：交叉淡入淡出，不再横滑；Q 弹交给底栏和内容自己的进场
                        Motion.tabEnter(tabScale) togetherWith Motion.tabExit(tabScale)
                    },
                    label = "tab",
                ) { current ->
        when (current) {
                        HomeTab.Today -> DashboardTab(
                            accounts = accounts,
                            states = states,
                            runningRef = runningRef,
                            running = running || startingAll,
                            dayStamp = dayTick,
                            nextText = nextText,
                            pendingCount = pendingCount,
                            inboxUnread = inboxUnread,
                            onOpenSearch = { searchOpen = true },
                            gains = gains,
                            onOpenGains = { showGains = true },
                            onOpenAccount = { ref ->
                                detailRef = ref
                            },
                            onAddPlatform = { reloginRef = null; showPicker = true },
                            onRunAll = {
                                // 只跑没完成的；已经完成的账号不打扰
                                runAccounts(
                                    accounts.filter {
                                        val kind = states[it.ref]?.kind
                                        kind == AccountState.PENDING || kind == AccountState.FAILED
                                    }.map { it.ref },
                                )
                            },
                            onRunAllForce = {
                                // 一键执行：所有能跑的账号都重跑一遍（过期的先重登，暂停的跳过）
                                runAccounts(
                                    accounts.filter { it.hasCredentials && !it.paused && !it.expired }
                                        .map { it.ref },
                                )
                            },
                            onRunAccount = { ref -> runAccounts(listOf(ref)) },
                            onPause = { ref ->
                                AccountRegistry.setPaused(context, ref, true)
                                Scheduler.cancel(context, ref)
                                onAccountsChanged()
                            },
                onRelogin = { ref ->
                    if (ref.platform == Platform.HEYBOX) {
                        onReloginAccount(ref)
                    } else if (ref.platform == Platform.CUSTOM) {
                        customSlot = ref.slot
                        showCustom = true
                    } else {
                        reloginRef = ref
                        loginPlatform = ref.platform
                    }
                },
                            onResume = { ref ->
                                AccountRegistry.setPaused(context, ref, false)
                                if (store.scheduledEnabled() && AccountRegistry.hasCredentials(context, ref)) {
                                    Scheduler.scheduleNext(context, ref)
                                }
                                onAccountsChanged()
                            },
                            onInbox = { inboxOpen = true },
                            onReorder = { refs ->
                                // 走查时账号是假的：写进存储会打乱真实账号的顺序，
                                // 回读也会把假账号冲成空列表。界面靠 DashboardTab 自己的本地顺序。
                                if (previewHistory == null) {
                                    AccountRegistry.setOrder(context, refs)
                                    onAccountsChanged()
                                }
                            },
                        )

                        HomeTab.Record -> RecordsTab(
                            accounts = accounts,
                            dayStamp = dayTick,
                            refreshTick = dataTick,
                            previewHistory = previewHistory,
                            onOpenAccount = {
                                detailRef = it
                            },
                            onOpenReport = { showReport = true },
                            onOpenAudit = { showAudit = true },
                            onOpenAchievements = { showAchievements = true },
                        )

                        HomeTab.Settings -> SettingsTab(
                            plan = plan,
                            accounts = accounts,
                            hideRecent = hideRecent,
                            appearance = appearance,
                            successNotify = successNotify,
                            nightQuiet = nightQuiet,
                            windowBias = windowBias,
                            error = error,
                            scroll = settingsScroll,
                            onToggleScheduled = { enabled ->
                                store.setScheduled(enabled)
                                val next = if (enabled) {
                                    scheduleAll()
                                } else {
                                    Scheduler.cancelAll(context)
                                    0L to com.heybox.checkin.data.NextKind.NONE
                                }
                                // 关闭定时后「今天还该不该等」变成空集合，汇总要重新判断
                                if (store.pushDigest() || store.pushInbox().isNotEmpty()) {
                                    CheckInService.startDigest(context)
                                }
                                plan = plan.copy(
                                    scheduled = enabled,
                                    nextAt = next.first,
                                    nextKind = next.second,
                                )
                            },
                            onWindow = { newStart, newEnd ->
                                store.setWindow(newStart, newEnd)
                                val next = if (plan.scheduled) scheduleAll() else (plan.nextAt to plan.nextKind)
                                plan = plan.copy(
                                    startHour = newStart,
                                    endHour = newEnd,
                                    nextAt = next.first,
                                    nextKind = next.second,
                                )
                            },
                            onWindowBias = { style ->
                                store.setWindowBias(style)
                                windowBias = style
                                val next = if (plan.scheduled) scheduleAll() else (plan.nextAt to plan.nextKind)
                                plan = plan.copy(
                                    nextAt = next.first,
                                    nextKind = next.second,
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
                            onAppearanceChange = onAppearanceChange,
                            onFaq = { showFaq = true },
                            onAbout = { showAbout = true },
                            onManageAccounts = { showAccounts = true },
                            onData = { showData = true },
                            onStatus = { showStatus = true },
                            onKeepAlive = { showKeepAlive = true },
                            onRewardAudit = { showAudit = true },
                            onSearch = { searchOpen = true },
                            store = store,
                        )
                    }
                }
            }

            LiquidBottomBar(
                modifier = Modifier.align(Alignment.BottomCenter),
                tab = tab,
                onTab = { tab = it },
                onAddPlatform = {
                    reloginRef = null
                    showPicker = true
                },
            )

            GlobalSearchOverlay(
                visible = searchOpen,
                accounts = accounts,
                states = states,
                gainRefs = gainRefs,
                initialQuery = previewSearchQuery.orEmpty(),
                onDismiss = { searchOpen = false },
                onOpenAccount = { ref ->
                    searchOpen = false
                    detailRef = ref
                },
                onOpenAction = { action ->
                    searchOpen = false
                    when (action) {
                        GlobalSearchAction.RECORDS -> tab = HomeTab.Record
                        GlobalSearchAction.ACHIEVEMENTS -> showAchievements = true
                        GlobalSearchAction.ANNUAL -> annualYear = java.time.LocalDate.now().year
                        GlobalSearchAction.MONTHLY -> showReport = true
                        GlobalSearchAction.AUDIT -> showAudit = true
                        GlobalSearchAction.GAINS -> showGains = true
                        GlobalSearchAction.ACCOUNTS -> showAccounts = true
                        GlobalSearchAction.PICKER -> showPicker = true
                        GlobalSearchAction.DATA -> showData = true
                        GlobalSearchAction.TRANSFER -> showTransfer = true
                        GlobalSearchAction.KEEPALIVE -> showKeepAlive = true
                        GlobalSearchAction.STATUS -> showStatus = true
                        GlobalSearchAction.FAQ -> showFaq = true
                        GlobalSearchAction.ABOUT -> showAbout = true
                        GlobalSearchAction.INBOX -> inboxOpen = true
                        GlobalSearchAction.SETTINGS -> tab = HomeTab.Settings
                    }
                },
            )

            if (showPermissionHelp) {
                PermissionHelpDialog(
                    permissions = permissions,
                    onGoSettings = {
                        showPermissionHelp = false
                        store.markPermissionHelpSeen()
                        showKeepAlive = true
                    },
                    onDismiss = {
                        showPermissionHelp = false
                        store.markPermissionHelpSeen()
                    },
                )
            }
        }
            }
        }
    }
    if (achievementCelebration.isNotEmpty()) {
        AchievementCelebrationDialog(
            defs = achievementCelebration,
            darkTheme = darkTheme,
            onDismiss = { achievementCelebration = emptyList() },
        )
    }
    HomePageHost(
        // 栈顶在前，主页永远在最后：下层页面留在组合里，返回时状态还在
        stack = pageStack + HomePage.Main,
        onDismiss = { p -> dismissPage(p) },
        modifier = Modifier.fillMaxSize(),
    ) { p -> renderPage(p) }
    if (askHideRecent) {
        GlassDialog(onDismissRequest = { askHideRecent = false }) {
            DialogTitle("先在最近任务里锁定盒签")
            Spacer(Modifier.height(10.dp))
            DialogBody(
                "开启后离开 App 会结束任务，多任务里不再留下盒签卡片。\n\n" +
                    "请先在最近任务里长按盒签卡片并锁定：没锁定时卡片直接消失，系统可能顺手把进程一起回收，定时闹钟也会失效。",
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

    foundBackup?.let { plan ->
        GlassDialog(onDismissRequest = {
            BackupRestore.markHandled(context, plan)
            foundBackup = null
        }) {
            DialogTitle("发现签到备份")
            Spacer(Modifier.height(10.dp))
            DialogBody(
                buildString {
                    append("备份里有 ${plan.accountCount} 个账号、${plan.totalDays} 天本机还没有的记录：\n")
                    plan.matches.forEach { append("· ${it.label} ${it.newDays} 天\n") }
                    append("\n导入只补缺少的日期，同一天已有的记录不动。")
                },
            )
            DialogActions(
                primary = "导入",
                onPrimary = {
                    foundBackup = null
                    runScope.launch {
                        withContext(Dispatchers.IO) {
                            BackupRestore.apply(context, plan, overwrite = false)
                            BackupRestore.markHandled(context, plan)
                        }
                        onAccountsChanged()
                    }
                },
                secondary = "不用",
                onSecondary = {
                    BackupRestore.markHandled(context, plan)
                    foundBackup = null
                },
            )
        }
    }
}

/**
 * 后台静默记录的成就 + 刚算出来的新解锁：原子领走待展示的并返回。
 *
 * 先检查再领走；启动与回前台两个 LaunchedEffect 同时跑时，只有先领到的那一边会展示。
 */
private suspend fun pendingAchievementAnnouncements(context: android.content.Context): List<AchievementDef> {
    withContext(Dispatchers.IO) { AchievementCenter.check(context) }
    return withContext(Dispatchers.IO) { AchievementStore(context).takePendingAnnouncement() }
}

/**
 * 首页页面栈的转场宿主。
 *
 * 程序化推入 / 返回走 Page 弹簧：新页从右滑入、下层视差后退；退回时当前页跟着手指方向滑走。
 * 二级页还能从屏幕左边缘按住往右拖：页面跟手、松手按速度或拖过三分之一决定完成还是弹回。
 * 用自己的一条进度驱动，不走 AnimatedContent——那样没法把手势接进同一条曲线。
 *
 * **下层页面一直留在组合里**（只是被盖住）：返回时它的滚动位置、进场进度都还在，
 * 不会再出现「进二级页再回来，整页动画重播一遍」。
 */
@Composable
private fun HomePageHost(
    /** 页面栈，栈顶在前，最底下永远是主页。 */
    stack: List<HomePage>,
    onDismiss: (HomePage) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (HomePage) -> Unit,
) {
    val scale = rememberMotionScale()
    val widthPx = with(LocalDensity.current) {
        LocalConfiguration.current.screenWidthDp.dp.toPx()
    }.coerceAtLeast(1f)
    val scope = rememberCoroutineScope()
    val top = stack.first()
    var from by remember { mutableStateOf<HomePage?>(null) }
    var to by remember { mutableStateOf(top) }
    var direction by remember { mutableIntStateOf(0) }
    val progress = remember { Animatable(1f) }
    var dragActive by remember { mutableStateOf(false) }
    val dragProgress = remember { mutableFloatStateOf(0f) }
    val currentStack by rememberUpdatedState(stack)
    val currentDismiss by rememberUpdatedState(onDismiss)
    val dialogOpen = LocalDialogOverlay.current?.hasDialogs == true

    // 程序化跳转：旧页滑出 / 新页滑入
    LaunchedEffect(top) {
        if (top == to) return@LaunchedEffect
        dragActive = false
        dragProgress.floatValue = 0f
        val old = to
        if (scale <= 0f) {
            from = null
            to = top
            progress.snapTo(1f)
            return@LaunchedEffect
        }
        from = old
        to = top
        // 按真实栈深度判断推进/退回：旧页还在栈里（被压到下面）是推进，
        // 旧页已经从栈里消失（返回）是退回。比手写 order() 更准，新加层级不用再记着改数字。
        val oldIndex = stack.indexOf(old)
        val newIndex = stack.indexOf(top)
        direction = if (oldIndex < 0 || (newIndex in 0 until oldIndex)) 1 else -1
        progress.snapTo(0f)
        progress.animateTo(1f, MotionToken.Page.spec(scale))
        from = null
    }

    // 边缘右滑返回：手势挂在页面宿主上（不是盖一层透明热区），
    // 这样左上角的「← 返回」按钮照样点得到；只有真的横向拖动时才接管。
    // 手势导航的机型上，最边缘那一条由系统接管（系统返回 → 同样是弹簧动画），
    // 稍微往里一点拖就是这里跟手。
    val edgeZonePx = with(LocalDensity.current) { EdgeZone.toPx() }
    Box(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .pointerInput(Unit) {
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (scale <= 0f || to == HomePage.Main || from != null || dialogOpen) {
                        return@awaitEachGesture
                    }
                    if (down.position.x > edgeZonePx) return@awaitEachGesture
                    var isDragging = false
                    var total = 0f
                    var dyTotal = 0f
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, Offset(0f, 0f))
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.changedToUpIgnoreConsumed() || !change.pressed) break
                        val dx = change.positionChange().x
                        val dy = change.positionChange().y
                        total += dx
                        dyTotal += dy
                        if (!isDragging && abs(total) > slop && abs(total) > abs(dyTotal)) {
                            val start = to
                            // 底下那一页：栈里紧挨着当前页的那层
                            val par = currentStack.getOrNull(1) ?: return@awaitEachGesture
                            if (start == HomePage.Main || par == start) return@awaitEachGesture
                            isDragging = true
                            from = start
                            to = par
                            direction = -1
                            dragActive = true
                            dragProgress.floatValue = 0f
                        }
                        if (isDragging) {
                            change.consume()
                            tracker.addPosition(change.uptimeMillis, Offset(total, 0f))
                            dragProgress.floatValue = rubberProgress(total / widthPx)
                        }
                    }
                    if (!isDragging) return@awaitEachGesture
                    val v = tracker.calculateVelocity().x / widthPx
                    val cur = dragProgress.floatValue
                    val complete = when {
                        v > 0.8f -> true
                        v < -0.8f -> false
                        else -> cur >= 0.32f
                    }
                    val target = if (complete) 1f else 0f
                    val velocity = if (complete) v.coerceIn(0f, 6f) else v.coerceIn(-6f, 0f)
                    val start = from
                    scope.launch {
                        progress.snapTo(cur)
                        dragActive = false
                        progress.animateTo(
                            targetValue = target,
                            animationSpec = MotionToken.Page.spec(scale),
                            initialVelocity = velocity,
                        )
                        if (complete) {
                            // 先把栈弹掉、再结束转场：两件事在同一帧生效，中间不会闪一下
                            if (start != null) currentDismiss(start)
                            from = null
                        } else {
                            to = start ?: to
                            from = null
                            progress.snapTo(1f)
                        }
                    }
                }
            },
    ) {
        // 这一帧要画哪几层（从底到上）：
        //  - 底下那些页一直留在组合里，只是被盖住：返回时状态还在
        //  - 转场时多一层：正在退场的那页
        val toIndex = stack.indexOf(to)
        val retained = if (toIndex >= 0) stack.drop(toIndex + 1) else stack
        val moving: HomePage? = when {
            from == null -> null
            // 推进：新页从右滑入；退回：当前页往右滑走
            direction > 0 -> to
            else -> from
        }
        // 紧挨着移动页的那层：推进时是旧页（做视差后退），退回时是被揭开的目标页
        val staticPage: HomePage? = when {
            moving == null -> null
            moving == to -> retained.firstOrNull()
            else -> to
        }
        val under = retained.filter { it != staticPage }

        // 所有页面都走同一个调用点：调用点一变，Compose 会把这一层的组合整个重建，
        // 页签里的进场进度和滚动位置就全丢了（返回时整页动画重播一遍就是这么来的）。
        val layers = buildList {
            under.reversed().forEach { add(Layer(it, LayerRole.Under)) }
            staticPage?.let { add(Layer(it, LayerRole.Static)) }
            add(Layer(moving ?: to, LayerRole.Top))
        }
        val anim = LayerAnim(
            active = from != null,
            direction = direction,
            dragActive = dragActive,
            dragProgress = dragProgress,
            progress = progress,
        )
        layers.forEach { layer ->
            key(layer.page.identity()) {
                PageLayer(layer.page, layer.role, anim, content)
            }
        }
    }
}

/** 一层页面：它在转场里扮演什么角色。 */
private enum class LayerRole {
    /** 压在最底下：被盖住，但一直留在组合里（返回时状态还在）。 */
    Under,

    /** 下面那页：退回时从 -30% 揭出来，推进时往后退 30%。 */
    Static,

    /** 最上面那页：推进时从右边滑进来，退回时往右边滑走。 */
    Top,
}

/** 一层页面：页面 + 角色。 */
private data class Layer(val page: HomePage, val role: LayerRole)

/** 转场现场：给每一层算位置用。 */
private class LayerAnim(
    /** 有没有在转场（不在转场就都不动）。 */
    val active: Boolean,
    /** 1 = 推进（往里进），-1 = 退回（往外退）。 */
    val direction: Int,
    /** 手指正按着往回拖。 */
    val dragActive: Boolean,
    /** 拖拽进度（0 → 1）。 */
    val dragProgress: androidx.compose.runtime.MutableFloatState,
    /** 转场进度（0 → 1）。 */
    val progress: androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
) {
    /** 当前该走到哪：拖拽跟手时用手指的位置，否则用转场进度。 */
    fun current(): Float = if (dragActive) dragProgress.floatValue else progress.value
}


/** 页面的稳定身份：转场时做 key，保证同一页的组合不会被拆掉重建。 */
private fun HomePage.identity(): String = when (this) {
    is HomePage.Detail -> "Detail:${entry.ref.id}"
    is HomePage.Login -> "Login:${platform.name}"
    is HomePage.Custom -> "Custom:${slot ?: "list"}"
    else -> this::class.simpleName ?: "Page"
}

/**
 * 边缘返回手势的起始范围：从屏幕左边这么宽以内按下才可能触发。
 *
 * 手势导航的机型上，最边缘约 24dp 由系统接管（系统返回 → 我们的弹簧动画）；
 * 再往里这一段归我们，手指按住往右拖页面就跟着走。
 */
private val EdgeZone = 56.dp

/**
 * 拖动进度：0 = 当前页还在原位，1 = 完全退回父页。
 * 拖过头有橡皮筋阻尼，但不会把页面拽到屏幕外。
 */
private fun rubberProgress(raw: Float): Float {
    val lim = raw.coerceIn(0f, 1f)
    val over = raw - lim
    return if (over > 0f) lim + 0.12f * (1f - 1f / (over * 3f + 1f)) else lim
}

@Composable
private fun PageLayer(
    page: HomePage,
    role: LayerRole,
    anim: LayerAnim,
    content: @Composable (HomePage) -> Unit,
) {
    val atmosphere = LocalAtmosphere.current
    val scenic = page == HomePage.Main && atmosphere.scenic
    // 这一页的内容**永远**从下面那个 Box 里画出去。
    // Compose 按调用点分组：同一个页面的内容换个调用点画，这一层的组合就被拆掉重建，
    // remember 全丢——今天页的进场进度、滚动位置、列表状态全归零，
    // 从详情页返回时整页动画会重播一遍（2026-12-24 修过一次，别再破）。
    Box(
        Modifier
            .fillMaxSize()
            .nativeAtmosphere(scenic = scenic)
            .graphicsLayer {
                // 最上面那页整层滑动（含底色），推进时它从右边盖进来
                if (role == LayerRole.Top && anim.active) {
                    val p = anim.current()
                    translationX = if (anim.direction > 0) {
                        size.width * (1f - p)
                    } else {
                        size.width * p
                    }
                }
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    // 下面那页只退 30%（视差），底色不跟着动
                    if (role == LayerRole.Static && anim.active) {
                        val p = anim.current()
                        translationX = if (anim.direction > 0) {
                            -0.3f * size.width * p.coerceIn(0f, 1.1f)
                        } else {
                            -0.3f * size.width * (1f - p.coerceIn(0f, 1.1f))
                        }
                    }
                },
        ) {
            content(page)
        }
        // 遮罩：盖住下面那页，不跟着它动
        if (role == LayerRole.Static && anim.active) {
            Box(
                Modifier
                    .fillMaxSize()
                    // 透明度层必须包住黑色背景：写在 background 之后就管不到它了
                    .graphicsLayer {
                        val p = anim.current()
                        val dim = if (anim.direction > 0) 0.14f * p else 0.14f * (1f - p)
                        alpha = dim.coerceIn(0f, 0.14f)
                    }
                    .background(Color.Black),
            )
        }
    }
}


/**
 * 页签内容层。
 *
 * 平时**不录**进后景层：录一遍等于整页画两遍，滚动时那一半的开销全在这里。
 * 只有弹窗打开时才录——那时弹窗的玻璃要折射背后的页面内容，而页面反正不动。
 *
 * 「有没有弹窗」在这里读，而不是在首页读：状态变化只会让这一小层重组，
 * 不会把整页拖下水。
 */
@Composable
private fun PageContentLayer(
    pageBackdrop: com.kyant.backdrop.backdrops.LayerBackdrop,
    content: @Composable () -> Unit,
) {
    val dialogOpen = LocalDialogOverlay.current?.hasDialogs == true
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (dialogOpen) Modifier.layerBackdrop(pageBackdrop) else Modifier),
    ) {
        content()
    }
}

/**
 * 走查用：给假账号配好今天的状态，方便一眼看到完成 / 待执行 / 过期三种卡。
 * 只写在 preview 分支里，真实运行时不会走到。
 */
private fun previewStates(
    accounts: List<AccountEntry>,
    pendingAt: Long,
): Map<AccountRef, AccountCardState> =
    accounts.associate { entry ->
        entry.ref to when {
            entry.expired -> AccountCardState(AccountState.EXPIRED, "")
            entry.ref == AccountRef(Platform.HEYBOX, 0) ->
                AccountCardState(AccountState.DONE, "经验 +90 · H币 +300", "09:12")
            entry.ref == AccountRef(Platform.BILIBILI, 0) ->
                AccountCardState(AccountState.RUNNING, "正在观看视频…")
            entry.ref == AccountRef(Platform.HEYBOX, 1) ->
                AccountCardState(
                    AccountState.PENDING,
                    "",
                    formatClock(pendingAt, System.currentTimeMillis()),
                )
            entry.ref == AccountRef(Platform.TIEBA, 0) ->
                AccountCardState(AccountState.DONE, "签到 12 个吧", "08:40")
            entry.ref == AccountRef(Platform.NETEASE, 0) ->
                AccountCardState(AccountState.DONE, "成长值 +2 · 云贝 +100", "08:26")
            entry.ref == AccountRef(Platform.MIHOYO, 0) ->
                AccountCardState(AccountState.DONE, mihoyoGameNames(" / "), "08:15")
            entry.ref == AccountRef(Platform.SKLAND, 0) ->
                AccountCardState(AccountState.DONE, "明日方舟 · 终末地", "08:05")
            entry.ref == AccountRef(Platform.KURO, 0) ->
                AccountCardState(AccountState.DONE, "鸣潮 · 战双", "07:58")
            entry.ref == AccountRef(Platform.SONKWO, 0) ->
                AccountCardState(AccountState.DONE, "果豆 +10", "07:50")
            entry.ref == AccountRef(Platform.CLOUD189, 0) ->
                AccountCardState(AccountState.DONE, "空间 +30 MB", "07:42")
            entry.ref == AccountRef(Platform.WEIBO, 0) ->
                AccountCardState(AccountState.DONE, "超话签到 3 个", "07:36")
            entry.ref == AccountRef(Platform.SMZDM, 0) ->
                AccountCardState(AccountState.DONE, "积分 +5 · 连签 6 天", "07:28")
            entry.ref == AccountRef(Platform.VIVO, 0) ->
                AccountCardState(AccountState.DONE, "积分 +5 · 连签 3 天", "07:20")
            entry.ref == AccountRef(Platform.WORKBUDDY, 0) ->
                AccountCardState(AccountState.DONE, "积分 +100 · 连签 3 天", "07:15")
            else -> AccountCardState(AccountState.NONE, "")
        }
    }

/**
 * 所有账号里最早的一个下次触发，连同它是哪种排班。
 *
 * 种类要跟着账号走：不同账号可能一个在排队、一个在重试，
 * 只看时间说不出「下次会发生什么」。
 */
internal fun earliestNextTrigger(context: Context, accounts: List<AccountEntry>): Long =
    earliestNext(context, accounts).first

/** 最早的下次触发与它的排班种类。 */
internal fun earliestNext(context: Context, accounts: List<AccountEntry>): Pair<Long, String> =
    accounts
        // 暂停、过期、没凭据的账号不会执行，别把它们的旧时间算进「下次」
        .filter { it.hasCredentials && !it.paused && !it.expired }
        .map { AccountRegistry.nextTrigger(context, it.ref) to it.ref }
        .filter { it.first > 0L }
        .minByOrNull { it.first }
        ?.let { (at, ref) -> at to AccountRegistry.nextKind(context, ref) }
        ?: (0L to com.heybox.checkin.data.NextKind.NONE)

/**
 * 一个账号今天的卡片状态。
 *
 * 「今天跑没跑」从历史里查，不另外存一份状态：导入备份后两处数据源会短暂不一致，
 * 从历史派生就永远一致。
 *
 * 待执行时右侧要给出**具体几点会跑**：时刻来自 `nextTrigger`，就是闹钟实际排定的那一刻，
 * 所以和「设置 → 执行时段」的窗口对得上，每个账号也各是各的随机点。状态本身由分组标题和
 * 时钟图标表达，卡片第二行不再写一句「今天还没执行」。
 *
 * 已知局限：`nextTrigger` 还在未来、但闹钟已经被 ROM 静默清掉时，这里仍会显示那个时刻。
 * App 侧查不到 AlarmManager 里还有没有闹钟，只能靠「每次进 App 的 resumeTick 会逐账号 rearm」
 * 兜着——只要你正在看这个时间，它大概率是真排着的。
 */
internal fun accountState(context: Context, entry: AccountEntry): AccountCardState {
    val now = System.currentTimeMillis()
    // 登录快到期的账号要提前说一声：网易云这类会话过期后要重新登录，
    // 等签到失败才发现就晚了。
    val expiryNote = entry.expiresAt?.let { at ->
        val days = daysUntilExpiry(at, now)
        if (days in 1..3) "登录 $days 天后到期" else null
    }
    val state = baseAccountState(context, entry, now)
    return if (expiryNote == null) {
        state
    } else {
        state.copy(subtitle = listOfNotNull(state.subtitle, expiryNote).joinToString(" · "))
    }
}

private fun baseAccountState(context: Context, entry: AccountEntry, now: Long): AccountCardState {
    val ref = entry.ref
    if (entry.paused) {
        return AccountCardState(AccountState.PAUSED, "")
    }
    if (entry.expired) {
        return AccountCardState(AccountState.EXPIRED, "")
    }
    if (!entry.hasCredentials) {
        return AccountCardState(AccountState.NONE, "")
    }
    val record = AccountRegistry.todayRecord(context, ref, now)
        ?: return AccountCardState(
            kind = AccountState.PENDING,
            subtitle = "",
            time = pendingTimeText(AccountRegistry.nextTrigger(context, ref), now),
        )
    val summary = record.summary
    // 卡片就在「今天」页，月日是冗余；用短格式也让已完成/待执行两列宽度对得上
    val time = formatClock(record.at, now)
    return when {
        record.signed && record.error == null -> AccountCardState(
            kind = AccountState.DONE,
            subtitle = summary.orEmpty(),
            time = time,
        )
        record.error != null -> AccountCardState(
            kind = AccountState.FAILED,
            subtitle = record.error,
            time = time,
        )
        // 执行过但既没签上也没有报错：不能当成「已完成」，要如实显示还没签上
        else -> AccountCardState(
            kind = AccountState.PENDING,
            subtitle = summary.orEmpty().ifBlank { "今天还没签上" },
            time = time,
        )
    }
}

/* ------------------------------------------------------------------ 工具 */

internal fun readPermissions(context: Context): Permissions = Permissions(
    notify = com.heybox.checkin.data.PermissionState.notificationsAllowed(context),
    battery = com.heybox.checkin.data.PermissionState.batteryAllowed(context),
    exactAlarm = com.heybox.checkin.data.PermissionState.exactAlarmAllowed(context),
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
        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

internal fun openAppSettings(context: Context) {
    startActivityKept(
        context,
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

/** 各家 ROM 的自启动页都不是公开 API：按当前厂商优先尝试，全部失败就退回应用详情。 */
internal fun openStartupSettings(context: Context) {
    val huawei = listOf(
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
    )
    val xiaomi = listOf(
        ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
    )
    val oppo = listOf(
        ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
        ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
        ComponentName("com.coloros.phonemanager", "com.coloros.phonemanager.appboot.AutoBootActivity"),
    )
    val vivo = listOf(
        ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
        ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
    )
    val samsung = listOf(
        ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
        ComponentName("com.samsung.android.sm", "com.samsung.android.sm.ui.battery.BatteryActivity"),
    )
    val meizu = listOf(
        ComponentName("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity"),
        ComponentName("com.meizu.safe", "com.meizu.safe.permission.PermissionMainActivity"),
    )
    val common = huawei + xiaomi + oppo + vivo
    val candidates = when (romFamily(Build.MANUFACTURER, Build.BRAND)) {
        RomFamily.HUAWEI -> huawei + common
        RomFamily.XIAOMI -> xiaomi + common
        RomFamily.OPPO -> oppo + common
        RomFamily.VIVO -> vivo + common
        RomFamily.SAMSUNG -> samsung + common
        RomFamily.MEIZU -> meizu + common
        RomFamily.OTHER -> common
    }.distinct()
    for (component in candidates) {
        val launched = startActivityKept(
            context,
            Intent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        if (launched) return
    }
    openAppSettings(context)
}
