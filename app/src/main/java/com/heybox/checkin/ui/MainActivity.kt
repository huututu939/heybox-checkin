package com.heybox.checkin.ui

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.heybox.checkin.core.DeviceInfo
import com.heybox.checkin.core.HeyboxConfig
import com.heybox.checkin.core.SessionInfo
import com.heybox.checkin.data.AccountSummary
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.InboxLevel
import com.heybox.checkin.data.InboxMessage
import com.heybox.checkin.data.MAX_ACCOUNTS
import com.heybox.checkin.data.NoteItem
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.UpdateCheck
import com.heybox.checkin.data.UpdateInfo
import com.heybox.checkin.ui.theme.HeyboxTheme
import com.heybox.checkin.ui.theme.GlassBackdrop
import com.heybox.checkin.ui.theme.LocalBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.heybox.checkin.widget.Widget2x2Provider
import com.heybox.checkin.widget.Widget4x1Provider
import com.heybox.checkin.widget.Widgets
import com.heybox.checkin.work.Scheduler

class MainActivity : ComponentActivity() {

    private val store by lazy { SessionStore(this) }
    private val resumeTick = mutableIntStateOf(0)
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /**
     * 「最近任务隐藏」：用户按 Home / 最近任务离开时把任务整个结束，多任务里就不留卡片。
     * EMUI 这类 ROM 不认 manifest 的 excludeFromRecents，只有主动移除任务才有效。
     * 注意：这不是 force-stop，闹钟不受影响；但未锁定卡片时系统可能连带回收进程。
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (skipHideOnLeave) {
            skipHideOnLeave = false
            return
        }
        if (store.hideFromRecents()) finishAndRemoveTask()
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
        skipHideOnLeave = false
    }

    /** 通知上的「重新登录」走 singleTop，这里把新 Intent 接过来。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        resumeTick.intValue++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 系统默认会给手势条加一层半透明保护色（浅色主题下就是一条白边），关掉才真正沉浸。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        requestPinFromIntent()
        setContent {
            var appearance by remember { mutableStateOf(store.appearance()) }
            val dark = when (appearance) {
                "light" -> false
                "dark" -> true
                else -> isSystemInDarkTheme()
            }
            // 状态栏图标的深浅必须跟着主题，不然浅色下时间是白的、看不见。
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            HeyboxTheme(darkTheme = dark) {
                val bgBackdrop = rememberLayerBackdrop()
                Box(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .layerBackdrop(bgBackdrop),
                    ) {
                        GlassBackdrop()
                    }
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalBackdrop provides bgBackdrop,
                    ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        App(
                        store = store,
                        appearance = appearance,
                        darkTheme = dark,
                        resumeTick = resumeTick.intValue,
                        onAppearanceChange = { mode ->
                            store.setAppearance(mode)
                            appearance = mode
                        },
                    )
                    }
                }
            }
        }
    }
    }

    /**
     * 仅 debug 包：`am start --es pin_widget 4x1` / `2x2` 直接请桌面把小组件钉到主屏，
     * 省去手动长按桌面找入口的步骤。release 包里这段不会执行。
     */
    private fun requestPinFromIntent() {
        if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0) return
        val kind = intent?.getStringExtra("pin_widget") ?: return
        val provider = if (kind == "2x2") Widget2x2Provider::class.java else Widget4x1Provider::class.java
        val manager = AppWidgetManager.getInstance(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.isRequestPinAppWidgetSupported) {
            manager.requestPinAppWidget(ComponentName(this, provider), null, null)
        }
    }

    companion object {
        /** 登录过期通知的「重新登录」用它直达登录页。 */
        const val EXTRA_OPEN_LOGIN = "open_login"

        /**
         * 从 App 内点开外部链接时置位一次：浏览器启动同样会触发 onUserLeaveHint，
         * 不跳过的话任务会被一起移除，用户从浏览器按返回就落到桌面而不是 App。
         */
        internal var skipHideOnLeave = false
    }
}

/**
 * 设计走查用的假数据：最近 95 天绝大多数完成，偶尔跳过，几个月各有一两天失败。
 *
 * @param missed 为 true 时最近三天都失败，用来看「连续没签上」提示条。
 */
private fun previewRunHistory(missed: Boolean = false): List<RunRecord> {
    fun at(daysAgo: Int): Long = java.util.Calendar.getInstance().apply {
        add(java.util.Calendar.DAY_OF_YEAR, -daysAgo)
        set(java.util.Calendar.HOUR_OF_DAY, 9 + daysAgo % 5)
        set(java.util.Calendar.MINUTE, 10)
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun done(daysAgo: Int) = RunRecord(
        at = at(daysAgo),
        executed = true,
        expDelta = 90,
        coinDelta = 300,
        batteryDelta = 1,
        exp = 170,
        // 余额要能看出走势，走势图才有东西可画
        coin = 700L + (34 - daysAgo) * 4L,
        battery = 5,
        level = 3,
        maxExp = 200,
        signed = true,
        taskStates = mapOf("sign" to "finish", "1" to "finish", "19" to "finish", "31" to "finish"),
    )

    fun skipped(daysAgo: Int) = done(daysAgo).copy(
        executed = false,
        expDelta = null,
        coinDelta = 0,
        batteryDelta = null,
    )

    fun failed(daysAgo: Int) = RunRecord.failure(
        at = at(daysAgo),
        message = if (daysAgo % 2 == 0) "小黑盒服务器 500" else "网络没接通",
        kind = if (daysAgo % 2 == 0) FailureKind.SERVER else FailureKind.NETWORK,
        // 失败那天任务没跑完，四件里不该显示「已完成」
    ).withBalanceOf(done(daysAgo)).copy(taskStates = emptyMap())

    // 造 95 天的数据：跨四个月，用来检查月份切换与更长的余额走势；
    // 14、15 号两天留空，让月历的「没跑」计数有东西可看
    return (94 downTo 0).mapNotNull { daysAgo ->
        when {
            daysAgo == 14 || daysAgo == 15 -> null
            missed && daysAgo <= 2 -> failed(daysAgo)
            daysAgo == 0 -> done(0)
            daysAgo == 9 || daysAgo == 23 || daysAgo == 57 || daysAgo == 78 -> failed(daysAgo)
            daysAgo % 7 == 3 -> skipped(daysAgo)
            else -> done(daysAgo)
        }
    }
}

/** 走查更新弹窗用的假数据：三条改动，用来验证「只显示两条 + 全部 N 条」。 */
private fun previewUpdateInfo() = UpdateInfo(
    tag = "v1.6.2",
    url = UpdateCheck.RELEASES_URL,
    apkSize = 8_820_850,
    changes = listOf(
        NoteItem("优化", "更新提示按「新增 / 优化 / 修复」分条显示本版改动，不再堆成一整段"),
        NoteItem("修复", "首页出现提示条时，「立即执行一次」被悬浮底栏遮挡"),
        NoteItem("优化", "这一条只用来验证超出的「全部 3 条改动」链接"),
    ),
)

/** 走查账号切换用：两个假账号，ID 明显不是真的，不写任何会话。 */
private fun previewAccountSummaries(): List<AccountSummary> = listOf(
    AccountSummary(slot = 0, heyboxId = "100000777", alias = "账号 1", expired = false, current = true),
    AccountSummary(slot = 1, heyboxId = "100000002", alias = "小号", expired = true, current = false),
)

/** 走查收件箱用的假公告；只存在于 debug 包，release 不会展示。 */
private fun previewInboxMessages(): List<InboxMessage> {
    val now = System.currentTimeMillis()
    return listOf(
        InboxMessage(
            id = "preview-reward-delay",
            title = "签到奖励延迟说明",
            body = "最近有用户反馈：签到显示成功，但「今日到账」里的 H 币是 +0。\n\n" +
                "原因是小黑盒的奖励结算偶尔会比签到状态晚几分钟到几十分钟。盒签会读取签到接口返回的奖励，" +
                "并在下一次核对时补上增量。\n\n" +
                "如果一整天都没有到账，可能是账号触发了平台风控，可以到官方 App 里看一次签到记录。",
            publishedAt = now - 2 * 3600_000L,
            level = InboxLevel.IMPORTANT,
            pinned = true,
        ),
        InboxMessage(
            id = "preview-maintenance",
            title = "12 月 3 日凌晨接口维护",
            body = "官方接口计划在 12 月 3 日 02:00–04:00 维护，期间可能无法完成签到。\n\n" +
                "如果执行窗口落在维护时段，盒签会在维护结束后按当晚补签逻辑再试一次。",
            publishedAt = now - 3 * 24 * 3600_000L,
            level = InboxLevel.WARNING,
        ),
        InboxMessage(
            id = "preview-release",
            title = "v1.13.1 已发布",
            body = "这一版补上了推送回执，自检不再把「自启动」误报为异常，更新检查也不会被上一次的 12 小时时间戳挡住。\n\n" +
                "到「设置 → 关于 → 检查更新」即可下载覆盖安装。",
            publishedAt = now - 9 * 24 * 3600_000L,
        ),
    )
}

@Composable
private fun App(
    store: SessionStore,
    appearance: String,
    darkTheme: Boolean,
    resumeTick: Int,
    onAppearanceChange: (String) -> Unit,
) {
    val context = LocalContext.current
    // 当前账号槽位；账号切换后 accountStore 与 config 一起重建，页面状态跟着换。
    var activeSlot by remember { mutableIntStateOf(store.currentSlot()) }
    val accountStore = remember(activeSlot) { SessionStore(context, activeSlot) }
    var config by remember(activeSlot) { mutableStateOf(SessionStore(context, activeSlot).load()) }
    // 设计走查用：`--ez preview_accounts true` 在首页展示两个假账号，不写任何会话。
    val previewAccounts = remember {
        val activity = context as? ComponentActivity
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        debuggable && activity?.intent?.getBooleanExtra("preview_accounts", false) == true
    }
    var accounts by remember(previewAccounts) {
        mutableStateOf(if (previewAccounts) previewAccountSummaries() else store.accountSummaries())
    }
    var adding by remember { mutableStateOf(false) }
    var addSlot by remember { mutableIntStateOf(0) }
    // 通知上的「重新登录」：清掉失效凭据落到登录页，定时与外观保留；只影响通知指定的账号
    val openLogin = remember(resumeTick) {
        (context as? ComponentActivity)?.intent?.getBooleanExtra(MainActivity.EXTRA_OPEN_LOGIN, false) == true
    }
    val openLoginSlot = remember(resumeTick) {
        (context as? ComponentActivity)?.intent?.getIntExtra(Scheduler.EXTRA_SLOT, -1) ?: -1
    }
    LaunchedEffect(openLogin) {
        if (openLogin) {
            val slot = if (openLoginSlot in 0 until MAX_ACCOUNTS) openLoginSlot else activeSlot
            val slotStore = SessionStore(context, slot)
            slotStore.clearCredentials()
            slotStore.clearSessionExpired()
            if (slot != activeSlot) {
                store.setCurrentSlot(slot)
                activeSlot = slot
                accounts = store.accountSummaries()
            } else {
                config = null
            }
            (context as? ComponentActivity)?.intent?.removeExtra(MainActivity.EXTRA_OPEN_LOGIN)
        }
    }
    // 设计走查用：debug 包可通过 `am start --ez preview_login true` 直接看登录页，不写任何会话。
    val previewLogin = remember {
        val activity = context as? ComponentActivity
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        debuggable && activity?.intent?.getBooleanExtra("preview_login", false) == true
    }
    val previewCode = remember {
        val activity = context as? ComponentActivity
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        debuggable && activity?.intent?.getBooleanExtra("preview_code", false) == true
    }
    val previewExpired = remember {
        val activity = context as? ComponentActivity
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        debuggable && activity?.intent?.getBooleanExtra("preview_expired", false) == true
    }
    val previewWelcome = remember {
        val activity = context as? ComponentActivity
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        debuggable && activity?.intent?.getBooleanExtra("preview_welcome", false) == true
    }
    var noticeAccepted by remember { mutableStateOf(store.acceptedNotice() >= NOTICE_VERSION) }
    // 设计走查用：debug 包带 `--ez preview_home true` 直接看首页，不写会话、不需要登录。
    val previewHome = remember {
        val activity = context as? ComponentActivity
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        debuggable && activity?.intent?.getBooleanExtra("preview_home", false) == true
    }
    val previewConfig = remember {
        HeyboxConfig(
            session = SessionInfo(heyboxId = "100000000", pkey = "", deviceId = ""),
            device = DeviceInfo(model = "JER-AN10", osVersion = "12"),
        )
    }
    // 设计走查用：让假数据最近三天都失败，检查「连续没签上」提示条
    val previewMissed = remember {
        val activity = context as? ComponentActivity
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        debuggable && activity?.intent?.getBooleanExtra("preview_missed", false) == true
    }
    val previewHistory = remember { previewRunHistory(missed = previewMissed) }
    // 设计走查用：直接弹一次更新弹窗，检查改动条目的排版
    val previewUpdate = remember {
        val activity = context as? ComponentActivity
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        debuggable && activity?.intent?.getBooleanExtra("preview_update", false) == true
    }
    // 设计走查用：直接打开收件箱，检查未读、展开与明暗外观
    val previewInbox = remember {
        val activity = context as? ComponentActivity
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        debuggable && activity?.intent?.getBooleanExtra("preview_inbox", false) == true
    }
    // 假公告只造一次：每次重组都新建列表会让弹窗里的展开状态反复重置
    val previewInboxData = remember(previewInbox) {
        if (previewInbox) previewInboxMessages() else null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        if (previewWelcome || (!noticeAccepted && !previewHome && !previewLogin && !previewCode && !previewExpired)) {
            WelcomeScreen(
                onAccept = {
                    if (!previewWelcome) store.acceptNotice(NOTICE_VERSION)
                    noticeAccepted = true
                },
            )
        } else if ((config == null && !previewHome) || previewLogin || adding) {
            // 添加账号时登录到空槽位；首次登录 / 重登落到当前槽位
            val loginSlot = if (adding) addSlot else activeSlot
            // store 必须随槽位稳定重建：LoginFlow 里的 store 会决定凭据写到哪个账号
            val loginStore = remember(loginSlot) { SessionStore(context, loginSlot) }
            LoginScreen(
                context = context,
                store = loginStore,
                adding = adding,
                onCancel = if (adding) ({ adding = false }) else null,
                onLoggedIn = { newConfig ->
                    val target = store.upsertAccount(loginSlot, newConfig.session.heyboxId)
                    if (target != null) {
                        store.setCurrentSlot(target)
                        if (target != activeSlot) {
                            activeSlot = target
                        } else {
                            config = newConfig
                        }
                        accounts = store.accountSummaries()
                        adding = false
                        // 重新登录补当天：过期当天 09:00 的闹钟已被排到次日，21:00 才重登的话
                        // 当天没有闹钟、截止检查也过了（当时还是过期态）——不补就静默丢一天。
                        // 窗口内重抽今天的点；窗口已过（catchUp）1–3 分钟后立刻补跑
                        if (!SessionStore(context, target).ranToday()) Scheduler.scheduleNext(context, target)
                    } else {
                        // 槽位在登录途中被别的账号占了：刚写进去的凭据不能留着覆盖它
                        SessionStore(context, loginSlot).clearCredentials()
                        adding = false
                    }
                },
                previewCode = previewCode,
            )
        } else {
            key(activeSlot) {
                HomeScreen(
                context = context,
                store = accountStore,
                config = config ?: previewConfig,
                accounts = accounts,
                activeSlot = activeSlot,
                previewHistory = if (previewHome) previewHistory else null,
                previewUpdate = if (previewUpdate) previewUpdateInfo() else null,
                previewInbox = previewInboxData,
                appearance = appearance,
                darkTheme = darkTheme,
                resumeTick = resumeTick,
                previewExpired = previewExpired,
                onAppearanceChange = onAppearanceChange,
                onSwitchAccount = { slot ->
                    if (slot != activeSlot) {
                        if (previewAccounts) {
                            activeSlot = slot
                            accounts = accounts.map { it.copy(current = it.slot == slot) }
                        } else {
                            store.setCurrentSlot(slot)
                            activeSlot = slot
                            accounts = store.accountSummaries()
                            Widgets.refresh(context)
                        }
                    }
                },
                onAddAccount = {
                    if (!previewAccounts) {
                        val used = store.accountSlots().toSet()
                        val free = (0 until MAX_ACCOUNTS).firstOrNull { it !in used }
                        if (free != null) {
                            addSlot = free
                            adding = true
                        }
                    }
                },
                onRenameAccount = { slot, alias ->
                    if (!previewAccounts) {
                        store.setAccountAlias(slot, alias)
                        accounts = store.accountSummaries()
                    }
                },
                onReloginAccount = { slot ->
                    // 只清这个账号的凭据，保留定时、备注与另一个账号
                    val slotStore = SessionStore(context, slot)
                    slotStore.clearCredentials()
                    slotStore.clearSessionExpired()
                    if (slot != activeSlot) {
                        store.setCurrentSlot(slot)
                        activeSlot = slot
                        accounts = store.accountSummaries()
                    } else {
                        config = null
                    }
                },
                onLogout = {
                    if (previewAccounts) {
                        accounts = accounts.filterNot { it.slot == activeSlot }
                        config = null
                    } else {
                        Scheduler.cancel(context, activeSlot)
                        store.removeAccount(activeSlot)
                        accounts = store.accountSummaries()
                        val remaining = store.accountSlots()
                        if (remaining.isEmpty()) {
                            config = null
                            store.setCurrentSlot(0)
                        } else {
                            val next = remaining.first()
                            store.setCurrentSlot(next)
                            activeSlot = next
                        }
                        Widgets.refresh(context)
                    }
                },
                )
            }
        }
    }
}
