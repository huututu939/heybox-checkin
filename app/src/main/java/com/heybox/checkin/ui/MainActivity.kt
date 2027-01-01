package com.heybox.checkin.ui

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay
import com.heybox.checkin.core.DeviceInfo
import com.heybox.checkin.core.HeyboxConfig
import com.heybox.checkin.core.SessionInfo
import com.heybox.checkin.core.platform.PlatformAuthenticator
import com.heybox.checkin.core.platform.mihoyo.MihoyoGame
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.InboxLevel
import com.heybox.checkin.data.InboxMessage

import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.NoteItem
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.UpdateCheck
import com.heybox.checkin.data.UpdateInfo
import com.heybox.checkin.ui.theme.HeyboxTheme
import com.heybox.checkin.ui.theme.AtmosphereState
import com.heybox.checkin.ui.theme.GlassBackdrop
import com.heybox.checkin.ui.theme.LocalAtmosphere
import com.heybox.checkin.ui.theme.LocalBackdrop
import com.heybox.checkin.ui.theme.ProvideGlassQuality
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.heybox.checkin.widget.Widget2x2Provider
import com.heybox.checkin.widget.Widget4x1Provider
import com.heybox.checkin.widget.Widgets
import com.heybox.checkin.work.CheckInService
import com.heybox.checkin.work.CheckInTileService
import com.heybox.checkin.work.Scheduler

class MainActivity : ComponentActivity() {

    private val store by lazy { SessionStore(this) }
    private val resumeTick = mutableIntStateOf(0)
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /**
     * 让首启说明页读完之后再问通知权限。
     *
     * 权限弹窗会盖住说明页，倒计时在弹窗后面走完，「强制阅读」就没意义了，
     * 所以推迟到用户接受说明之后再问。
     */
    internal fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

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
        requestPinFromIntent()
        setContent {
            var appearance by remember { mutableStateOf(store.appearance()) }
            val systemDark = isSystemInDarkTheme()
            fun darkFor(mode: String): Boolean = when (mode) {
                "light" -> false
                "dark" -> true
                else -> systemDark
            }
            val dark = darkFor(appearance)
            val motionScale = rememberMotionScale()
            var themeReveal by remember { mutableStateOf<ThemeRevealRequest?>(null) }
            var revealSeq by remember { mutableIntStateOf(0) }
            val toastHost = remember { ToastHost() }
            DisposableEffect(toastHost) {
                ToastCenter.attach(toastHost)
                onDispose { ToastCenter.detach(toastHost) }
            }
            // 状态栏图标的深浅必须跟着主题，不然浅色下时间是白的、看不见。
            // 旋转/分屏走 configChanges 不重建 Activity，系统栏图标外观会被窗口配置变化重置一次，
            // 所以把 configuration 也当 key，配置一变重新写一遍。
            val configuration = LocalConfiguration.current
            LaunchedEffect(dark, configuration) {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            HeyboxTheme(darkTheme = dark) {
                // 帧率哨兵：扛不住就自动降玻璃档位
                ProvideGlassQuality {
                val bgBackdrop = rememberLayerBackdrop()
                // 页面内容单独录一层：底栏的玻璃珠和弹窗都要折射「页面上的东西」，
                // 只折射背景光斑的话，玻璃里什么都没有
                val pageBackdrop = rememberLayerBackdrop()
                // 弹窗宿主：弹窗不再开独立窗口，改成同窗口 overlay
                val dialogHost = remember { DialogOverlayHost() }
                val atmosphere = remember { AtmosphereState() }
                androidx.compose.runtime.CompositionLocalProvider(
                    LocalAtmosphere provides atmosphere,
                ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .layerBackdrop(bgBackdrop),
                    ) {
                        GlassBackdrop(scenic = atmosphere.scenic)
                    }
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalBackdrop provides bgBackdrop,
                        LocalDialogOverlay provides dialogHost,
                    ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        App(
                        store = store,
                        appearance = appearance,
                        darkTheme = dark,
                        resumeTick = resumeTick.intValue,
                        pageBackdrop = pageBackdrop,
                        onAppearanceChange = { mode, origin ->
                            store.setAppearance(mode)
                            val nextDark = darkFor(mode)
                            if (origin != null && motionScale > 0f && nextDark != dark) {
                                themeReveal = ThemeRevealRequest((++revealSeq).toLong(), mode, nextDark, origin)
                            } else {
                                themeReveal = null
                                appearance = mode
                            }
                        },
                    )
                        // 弹窗画在最上面：遮罩盖得住状态栏，卡片也折射得到整页内容
                        androidx.compose.runtime.CompositionLocalProvider(
                            LocalBackdrop provides rememberCombinedBackdrop(bgBackdrop, pageBackdrop),
                        ) {
                            DialogOverlayHost(dialogHost)
                        }
                    }
                    }
                    ToastOverlayHost(toastHost)
                    // 墨滴换主题：盖在弹窗与提示上面，铺满后才真正切主题
                    ThemeRevealHost(
                        request = themeReveal,
                        onCovered = { req ->
                            if (themeReveal?.id == req.id) appearance = req.targetMode
                        },
                        onFinished = { req ->
                            if (themeReveal?.id == req.id) themeReveal = null
                        },
                        modifier = Modifier.fillMaxSize(),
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

        /** 只有本应用通知里的 PendingIntent 能带上这个随机串，外部伪造的 open_login 会被忽略。 */
        const val EXTRA_OPEN_LOGIN_TOKEN = "open_login_token"

        /** 「有新版本」通知点进来时置位一次：直接把更新弹窗摆出来，别让用户找。 */
        const val EXTRA_OPEN_UPDATE = "open_update"

        /** 失败通知的「查看处理」：只导航到账号详情，不清凭据。 */
        const val EXTRA_OPEN_REPAIR = "open_repair"

        /** 未执行提醒点进来：直接打开运行状态页。 */
        const val EXTRA_OPEN_STATUS = "open_status"

        /** 奖励对账提醒点进来：直接打开奖励对账页。 */
        const val EXTRA_OPEN_AUDIT = "open_audit"

        /** 月报通知点进来：直接打开月报页。 */
        const val EXTRA_OPEN_REPORT = "open_report"

        /** 桌面长按图标的快捷方式：run_all / status / record。 */
        const val EXTRA_SHORTCUT = "shortcut"

        /**
         * 从 App 内点开外部链接时置位一次：浏览器启动同样会触发 onUserLeaveHint，
         * 不跳过的话任务会被一起移除，用户从浏览器按返回就落到桌面而不是 App。
         */
        internal var skipHideOnLeave = false
    }
}

/**
 * 走查用的假账号：每个平台各一个，外加一个备用小黑盒账号。
 * 纯界面数据，不写任何会话。
 */
private fun previewAccountEntries(): List<AccountEntry> = listOf(
    AccountEntry(
        ref = AccountRef(Platform.HEYBOX, 0),
        label = "夜航",
        platform = Platform.HEYBOX,
        slot = 0,
        expired = false,
        paused = false,
        hasCredentials = true,
    ),
    AccountEntry(
        ref = AccountRef(Platform.BILIBILI, 0),
        label = "星野",
        platform = Platform.BILIBILI,
        slot = 0,
        expired = false,
        paused = false,
        hasCredentials = true,
    ),
    AccountEntry(
        ref = AccountRef(Platform.TIEBA, 0),
        label = "阿岚",
        platform = Platform.TIEBA,
        slot = 0,
        expired = true,
        paused = false,
        hasCredentials = true,
    ),
    AccountEntry(
        ref = AccountRef(Platform.NETEASE, 0),
        label = "听风的耳朵",
        platform = Platform.NETEASE,
        slot = 0,
        expired = false,
        paused = false,
        hasCredentials = true,
    ),
    AccountEntry(
        ref = AccountRef(Platform.MIHOYO, 0),
        label = "旅行者",
        platform = Platform.MIHOYO,
        slot = 0,
        expired = false,
        paused = false,
        hasCredentials = true,
    ),
    AccountEntry(
        ref = AccountRef(Platform.SKLAND, 0),
        label = "罗德岛干员",
        platform = Platform.SKLAND,
        slot = 0,
        expired = false,
        paused = false,
        hasCredentials = true,
    ),
    AccountEntry(
        ref = AccountRef(Platform.KURO, 0),
        label = "漂泊者",
        platform = Platform.KURO,
        slot = 0,
        expired = false,
        paused = false,
        hasCredentials = true,
    ),
    AccountEntry(
        ref = AccountRef(Platform.SONKWO, 0),
        label = "杉果玩家",
        platform = Platform.SONKWO,
        slot = 0,
        expired = false,
        paused = false,
        hasCredentials = true,
    ),
    AccountEntry(
        ref = AccountRef(Platform.WEIBO, 0),
        label = "冲浪选手",
        platform = Platform.WEIBO,
        slot = 0,
        expired = false,
        paused = false,
        hasCredentials = true,
    ),
    AccountEntry(
        ref = AccountRef(Platform.CLOUD189, 0),
        label = "云上住客",
        platform = Platform.CLOUD189,
        slot = 0,
        expired = false,
        paused = false,
        hasCredentials = true,
    ),
    AccountEntry(
        ref = AccountRef(Platform.SMZDM, 0),
        label = "值得买用户",
        platform = Platform.SMZDM,
        slot = 0,
        expired = false,
        paused = false,
        hasCredentials = true,
    ),
    AccountEntry(
        ref = AccountRef(Platform.BAIDUPAN, 0),
        label = "网盘用户",
        platform = Platform.BAIDUPAN,
        slot = 0,
        expired = false,
        paused = false,
        hasCredentials = true,
    ),
    AccountEntry(
        ref = AccountRef(Platform.WORKBUDDY, 0),
        label = "AI 助手用户",
        platform = Platform.WORKBUDDY,
        slot = 0,
        expired = false,
        paused = false,
        hasCredentials = true,
    ),
    AccountEntry(
        ref = AccountRef(Platform.VIVO, 0),
        label = "社区玩家",
        platform = Platform.VIVO,
        slot = 0,
        expired = false,
        paused = false,
        hasCredentials = true,
    ),
    AccountEntry(
        ref = AccountRef(Platform.OPPO, 0),
        label = "商城用户",
        platform = Platform.OPPO,
        slot = 0,
        expired = false,
        paused = false,
        hasCredentials = true,
    ),
    AccountEntry(
        ref = AccountRef(Platform.HEYBOX, 1),
        label = "备用号",
        platform = Platform.HEYBOX,
        slot = 1,
        expired = false,
        paused = false,
        hasCredentials = true,
    ),
)

/**
 * 走查用：今天每个账号各自的记录。
 *
 * 预览历史是按平台给的，同平台的两个槽位共用一份 —— 那是记录页那几屏的简化。
 * 但「今日收益」是**按账号**合并的，同一份记录被两个账号各算一遍就会翻倍，
 * 所以这里单独造一份按账号的：备用号给不同的数，正好能看出合并对不对。
 */
private fun previewTodayByRef(): Map<AccountRef, RunRecord> {
    val now = System.currentTimeMillis()
    val out = LinkedHashMap<AccountRef, RunRecord>()
    previewAccountEntries().forEach { entry ->
        val platform = entry.platform
        val record = if (platform == Platform.HEYBOX) {
            // 小黑盒走顶层 delta：两个号各给一份不同的
            val exp = if (entry.slot == 0) 90L else 45L
            val coin = if (entry.slot == 0) 300L else 120L
            RunRecord(
                at = now,
                executed = true,
                expDelta = exp,
                coinDelta = coin,
                batteryDelta = 1L,
                exp = 170L,
                coin = 700L,
                battery = 5L,
                level = 3L,
                maxExp = 200L,
                signed = true,
                taskStates = mapOf("sign" to "finish"),
            )
        } else {
            RunRecord.fromPlatform(
                at = now,
                platform = platform,
                success = true,
                summary = "",
                rewards = previewTodayRewards(platform),
            )
        }
        out[entry.ref] = record
    }
    return out
}

/** 走查用：各平台今天拿到的增量，与 [platformPreview] 的 rewards 同一套口径。 */
private fun previewTodayRewards(platform: Platform): Map<String, Long> = when (platform) {
    Platform.HEYBOX -> emptyMap()
    Platform.CUSTOM -> emptyMap()
    Platform.BILIBILI -> mapOf("exp" to 15L)
    Platform.TIEBA -> mapOf("forums" to 28L)
    Platform.NETEASE -> mapOf("point" to 2L, "yunbei" to 100L, "vip_points" to 3L)
    Platform.MIHOYO -> mapOf("signed" to 4L, "roles" to 6L, "bbs_points" to 50L)
    Platform.SKLAND -> mapOf("signed" to 1L, "roles" to 3L)
    Platform.KURO -> mapOf("signed" to 2L)
    Platform.SONKWO -> mapOf("signed" to 1L, "beans" to 30L)
    Platform.WEIBO -> mapOf("signed" to 3L, "topics" to 5L)
    Platform.CLOUD189 -> mapOf("signed" to 1L, "bonus" to 30L, "capacity" to 10_240L)
    Platform.SMZDM -> mapOf("signed" to 1L, "days" to 6L, "points_add" to 5L, "gold" to 1_234L, "silver" to 56L)
    Platform.VIVO -> mapOf("signed" to 1L, "points" to 5L, "days" to 3L)
    Platform.ZAIMANHUA -> mapOf("signed" to 1L, "points" to 5L, "days" to 3L)
    Platform.QIDIAN -> mapOf("signed" to 1L, "days" to 3L, "week" to 5L, "fragments" to 2L)
    Platform.BAIDUPAN -> mapOf("signed" to 1L, "growth" to 17L, "days" to 5L, "points" to 1_234L)
    Platform.WORKBUDDY -> mapOf("signed" to 1L, "credit" to 100L, "growth" to 180L, "energy" to 3L, "days" to 3L)
    Platform.QUARK -> mapOf("signed" to 1L, "bonus" to 100L, "capacity" to 6_291_456L, "days" to 8L)
    Platform.OPPO -> mapOf("signed" to 1L, "points" to 5L, "days" to 12L)
}

/**
 * 登记一个新平台的账号：占一个空槽位，存下凭据，排上今天的闹钟。
 *
 * 平台满了就什么都不做——登录页会看到「2/2」，不该在这里才被拒绝。
 */
private fun registerPlatformAccount(
    context: Context,
    platform: Platform,
    cookies: Map<String, String>,
    accountId: String,
    displayName: String?,
): AccountRef? {
    val store = com.heybox.checkin.data.PlatformStore(context)
    val slot = AccountRegistry.freeSlot(context, platform) ?: return null
    val ref = store.upsert(
        platform = platform,
        slot = slot,
        accountId = accountId,
        displayName = displayName,
    ) ?: return null
    store.saveCookies(ref, cookies, displayName)
    // 重新登录后，上一次记的到期时间不再作数
    store.clearExpiresAt(ref)
    // 自动签到关着就别给新账号排闹钟：闹钟到点也会被接收器忽略，
    // 只会在卡片上留下一个「下次」时间，和关闭状态对不上。
    // 首个账号（就绪页流程）由调用方负责先排一次，就绪页确认开启后再保留。
    if (SessionStore(context).scheduledEnabled() && !AccountRegistry.ranToday(context, ref)) {
        Scheduler.scheduleNext(context, ref)
    }
    return ref
}

/**
 * 设计走查用的假数据：最近 95 天绝大多数完成，偶尔跳过，几个月各有一两天失败。
 *
 * **按平台分开造**：每个平台用自己口径的奖励（rewards + 摘要），
 * 这样在记录页点开某一天时能看到各平台真实的明细排版——
 * 平台账号的收益走 rewards 字典，小黑盒走顶层的三个 delta，两套不能混。
 *
 * @param missed 为 true 时最近三天都失败，用来看「连续没签上」提示条。
 */
private fun previewRunHistory(missed: Boolean = false): Map<Platform, List<RunRecord>> {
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

    // 小黑盒：造 95 天的数据，跨四个月，用来检查月份切换与更长的余额走势；
    // 14、15 号两天留空，让月历的「没跑」计数有东西可看
    val heybox = (94 downTo 0).mapNotNull { daysAgo ->
        when {
            daysAgo == 14 || daysAgo == 15 -> null
            missed && daysAgo <= 2 -> failed(daysAgo)
            daysAgo == 0 -> done(0).copy(signUnpaid = true)
            daysAgo == 9 || daysAgo == 23 || daysAgo == 57 || daysAgo == 78 -> failed(daysAgo)
            daysAgo % 7 == 3 -> skipped(daysAgo)
            else -> done(daysAgo)
        }
    }
    return Platform.entries.associateWith { platform ->
        if (platform == Platform.HEYBOX) heybox else platformPreview(platform, ::at, missed)
    }
}

/**
 * 别的平台的走查数据：按各自的 rewards key 造记录，摘要也按平台真实的写法来。
 *
 * 摘要里的额外信息（贴吧的失败数、米游社的游戏名单、森空岛的奖励物品、库街区的道具名）
 * 是日历弹窗里唯一能看到它们的地方，假数据里得带上才能验排版。
 */
private fun platformPreview(
    platform: Platform,
    at: (Int) -> Long,
    missed: Boolean,
): List<RunRecord> {
    val rewards: Map<String, Long>
    val summary: String
    when (platform) {
        Platform.HEYBOX -> return emptyList()
        Platform.CUSTOM -> return emptyList()
        Platform.QUARK -> {
            rewards = mapOf("bonus" to 100L, "capacity" to 6_291_456L, "days" to 8L)
            summary = "夸克网盘签到成功 +100 MB · 连续签到 8 天"
        }
        Platform.BILIBILI -> {
            rewards = mapOf("exp" to 15L)
            summary = "经验 +15"
        }
        Platform.TIEBA -> {
            rewards = mapOf("forums" to 28L)
            summary = "28 个吧已签到 · 2 个失败 · 1 个被屏蔽\n关注 40 个吧，本次签到前 30 个"
        }
        Platform.NETEASE -> {
            rewards = mapOf("point" to 2L, "yunbei" to 100L, "vip_points" to 3L)
            summary = "成长值 +2 · 云贝 +100 · 黑胶 +3"
        }
        Platform.MIHOYO -> {
            // 游戏清单跟着 MihoyoGame 走：加新游戏这里自动跟上
            rewards = mapOf("signed" to MihoyoGame.entries.size.toLong(), "roles" to 6L, "bbs_points" to 50L)
            summary = MihoyoGame.entries.joinToString(" · ") { "${it.label} 1/1" } +
                "\n社区打卡 成功（米游币 +50）"
        }
        Platform.SKLAND -> {
            rewards = mapOf("signed" to 1L, "roles" to 3L)
            summary = "明日方舟 1/1（龙门币×3000）"
        }
        Platform.KURO -> {
            rewards = mapOf("signed" to 2L)
            summary = "鸣潮 星声 ×5 · 战双 今日已签到"
        }
        Platform.SONKWO -> {
            rewards = mapOf("signed" to 1L, "beans" to 30L)
            summary = "杉果 果豆 +30"
        }
        Platform.WEIBO -> {
            rewards = mapOf("signed" to 3L, "topics" to 5L)
            summary = "微博 超话 3/5，1 个失败"
        }
        Platform.CLOUD189 -> {
            // capacity 是签到后读到的个人云总容量（MB），只在详情页当小字显示
            rewards = mapOf("signed" to 1L, "bonus" to 30L, "capacity" to 10_240L)
            summary = "天翼云盘 签到成功 +30 MB"
        }
        Platform.SMZDM -> {
            rewards = mapOf(
                "signed" to 1L,
                "days" to 6L,
                "points_add" to 5L,
                "gold" to 1_234L,
                "silver" to 56L,
            )
            summary = "什么值得买 签到成功 · 积分 +5 · 连签 6 天"
        }
        Platform.VIVO -> {
            rewards = mapOf("signed" to 1L, "points" to 5L, "days" to 3L)
            summary = "vivo社区 签到成功 · 积分 +5 · 连签 3 天"
        }
        Platform.ZAIMANHUA -> {
            rewards = mapOf("signed" to 1L, "points" to 5L, "days" to 3L)
            summary = "再漫画 签到成功 · 积分 +5 · 连签 3 天"
        }
        Platform.QIDIAN -> {
            rewards = mapOf("signed" to 1L, "days" to 3L, "week" to 5L, "fragments" to 2L)
            summary = "起点读书 签到成功 · 连签 3 天 · 本周 5/7 天"
        }
        Platform.BAIDUPAN -> {
            rewards = mapOf(
                "signed" to 1L,
                "growth" to 17L,
                "days" to 5L,
                "points" to 1_234L,
                "growth_value" to 34_567L,
                "level" to 7L,
            )
            summary = "百度网盘 签到成功 · 成长值 +17 · 连签 5 天 · 积分 1234"
        }
        Platform.WORKBUDDY -> {
            rewards = mapOf(
                "signed" to 1L,
                "credit" to 100L,
                "growth" to 180L,
                "energy" to 3L,
                "days" to 3L,
            )
            summary = "WorkBuddy 签到成功 · +100 积分 · 连签 3 天 · 成长 +180 积分 · 积分余额 531"
        }
        Platform.OPPO -> {
            rewards = mapOf("signed" to 1L, "points" to 5L, "days" to 12L)
            summary = "OPPO商城 签到成功 · +5 积分 · 累计 12 天 · 积分余额 268"
        }
    }
    return (40 downTo 0).map { daysAgo ->
        if (missed && daysAgo <= 2) {
            RunRecord.failure(at(daysAgo), "网络没接通", FailureKind.NETWORK)
                .copy(platform = platform.id)
        } else {
            RunRecord.fromPlatform(
                at = at(daysAgo),
                platform = platform,
                success = true,
                summary = summary,
                // WorkBuddy 的成长中心有六个子步骤，详情页要按它们的状态显示
                tasks = if (platform == Platform.WORKBUDDY) {
                    mapOf(
                        "checkin" to "finish",
                        "growth" to "finish",
                        "gift" to "finish",
                        "makeup" to "skipped",
                        "redeem" to "finish",
                        "lottery" to "skipped",
                        "buddy" to "finish",
                    )
                } else {
                    emptyMap()
                },
                // 每天的数要有点起伏：全一样的话走势图就是一把梳子，看不出任何信息
                rewards = rewards.mapValues { (_, value) -> value + (daysAgo % 5) },
                // B 币余额：记录页照着小黑盒的 H 币那样画一条余额走势
                balance = when (platform) {
                    Platform.BILIBILI -> 300L + (40 - daysAgo) * 4L
                    Platform.SMZDM -> 1_200L + (40 - daysAgo) * 3L
                    Platform.QIDIAN -> 2_000L + (40 - daysAgo) * 2L
                    Platform.BAIDUPAN -> 1_200L + (40 - daysAgo) * 10L
                    Platform.WORKBUDDY -> 400L + (40 - daysAgo) * 4L
                    Platform.OPPO -> 200L + (40 - daysAgo) * 2L
                    else -> null
                },
            )
        }
    }
}

/** 走查更新弹窗用的假数据：三条改动，用来验证「只显示两条 + 全部 N 条」。 */
private fun previewUpdateInfo() = UpdateInfo(
    tag = "v1.6.2",
    url = UpdateCheck.RELEASES_URL,
    apkSize = 8_820_850,
    changes = listOf(
        NoteItem("优化", "更新提示按「新增 / 修复 / 优化」分条显示本版改动，不再堆成一整段"),
        NoteItem("修复", "首页出现提示条时，「立即执行一次」被悬浮底栏遮挡"),
        NoteItem("优化", "这一条只用来验证超出的「全部 3 条改动」链接"),
    ),
)


/** 走查收件箱用的假公告；只存在于 debug 包，release 不会展示。 */
private fun previewInboxMessages(): List<InboxMessage> {
    val now = System.currentTimeMillis()
    return listOf(
        InboxMessage(
            id = "preview-feedback",
            title = "问题反馈",
            body = "有问题或者建议，欢迎发邮件告诉我。\n\n反馈邮箱：feedback@example.invalid\n\n" +
                "如果是执行、奖励到账这类问题，附上「关于盒签 → 遇到问题 → 生成诊断包」导出的文件，能省掉很多来回。",
            publishedAt = now - 300_000L,
            level = InboxLevel.INFO,
            pinned = true,
            link = "mailto:feedback@example.invalid",
        ),
        InboxMessage(
            id = "preview-release",
            title = "v2.3.11 已更新",
            body = "### 新增\n\n- 新增「什么值得买」平台：网页登录后每天自动签到，详情页显示积分、连签和金币 / 碎银余额，记录页可按天回看\n\n" +
                "### 修复\n\n- 修复天翼云盘续期时遇到临时故障，被误判为「登录过期」的问题\n" +
                "- 修复关闭「全部跑完再推」后，已攒着的签到结果可能留到第二天的问题\n\n" +
                "### 优化\n\n- 汇总推送内容过长时不再悄悄截掉尾部，会明确提示还有多少账号未展示",
            publishedAt = now - 600_000L,
            level = InboxLevel.IMPORTANT,
            pinned = false,
        ),
        InboxMessage(
            id = "preview-disclaimer",
            title = "使用声明与免责声明",
            body = "一、身份\n盒签是非官方客户端，与小黑盒、哔哩哔哩、百度贴吧、网易云音乐、米哈游、鹰角网络、库洛游戏、杉果、微博、中国电信、什么值得买、夸克网盘、vivo 社区、再漫画、起点读书、百度网盘、WorkBuddy（含国内版、国际版）、OPPO 商城均无任何关联、合作或授权。名称与图标仅为说明用途，不代表官方认可。\n\n" +
                "二、用途限制\n仅供个人学习与自用。请勿用于代签、售卖、批量养号等商业行为，也不要以任何形式对外分发修改版或收取费用。\n\n" +
                "三、账号风险\n平台可能对自动化行为做风控。签到奖励异常、账号受限或封禁的风险由使用者自行承担；" +
                "同一设备登录多个账号也可能被平台关联。使用前请自行评估平台协议与当地法规。\n\n" +
                "四、数据与隐私\n登录凭据（手机号、Cookie、设备标识）只加密保存在你自己的设备上，请求直接发往各平台官方接口。" +
                "没有中转服务器、没有统计 SDK，也不读取通讯录、相册与位置。\n\n" +
                "五、奖励说明\n签到奖励由平台服务端决定，可能出现签到成功但奖励未入账的情况，这属于平台侧策略，本工具无法保证。\n\n" +
                "六、责任声明\n因使用本工具产生的任何损失，包括但不限于账号风险、奖励异常、数据异常与第三方损失，均由使用者自行承担。\n\n" +
                "使用本工具即表示你已阅读并接受以上条款。",
            publishedAt = now - 3600_000L,
            level = InboxLevel.IMPORTANT,
            pinned = true,
        ),
    )
}

@Composable
private fun App(
    store: SessionStore,
    appearance: String,
    darkTheme: Boolean,
    resumeTick: Int,
    /** 页面内容的后景：底栏的玻璃珠和弹窗都要折射它，所以提到 App 层统一创建。 */
    pageBackdrop: com.kyant.backdrop.backdrops.LayerBackdrop,
    onAppearanceChange: (String, Offset?) -> Unit,
) {
    val context = LocalContext.current
    // 所有平台的账号合成一份列表；小黑盒的槽位仍然走 SessionStore
    // 设计走查用：`--es preview_platform bilibili` / `tieba` 直接打开平台登录页
    val previewPlatform = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        val raw = activity?.intent?.getStringExtra("preview_platform")
        if (!previewsAllowed || raw == null) null
        else Platform.entries.firstOrNull { it.id == raw && it != Platform.HEYBOX }
    }
    var accounts by remember { mutableStateOf(AccountRegistry.all(context)) }
    // 通知栏「重新登录」：清完凭据后把账号交给首页直接开登录页
    var reloginRequest by remember { mutableStateOf<AccountRef?>(null) }
    // 失败通知的「查看处理」与未执行提醒：同样用一次性请求交给首页消费
    var repairRequestState by remember { mutableStateOf<AccountRef?>(null) }
    var openStatusRequestState by remember { mutableStateOf(false) }
    var openAuditRequestState by remember { mutableStateOf(false) }
    var openReportRequestState by remember { mutableStateOf(false) }
    var addSlot by remember { mutableIntStateOf(0) }
    // 小黑盒添加/重新登录：作为首页上的全屏层显示，不把首页从组合里拆掉，取消返回才能回到原页面
    var addPlatform by remember { mutableStateOf<Platform?>(null) }
    // 小黑盒登录成功后让首页收回今天根页
    var loginResetTick by remember { mutableIntStateOf(0) }
    // 通知上的「重新登录」：清掉失效凭据落到登录页，定时与外观保留；只影响通知指定的账号
    val openLogin = remember(resumeTick) {
        val intent = (context as? ComponentActivity)?.intent
        intent?.getBooleanExtra(MainActivity.EXTRA_OPEN_LOGIN, false) == true &&
            intent.getStringExtra(MainActivity.EXTRA_OPEN_LOGIN_TOKEN) == store.openLoginToken()
    }
    val openLoginRef = remember(resumeTick) {
        AccountRef.parse(
            (context as? ComponentActivity)?.intent?.getStringExtra(Scheduler.EXTRA_ACCOUNT),
        )
    }
    // resumeTick 也进 key：removeExtra 不会触发重组，若只按 openLogin 这个布尔值，
    // 处理完第一条通知后它一直是 true，再点第二条通知 effect 不会重启，账号 B 就被忽略。
    LaunchedEffect(openLogin, resumeTick) {
        if (openLogin) {
            val ref = openLoginRef
            if (ref != null) {
                // 旧通知可能已经过时：账号如果已经重登好，别再把它清掉
                val stillExpired = if (ref.platform == Platform.HEYBOX) {
                    SessionStore(context, ref.slot).sessionExpired()
                } else {
                    com.heybox.checkin.data.PlatformStore(context).expired(ref)
                }
                if (stillExpired) {
                    if (ref.platform == Platform.HEYBOX) {
                        val slotStore = SessionStore(context, ref.slot)
                        slotStore.clearCredentials()
                        slotStore.clearSessionExpired()
                    } else {
                        com.heybox.checkin.data.PlatformStore(context).clearCredentials(ref)
                    }
                    reloginRequest = ref
                    accounts = AccountRegistry.all(context)
                }
            }
            (context as? ComponentActivity)?.intent?.removeExtra(MainActivity.EXTRA_OPEN_LOGIN)
        }
    }
    // 失败通知的「查看处理」：只导航到账号详情，不清凭据
    val openRepair = remember(resumeTick) {
        (context as? ComponentActivity)?.intent
            ?.getBooleanExtra(MainActivity.EXTRA_OPEN_REPAIR, false) == true
    }
    val openRepairRef = remember(resumeTick) {
        AccountRef.parse(
            (context as? ComponentActivity)?.intent?.getStringExtra(Scheduler.EXTRA_ACCOUNT),
        )
    }
    // 未执行提醒：直接落到运行状态页
    val openStatus = remember(resumeTick) {
        (context as? ComponentActivity)?.intent
            ?.getBooleanExtra(MainActivity.EXTRA_OPEN_STATUS, false) == true
    }
    // 奖励对账 / 月报通知：直接落到对应页面
    val openAudit = remember(resumeTick) {
        (context as? ComponentActivity)?.intent
            ?.getBooleanExtra(MainActivity.EXTRA_OPEN_AUDIT, false) == true
    }
    val openReport = remember(resumeTick) {
        (context as? ComponentActivity)?.intent
            ?.getBooleanExtra(MainActivity.EXTRA_OPEN_REPORT, false) == true
    }
    // 这两类通知都只做导航：把请求放进一次性状态，首页消费后置空。
    // 不能只传布尔值——同一个账号的后面一条通知会跟前面完全相等，effect 不会重启。
    LaunchedEffect(openRepair, resumeTick) {
        if (openRepair) {
            repairRequestState = openRepairRef
            (context as? ComponentActivity)?.intent?.removeExtra(MainActivity.EXTRA_OPEN_REPAIR)
        }
    }
    LaunchedEffect(openStatus, resumeTick) {
        if (openStatus) {
            openStatusRequestState = true
            (context as? ComponentActivity)?.intent?.removeExtra(MainActivity.EXTRA_OPEN_STATUS)
        }
    }
    LaunchedEffect(openAudit, resumeTick) {
        if (openAudit) {
            openAuditRequestState = true
            (context as? ComponentActivity)?.intent?.removeExtra(MainActivity.EXTRA_OPEN_AUDIT)
        }
    }
    LaunchedEffect(openReport, resumeTick) {
        if (openReport) {
            openReportRequestState = true
            (context as? ComponentActivity)?.intent?.removeExtra(MainActivity.EXTRA_OPEN_REPORT)
        }
    }
    // 桌面快捷方式：长按图标弹出的三个入口
    val shortcut = remember(resumeTick) {
        (context as? ComponentActivity)?.intent?.getStringExtra(MainActivity.EXTRA_SHORTCUT)
    }
    var shortcutRequest by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(shortcut, resumeTick) {
        if (!shortcut.isNullOrBlank()) {
            // 立即执行：App 已经在前台，起前台服务是安全的
            if (shortcut == "run_all") {
                runCatching { CheckInService.startAll(context) }
            }
            shortcutRequest = shortcut
            (context as? ComponentActivity)?.intent?.removeExtra(MainActivity.EXTRA_SHORTCUT)
        }
    }
    // 设计走查用：debug 包可通过 `am start --ez preview_login true` 直接看登录页，不写任何会话。
    val previewLogin = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_login", false) == true
    }
    val previewCode = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_code", false) == true
    }
    val previewExpired = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_expired", false) == true
    }
    val previewWelcome = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_welcome", false) == true
    }
    // 设计走查用：直接看第一个账号登录后的就绪页；不写任何会话，也不真的执行签到
    val previewReady = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_ready", false) == true
    }
    // 玻璃实验室：并排对比几种玻璃形态，只在 debug 包里能进
    val previewGlass = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_glass", false) == true
    }
    // 就绪页本身是否在显示；previewReady 额外负责绕过首启说明与登录页
    // 首启引导的中间态要跨旋转保存：Activity 重建后若落回 false，
    // 就会跳过就绪页——自动签到没开、权限也没引导，用户以为装完就能用
    var readyActive by rememberSaveable { mutableStateOf(previewReady) }
    // 就绪页要试跑的那个账号：首账号可能是任意平台，不能假定小黑盒槽位 0
    var readyRef by remember { mutableStateOf<AccountRef?>(null) }
    var noticeAccepted by remember { mutableStateOf(store.acceptedNotice() >= NOTICE_VERSION) }
    // 通知权限等用户读完首启说明再问：原来在 onCreate 里就弹，系统弹窗会把说明页盖住，
    // 5 秒的阅读时间在弹窗后面悄悄走掉了。
    LaunchedEffect(noticeAccepted) {
        if (!noticeAccepted) return@LaunchedEffect
        (context as? MainActivity)?.askNotificationPermission()
    }
    // 设计走查用：debug 包带 `--ez preview_home true` 直接看首页，不写会话、不需要登录。
    val previewHome = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_home", false) == true
    }
    // 设计走查用：`--es preview_tab settings` 直接落在设置页，不用点。
    val previewTab = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        if (!previewsAllowed) null
        else activity?.intent?.getStringExtra("preview_tab")
            ?.let { raw -> HomeTab.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } }
    }
    val previewConfig = remember {
        HeyboxConfig(
            session = SessionInfo(heyboxId = "100000001", pkey = "", deviceId = ""),
            device = DeviceInfo(model = "JER-AN10", osVersion = "12"),
        )
    }
    // 设计走查用：让假数据最近三天都失败，检查「连续没签上」提示条
    val previewMissed = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_missed", false) == true
    }
    val previewHistory = remember { previewRunHistory(missed = previewMissed) }
    // 走查用：今天每个账号各自的记录（收益按账号合并，不能按平台共用一份）
    val previewToday = remember { previewTodayByRef() }
    // 设计走查用：直接弹一次更新弹窗，检查改动条目的排版
    val previewUpdate = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_update", false) == true
    }
    // 设计走查用：直接打开收件箱，检查未读、展开与明暗外观
    val previewInbox = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_inbox", false) == true
    }
    // 设计走查用：假装正在执行，检查执行中的界面（进度卡、账号卡联动）
    val previewRunning = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_running", false) == true
    }
    // 设计走查用：循环演示「待执行 → 执行中 → 已完成」，专门看完成动效
    val previewMotion = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_motion", false) == true
    }
    // 设计走查用：所有账号都已完成（看「重跑全部」的长按按钮与全完成首屏）
    val previewAllDone = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_all_done", false) == true
    }
    // 设计走查用：直接打开运行状态页
    val previewStatus = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_status", false) == true
    }
    // 设计走查用：直接打开保活向导；preview_keepalive_rom 可切换成小米 / vivo 等机型文案
    val previewKeepAlive = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_keepalive", false) == true
    }
    val previewKeepAliveRom = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        if (previewsAllowed) activity?.intent?.getStringExtra("preview_keepalive_rom") else null
    }
    // 设计走查用：直接打开奖励对账 / 月报
    val previewAudit = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_audit", false) == true
    }
    val previewReport = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_report", false) == true
    }
    val previewAchievements = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_achievements", false) == true
    }
    val previewAchievementCelebration = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_achievement_celebration", false) == true
    }
    val previewAchievementToast = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_achievement_toast", false) == true
    }
    val previewAnnual = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_annual", false) == true
    }
    // 设计走查用：直接打开全局搜索层；preview_search_query 可带初始关键词
    val previewSearch = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_search", false) == true
    }
    val previewSearchQuery = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        if (previewsAllowed) activity?.intent?.getStringExtra("preview_search_query") else null
    }
    // 设计走查用：直接打开换机迁移页；preview_migration 可指定 home/send/passphrase/scan/preview/result
    val previewMigration = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        if (previewsAllowed) activity?.intent?.getStringExtra("preview_migration") else null
    }
    // 设计走查用：造几个不同平台的假账号，只看界面不写任何会话
    val previewAccounts = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_accounts", false) == true
    }
    if (previewAccounts) {
        accounts = previewAccountEntries()
    }
    // 设计走查用：直接弹一条顶部胶囊提示
    val previewToast = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_toast", false) == true
    }
    val previewCustomRecipe = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_custom_recipe", false) == true
    }
    val previewAgentMode = remember {
        val activity = context as? ComponentActivity
        val previewsAllowed = com.heybox.checkin.BuildConfig.PREVIEW_ENABLED
        previewsAllowed && activity?.intent?.getBooleanExtra("preview_agent_mode", false) == true
    }
    LaunchedEffect(previewToast) {
        if (previewToast) {
            delay(650L)
            ToastCenter.show(context, "成就解锁 · 百日成钢", ToastKind.Achievement, holdMs = 120_000)
        }
    }

    // 假公告只造一次：每次重组都新建列表会让弹窗里的展开状态反复重置
    val previewInboxData = remember(previewInbox) {
        if (previewInbox) previewInboxMessages() else null
    }

    // 全局越界回弹：所有竖向滚动容器拖到尽头都有橡皮筋，不用逐页改
    ProvideBounceOverscroll {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        if (previewGlass) {
            GlassLabScreen()
        } else if (previewCustomRecipe) {
            SpringEnter { CustomRecipeScreen(onBack = {}, onAccountsChanged = {}) }
        } else if (previewAgentMode) {
            SpringEnter { AgentModeScreen(onBack = {}) }
        } else if (previewWelcome || (!noticeAccepted && !previewHome && !previewLogin && !previewCode && !previewExpired && !previewReady && previewPlatform == null && !previewCustomRecipe && !previewAgentMode)) {
            SpringEnter {
                WelcomeScreen(
                    onAccept = {
                        if (!previewWelcome) store.acceptNotice(NOTICE_VERSION)
                        noticeAccepted = true
                    },
                )
            }
        } else if (previewLogin || previewPlatform != null) {
            // 设计走查用的登录页预览；正常添加/重登流程都在首页内部，不再走顶层分支
            if (previewLogin) {
                val loginSlot = addSlot
                val loginStore = remember(loginSlot) { SessionStore(context, loginSlot) }
                SpringEnter {
                    LoginScreen(
                        context = context,
                        store = loginStore,
                        adding = false,
                        onCancel = null,
                        onLoggedIn = { },
                        previewCode = previewCode,
                    )
                }
            } else {
                val platform = previewPlatform ?: Platform.BILIBILI
                SpringEnter {
                    PlatformLoginScreen(
                        platform = platform,
                        onBack = {},
                        onLoggedIn = { _, _, _ -> },
                    )
                }
            }
        } else if (readyActive) {
            // 第一个账号刚登录：把权限、自启动和一次真实签到走完再进首页
            SpringEnter {
            ReadyScreen(
                context = context,
                store = store,
                ref = readyRef ?: accounts.firstOrNull()?.ref ?: AccountRef.heybox(store.slot),
                resumeTick = resumeTick,
                preview = previewReady,
                onDone = { autoSign ->
                    if (!previewReady) {
                        if (autoSign) {
                            store.setScheduled(true)
                        } else {
                            store.setScheduled(false)
                            Scheduler.cancelAll(context)
                        }
                        if (store.pushDigest() || store.pushInbox().isNotEmpty()) {
                            CheckInService.startDigest(context)
                        }
                        store.markOnboardingDone()
                        store.markPermissionHelpSeen()
                    }
                    readyActive = false
                    readyRef = null
                    accounts = AccountRegistry.all(context)
                },
            )
            }
        } else {
            SpringEnter {
                Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        // 打开小黑盒登录层时把首页隐藏但留在组合里：取消返回时页面状态还在
                        .graphicsLayer { alpha = if (addPlatform == Platform.HEYBOX) 0f else 1f },
                ) {
                HomeScreen(
                    context = context,
                    store = store,
                    accounts = accounts,
                    appearance = appearance,
                    darkTheme = darkTheme,
                    resumeTick = resumeTick,
                    pageBackdrop = pageBackdrop,
                    previewHistory = if (previewHome) previewHistory else null,
                    previewToday = if (previewHome) previewToday else null,
                    previewUpdate = if (previewUpdate) previewUpdateInfo() else null,
                    previewInbox = previewInboxData,
                    previewTab = previewTab,
                    previewRunning = previewRunning,
                    previewMotion = previewMotion,
                    previewAllDone = previewAllDone,
                    previewStatus = previewStatus,
                    previewKeepAlive = previewKeepAlive,
                    previewKeepAliveRom = previewKeepAliveRom,
                    previewAudit = previewAudit,
                    previewReport = previewReport,
                    previewAchievements = previewAchievements,
                    previewAchievementCelebration = previewAchievementCelebration,
                    previewAchievementToast = previewAchievementToast,
                    previewAnnual = previewAnnual,
                    previewSearch = previewSearch,
                    previewSearchQuery = previewSearchQuery,
                    previewMigration = previewMigration,
                    openAuditRequest = openAuditRequestState,
                    onOpenAuditConsumed = { openAuditRequestState = false },
                    openReportRequest = openReportRequestState,
                    onOpenReportConsumed = { openReportRequestState = false },
                    onAppearanceChange = onAppearanceChange,
                    onAccountsChanged = {
                        accounts = AccountRegistry.all(context)
                        Widgets.refresh(context)
                        CheckInTileService.requestRefresh(context)
                    },
                    onAddPlatform = { platform ->
                        // 加新账号：小黑盒也要挑一个空槽位，默认 0 会覆盖已有账号的凭据
                        if (platform == Platform.HEYBOX) {
                            val free = AccountRegistry.freeSlot(context, platform)
                            if (free != null) {
                                addSlot = free
                                addPlatform = platform
                            }
                        }
                    },
                    onLoggedInPlatform = { platform, cookies, accountId, displayName ->
                        val firstAccount = !store.onboardingDone() && accounts.isEmpty()
                        val ref = registerPlatformAccount(context, platform, cookies, accountId, displayName)
                        if (firstAccount && ref != null) {
                            if (!AccountRegistry.ranToday(context, ref)) Scheduler.scheduleNext(context, ref)
                            readyRef = ref
                            readyActive = true
                        }
                        accounts = AccountRegistry.all(context)
                        Widgets.refresh(context)
                        CheckInTileService.requestRefresh(context)
                    },
                    reloginRequest = reloginRequest,
                    onReloginRequestConsumed = { reloginRequest = null },
                    repairRequest = repairRequestState,
                    onRepairRequestConsumed = { repairRequestState = null },
                    openStatusRequest = openStatusRequestState,
                    onOpenStatusConsumed = { openStatusRequestState = false },
                    resetToMainTick = loginResetTick,
                    shortcutRequest = shortcutRequest,
                    onShortcutConsumed = { shortcutRequest = null },
                    onReloginAccount = { ref ->
                        // 只清这个账号的凭据，保留定时、备注与其它账号；然后直接进登录页。
                        // 平台账号的重登在 HomeScreen 内部处理，这里只接小黑盒。
                        if (ref.platform == Platform.HEYBOX) {
                            val slotStore = SessionStore(context, ref.slot)
                            slotStore.clearCredentials()
                            slotStore.clearSessionExpired()
                            addSlot = ref.slot
                            addPlatform = Platform.HEYBOX
                        }
                        accounts = AccountRegistry.all(context)
                    },
                    onLogoutAccount = { ref ->
                        if (ref.platform == Platform.HEYBOX) {
                            Scheduler.cancel(context, ref)
                            store.removeAccount(ref.slot)
                        } else {
                            Scheduler.cancel(context, ref)
                            if (ref.platform == Platform.CUSTOM) {
                                com.heybox.checkin.data.CustomStore(context).remove(ref)
                            }
                            com.heybox.checkin.data.PlatformStore(context).remove(ref)
                        }
                        // 删除账号也清掉 WebView 的 Cookie / localStorage，避免旧凭据留在网页里
                        PlatformAuthenticator(context).clearWebCookies()
                        // 删掉账号后「今天还该不该等」变了，让汇总重新判断
                        if (store.pushDigest() || store.pushInbox().isNotEmpty()) {
                            CheckInService.startDigest(context)
                        }
                        accounts = AccountRegistry.all(context)
                        Widgets.refresh(context)
                        CheckInTileService.requestRefresh(context)
                    },
                )
                }
                if (addPlatform == Platform.HEYBOX) {
                    val loginSlot = addSlot
                    // store 必须随槽位稳定重建：LoginFlow 里的 store 会决定凭据写到哪个账号
                    val loginStore = remember(loginSlot) { SessionStore(context, loginSlot) }
                    // 拦住点在不透明区域之外的触摸，别让隐藏的首页被误点
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {},
                            ),
                    )
                    SpringEnter {
                    LoginScreen(
                        context = context,
                        store = loginStore,
                        adding = true,
                        onCancel = { addPlatform = null },
                        onLoggedIn = { newConfig ->
                            // 只有「这台机器第一次登录」才走就绪检查；老用户重新登录不重复拦一次
                            val firstAccount = accounts.isEmpty()
                            val target = store.upsertAccount(loginSlot, newConfig.session.heyboxId)
                            if (target != null) {
                                if (target != loginSlot) {
                                    // 这个号已经在另一个槽位：把刚写进登录槽的凭据搬过去，别留孤儿
                                    SessionStore(context, target).save(newConfig)
                                    SessionStore(context, loginSlot).clearCredentials()
                                }
                                store.setCurrentSlot(target)
                                accounts = AccountRegistry.all(context)
                                Widgets.refresh(context)
                                CheckInTileService.requestRefresh(context)
                                // 重新登录补当天：过期当天 09:00 的闹钟已被排到次日，21:00 才重登的话
                                // 当天没有闹钟、截止检查也过了（当时还是过期态）——不补就静默丢一天。
                                // 窗口内重抽今天的点；窗口已过（catchUp）1–3 分钟后立刻补跑。
                                // 自动签到关着时只有首个账号（就绪页流程）要排，其余别留下无用的下次时间。
                                if ((firstAccount || store.scheduledEnabled()) &&
                                    !SessionStore(context, target).ranToday()
                                ) {
                                    Scheduler.scheduleNext(context, AccountRef.heybox(target))
                                }
                                if (firstAccount && !store.onboardingDone()) {
                                    readyRef = AccountRef.heybox(target)
                                    readyActive = true
                                }
                                // 登录成功：关闭登录层并让首页收回今天根页
                                loginResetTick++
                                addPlatform = null
                            } else {
                                // 槽位在登录途中被别的账号占了：刚写进去的凭据不能留着覆盖它
                                SessionStore(context, loginSlot).clearCredentials()
                                addPlatform = null
                            }
                        },
                        previewCode = previewCode,
                    )
                    }
                }
                }
            }
        }
    }
    }
}
