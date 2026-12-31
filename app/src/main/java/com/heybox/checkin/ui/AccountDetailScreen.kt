package com.heybox.checkin.ui

import androidx.compose.foundation.interaction.MutableInteractionSource

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.heybox.checkin.core.platform.PlatformAuthenticator
import com.heybox.checkin.core.platform.mihoyo.MihoyoGame
import com.heybox.checkin.core.platform.workbuddy.WorkBuddyClient
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.data.PlatformStore
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.failureGuidance
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberSmall
import com.heybox.checkin.ui.theme.NumberStyle
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass
import kotlinx.coroutines.launch

/**
 * 账号详情页：点看板上的某张卡进来。
 *
 * 小黑盒这一页保留原来的内容：到账、余额、每日四件、最近七天。
 * B 站与贴吧各有自己的任务开关——平台之间不共用一套任务清单。
 */
@Composable
internal fun AccountDetailScreen(
    entry: AccountEntry,
    record: RunRecord?,
    options: PlatformOptions,
    cells: List<WeekCell>,
    enabledShares: Set<String>,
    running: Boolean,
    busy: Boolean,
    stage: String,
    onBack: () -> Unit,
    onToggleShare: (String) -> Unit,
    onToggleOption: (String, Boolean) -> Unit,
    onMaxForumsChange: (Int) -> Unit,
    onRun: () -> Unit,
    onRelogin: () -> Unit,
    onTogglePause: (Boolean) -> Unit,
    onDelete: () -> Unit,
    /** 自定义账号：直接打开该配方的管理详情页；其它平台为 null。 */
    onOpenCustomRecipe: (() -> Unit)? = null,
) {
    // 删除是清凭据 + 历史的不可逆操作，必须先确认
    var askDelete by remember { mutableStateOf(false) }
    var showFailureFaq by remember { mutableStateOf(false) }
    var failureFaqQuestion by remember { mutableStateOf<String?>(null) }
    var failureFaqSection by remember { mutableStateOf("checkin") }
    var showStartupHelp by remember { mutableStateOf(false) }
    // 失败卡里点「查看处理」：在详情页内部打开 FAQ，别经过首页二级页的优先级判断
    if (showFailureFaq) {
        FaqScreen(
            onBack = { showFailureFaq = false },
            initialSectionKey = failureFaqSection,
            initialQuestion = failureFaqQuestion,
        )
        return
    }
    BackHandler { onBack() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showBbsQr by remember { mutableStateOf(false) }
    var bbsBusy by remember { mutableStateOf(false) }
    var bbsError by remember { mutableStateOf<String?>(null) }
    var cookieTick by remember { mutableStateOf(0) }
    val cookies = remember(entry.ref, cookieTick) {
        AccountRegistry.cookies(context, entry.ref).orEmpty()
    }
    val workBuddyIntl = entry.platform == Platform.WORKBUDDY &&
        WorkBuddyClient.regionOf(cookies) == WorkBuddyClient.Region.INTL
    val hasStoken = !cookies["stoken"].isNullOrBlank() || !cookies["stoken_v2"].isNullOrBlank()

    // 打开社区打卡：已有 stoken 直接开；没有就先拿 login_ticket 换，换不到再扫码
    val enableBbs: () -> Unit = enable@{
        if (bbsBusy) return@enable
        bbsError = null
        if (hasStoken) {
            onToggleOption("bbs", true)
            return@enable
        }
        bbsBusy = true
        scope.launch {
            try {
                val existing = AccountRegistry.cookies(context, entry.ref).orEmpty()
                val added = runCatching {
                    PlatformAuthenticator(context).exchangeMihoyoStoken(existing)
                }.getOrNull()
                if (!added.isNullOrEmpty()) {
                    PlatformStore(context).saveCookies(entry.ref, existing + added)
                    cookieTick++
                    onToggleOption("bbs", true)
                } else {
                    showBbsQr = true
                }
            } finally {
                bbsBusy = false
            }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) {
                Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
            }
            Spacer(Modifier.weight(1f))
            PlatformIcon(platform = entry.platform, iconSize = 30, description = null)
            Spacer(Modifier.width(6.dp))
            Text(
                entry.platform.label,
                style = NumberTiny,
                color = Ink.muted,
                fontSize = 11.sp,
            )
            Spacer(Modifier.width(10.dp))
            val relogin = entry.expired || !entry.hasCredentials
            val resumeAction: () -> Unit = { onTogglePause(false) }
            val action: (() -> Unit)? = when {
                running -> null
                relogin -> onRelogin
                entry.paused -> resumeAction
                busy -> null
                else -> onRun
            }
            val actionSource = remember { MutableInteractionSource() }
            Text(
                when {
                    running -> "执行中"
                    relogin -> "重新登录"
                    entry.paused -> "继续"
                    busy -> "稍候"
                    else -> "执行"
                },
                style = MaterialTheme.typography.bodySmall,
                color = when {
                    relogin || running -> Ink.onAccent
                    busy -> Ink.muted
                    else -> Ink.onInk
                },
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
                modifier = Modifier
                    .pressScale(actionSource, pressedScale = 0.94f, enabled = action != null)
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        when {
                            relogin || running -> Ink.accent
                            entry.paused -> Ink.ink
                            busy -> Ink.raised
                            else -> Ink.ink
                        },
                    )
                    .then(
                        if (action == null) {
                            Modifier
                        } else {
                            Modifier.clickable(interactionSource = actionSource, onClick = action, role = Role.Button)
                        },
                    )
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }

        Spacer(Modifier.height(10.dp))
        Text(
            entry.label,
            style = MaterialTheme.typography.displayLarge,
            color = Ink.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        if (running) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                MarkSpinner()
                Spacer(Modifier.width(8.dp))
                Text(
                    stage.ifBlank { "正在执行…" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.accent,
                    fontSize = 13.sp,
                )
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = Ink.accent,
                trackColor = Ink.raised,
            )
        }

        Spacer(Modifier.height(16.dp))
        SummaryCard(entry = entry, record = record, onRelogin = onRelogin, workBuddyIntl = workBuddyIntl)
        if (record?.error != null) {
            Spacer(Modifier.height(12.dp))
            FailureCard(
                record = record,
                onRelogin = onRelogin,
                onRun = onRun,
                onOpenFaq = { section, question ->
                    failureFaqSection = section
                    failureFaqQuestion = question
                    showFailureFaq = true
                },
                onOpenStartupHelp = { showStartupHelp = true },
            )
        }

        when (entry.platform) {
            Platform.HEYBOX -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("每日四件") {
                    HeyboxTaskRows(
                        record = record,
                        enabledShares = enabledShares,
                        onToggleShare = onToggleShare,
                    )
                }
            }
            Platform.BILIBILI -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("今日任务") {
                    BilibiliTaskRows(
                        options = options,
                        record = record,
                        onToggle = { key, on -> onToggleOption(key, on) },
                    )
                }
            }
            Platform.TIEBA -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("签到设置") {
                    TiebaTaskRows(
                        options = options,
                        onMaxForumsChange = onMaxForumsChange,
                    )
                }
            }
            Platform.NETEASE -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("今日任务") {
                    NeteaseTaskRows(
                        options = options,
                        record = record,
                        onToggle = onToggleOption,
                    )
                }
            }
            Platform.MIHOYO -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("要签的游戏") {
                    MihoyoTaskRows(
                        options = options,
                        record = record,
                        onToggle = { key, on -> onToggleOption(key, on) },
                    )
                }
                Spacer(Modifier.height(18.dp))
                DetailSection("社区打卡") {
                    MihoyoBbsRow(
                        enabled = options.bbsSign,
                        state = record?.taskStates?.get("bbs"),
                        record = record,
                        hasStoken = hasStoken,
                        busy = bbsBusy,
                        error = bbsError,
                        onToggle = { on ->
                            if (on) enableBbs() else onToggleOption("bbs", false)
                        },
                        onRescan = { showBbsQr = true },
                    )
                }
            }
            Platform.SKLAND -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("要签的游戏") {
                    SklandTaskRows(
                        options = options,
                        record = record,
                        onToggle = { key, on -> onToggleOption(key, on) },
                    )
                }
            }
            Platform.KURO -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("要签的游戏") {
                    KuroTaskRows(
                        options = options,
                        record = record,
                        onToggle = { key, on -> onToggleOption(key, on) },
                    )
                }
            }
            Platform.SONKWO -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("今日任务") {
                    SonkwoTaskRows(record = record)
                }
            }
            Platform.WEIBO -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("今日任务") {
                    WeiboTaskRows(record = record)
                }
            }
            Platform.CLOUD189 -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("今日任务") {
                    Cloud189TaskRows(record = record)
                }
            }
            Platform.SMZDM -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("今日任务") {
                    SmzdmTaskRows(record = record)
                }
            }
            Platform.QUARK -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("今日任务") {
                    QuarkTaskRows(record = record)
                }
            }
            Platform.VIVO -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("今日任务") {
                    VivoTaskRows(record = record)
                }
            }
            Platform.ZAIMANHUA -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("今日任务") {
                    ZaimanhuaTaskRows(record = record)
                }
            }
            Platform.QIDIAN -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("今日任务") {
                    QidianTaskRows(record = record)
                }
            }
            Platform.BAIDUPAN -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("今日任务") {
                    BaiduPanTaskRows(record = record)
                }
            }
            Platform.WORKBUDDY -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("今日任务") {
                    WorkBuddyTaskRows(
                        options = options,
                        record = record,
                        onToggle = onToggleOption,
                        showGrowth = !workBuddyIntl,
                    )
                }
            }
            Platform.OPPO -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("今日任务") {
                    OppoTaskRows(record = record)
                }
            }
            Platform.CUSTOM -> {
                Spacer(Modifier.height(18.dp))
                DetailSection("自定义配方") {
                    val store = remember(entry.ref) { com.heybox.checkin.data.CustomStore(context) }
                    val account = remember(entry.ref) { store.account(entry.ref) }
                    val open = onOpenCustomRecipe
                    val customSource = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (open != null) {
                                    Modifier
                                        .pressScale(customSource, pressedScale = 0.98f)
                                        .clickable(interactionSource = customSource, onClick = open)
                                } else {
                                    Modifier
                                },
                            )
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            account?.baseUrl ?: "本地 YAML 配方",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink.ink,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f),
                        )
                        if (open != null) {
                            Spacer(Modifier.width(8.dp))
                            Text("管理配方", style = MaterialTheme.typography.bodySmall, color = Ink.accent, fontSize = 12.sp)
                            Spacer(Modifier.width(4.dp))
                            Text("›", style = MaterialTheme.typography.titleMedium, color = Ink.muted, fontSize = 18.sp)
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        DetailSection("最近七天") {
            WeekRow(cells)
        }

        Spacer(Modifier.height(18.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .glass(24.dp, raised = false)
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            DetailTaskRow(
                label = "暂停此账号",
                state = null,
                trailing = {
                    Switch(
                        checked = entry.paused,
                        onCheckedChange = { onTogglePause(it) },
                        colors = switchColors(),
                        modifier = Modifier.semantics { contentDescription = "暂停此账号" },
                    )
                },
            )
            val deleteSource = remember { MutableInteractionSource() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .pressScale(deleteSource, pressedScale = 0.975f)
                    .clickable(interactionSource = deleteSource) { askDelete = true },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("删除账号", style = MaterialTheme.typography.bodyMedium, color = Ink.error, fontSize = 14.sp)
            }
        }

        Spacer(Modifier.height(30.dp))
    }

    if (askDelete) {
        GlassDialog(onDismissRequest = { askDelete = false }) {
            DialogTitle("删除「${entry.label}」？")
            Spacer(Modifier.height(8.dp))
            DialogBody("会清掉这个账号的登录态、签到历史和定时，无法恢复。")
            DialogActions(
                primary = "删除",
                onPrimary = {
                    askDelete = false
                    onDelete()
                },
                onSecondary = { askDelete = false },
                danger = true,
            )
        }
    }

    if (showBbsQr) {
        MihoyoStokenDialog(
            onDismiss = { showBbsQr = false },
            onStoken = { stokenCookies, accountId ->
                val expected = PlatformStore(context).accounts()
                    .firstOrNull { it.ref == entry.ref }
                    ?.accountId
                if (!expected.isNullOrBlank() && accountId.isNotBlank() && expected != accountId) {
                    bbsError = "扫的账号和当前账号不一致"
                } else {
                    val existing = AccountRegistry.cookies(context, entry.ref).orEmpty()
                    val merged = existing + stokenCookies.filterKeys {
                        it == "stoken" || it == "stoken_v2" || it == "mid" ||
                            it == "stuid" || it == "account_id" || it == "account_id_v2"
                    }
                    PlatformStore(context).saveCookies(entry.ref, merged)
                    cookieTick++
                    bbsError = null
                    onToggleOption("bbs", true)
                }
                showBbsQr = false
            },
        )
    }

    if (showStartupHelp) {
        StartupHelpDialog(
            onDismiss = { showStartupHelp = false },
            onOpenSettings = {
                showStartupHelp = false
                openStartupSettings(context)
            },
        )
    }
}

/** 统一失败卡：把「为什么失败、下一步做什么」放在详情页最显眼的位置。 */
@Composable
private fun FailureCard(
    record: RunRecord,
    onRelogin: () -> Unit,
    onRun: () -> Unit,
    onOpenFaq: (section: String, question: String?) -> Unit,
    onOpenStartupHelp: () -> Unit,
) {
    val kind = FailureKind.from(record.errorKind)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "本次未签到",
                style = MaterialTheme.typography.titleMedium,
                color = Ink.error,
                modifier = Modifier.weight(1f),
            )
            Text(kind.label, style = MaterialTheme.typography.bodySmall, color = Ink.error, fontSize = 11.5.sp)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            record.error ?: "没有留下失败原因",
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.ink,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(5.dp))
        Text(
            failureGuidance(kind),
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.5.sp,
            lineHeight = 17.sp,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (kind) {
                FailureKind.SESSION -> SmallAction("重新登录", Ink.error, onRelogin)
                FailureKind.CAPTCHA -> SmallAction("查看处理方法", Ink.accent) {
                    onOpenFaq("checkin", "提示需要人机验证")
                }
                FailureKind.STALLED -> SmallAction("检查后台限制", Ink.accent, onOpenStartupHelp)
                else -> SmallAction("立即重试", Ink.accent, onRun)
            }
            SmallAction("常见问题", Ink.muted) {
                onOpenFaq(if (kind == FailureKind.SESSION) "login" else "checkin", null)
            }
        }
    }
}

/** 详情页顶部那张卡：平台自己的口径，不要把小黑盒的 H 币套到别的平台。 */
@Composable
private fun SummaryCard(
    entry: AccountEntry,
    record: RunRecord?,
    onRelogin: () -> Unit,
    workBuddyIntl: Boolean = false,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp)
            .padding(18.dp),
    ) {
        // 凭据快到期：先提醒，别等签到失败才发现登录掉了
        val daysLeft = entry.expiresAt?.let {
            daysUntilExpiry(it, System.currentTimeMillis())
        }
        // 只提醒即将到期；已经过期的由页头按钮与 FailureCard 表达，不再重复挂一条横幅
        if (daysLeft != null && daysLeft in 1..3) {
            val reloginSource = remember { MutableInteractionSource() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .pressScale(reloginSource, pressedScale = 0.975f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Ink.raised)
                    .clickable(interactionSource = reloginSource, onClick = onRelogin, role = Role.Button)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(Ink.accent),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "登录态 $daysLeft 天后到期",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.ink,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "重新登录",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.accent,
                    fontSize = 12.sp,
                )
            }
            Spacer(Modifier.height(14.dp))
        }
        when (entry.platform) {
            Platform.HEYBOX -> {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        record?.let { "H币 +${it.coinDelta}" } ?: "—",
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            record?.let { "余额 ${it.coin}" } ?: "余额 —",
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            record?.let { "经验 ${it.exp}" } ?: "经验 —",
                            style = NumberTiny,
                            color = Ink.muted,
                            fontSize = 11.sp,
                        )
                    }
                }
                if (record?.signUnpaid == true) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(5.dp).clip(CircleShape).background(Ink.accent))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "签到奖励暂未入账",
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.muted,
                            fontSize = 11.5.sp,
                        )
                    }
                }
            }
            Platform.BILIBILI -> {
                val exp = record?.rewards?.get("exp")
                val balance = record?.balance
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (exp != null) "经验 +$exp" else "—",
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (balance != null) "B币余额 $balance" else "B币余额 —",
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                        )
                        // 任务确认完成、经验流水里却没有这笔。
                        // 只说服务端没记这笔，别写成「平台侧限制」：结算慢也会这样，
                        // 写成限制等于替 B 站宣布账号被风控。
                        if (record?.signUnpaid == true) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "经验未入账 · 服务端未记账",
                                style = NumberTiny,
                                color = Ink.accent,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
            Platform.TIEBA -> {
                val forums = record?.rewards?.get("forums")
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (forums != null) "$forums" else "—",
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("个吧", style = NumberSmall, color = Ink.muted, fontSize = 13.sp)
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            record?.summary?.lineSequence()?.firstOrNull() ?: "—",
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Platform.NETEASE -> {
                val point = record?.rewards?.get("point")
                val yunbei = record?.rewards?.get("yunbei")
                val yunbeiState = record?.taskStates?.get("yunbei")
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        when {
                            point != null -> "成长值 +$point"
                            record?.signed == true -> "今天已签"
                            else -> "—"
                        },
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            when {
                                yunbei != null -> "云贝 +$yunbei"
                                yunbeiState == "failed" -> "云贝签到失败"
                                yunbeiState == "finish" -> "云贝已领"
                                record?.signed == true -> "云贝未签"
                                else -> "云贝 —"
                            },
                            style = NumberSmall,
                            color = if (yunbeiState == "failed") Ink.error else Ink.muted,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
            Platform.MIHOYO -> {
                val signed = record?.rewards?.get("signed")
                val roles = record?.rewards?.get("roles")
                // 社区打卡给的米游币：以前采集了却从没显示过
                val points = record?.rewards?.get("bbs_points")
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (signed != null) "$signed 个角色" else "—",
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (record?.signed == true) "今日已签" else "今日未签",
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                        )
                        if (roles != null && roles > (signed ?: 0L)) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "共绑定 $roles 个角色",
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                        if (points != null && points > 0L) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "米游币 +$points",
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
            Platform.SKLAND -> {
                val signed = record?.rewards?.get("signed")
                val roles = record?.rewards?.get("roles")
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (signed != null) "$signed 个角色" else "—",
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (record?.signed == true) "今日已签" else "今日未签",
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                        )
                        if (roles != null && roles > (signed ?: 0L)) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "共绑定 $roles 个角色",
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
            Platform.KURO -> {
                val signed = record?.rewards?.get("signed")
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (signed != null) "$signed 个游戏" else "—",
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (record?.signed == true) "今日已签" else "今日未签",
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
            Platform.SONKWO -> {
                val beans = record?.rewards?.get("beans")
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (beans != null) "+$beans 果豆" else "—",
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (record?.signed == true) "今日已签" else "今日未签",
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
            Platform.WEIBO -> {
                val topics = record?.rewards?.get("topics")
                val signed = record?.rewards?.get("signed")
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (signed != null) "$signed 个超话" else "—",
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (record?.signed == true) "今日已签" else "今日未签",
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                        )
                        if (topics != null && topics > (signed ?: 0L)) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "关注 $topics 个超话",
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
            Platform.CLOUD189 -> {
                val bonus = record?.rewards?.get("bonus")
                val capacity = record?.rewards?.get("capacity")
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (bonus != null) "+$bonus MB" else "—",
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (record?.signed == true) "今日已签" else "今日未签",
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                        )
                        if (capacity != null) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "总容量 ${formatCloudCapacity(capacity)}",
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
            Platform.SMZDM -> {
                val days = record?.rewards?.get("days")
                val gold = record?.rewards?.get("gold")
                val silver = record?.rewards?.get("silver")
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (days != null) "$days 天" else if (record?.signed == true) "已签" else "—",
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            when {
                                record?.signed != true -> "今日未签"
                                days != null -> "连续签到"
                                else -> "今日已签"
                            },
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                        )
                        if (gold != null) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                buildString {
                                    append("金币余额 $gold")
                                    if (silver != null) append(" · 碎银余额 $silver")
                                },
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
            Platform.QUARK -> {
                val bonus = record?.rewards?.get("bonus")
                val capacity = record?.rewards?.get("capacity")
                val days = record?.rewards?.get("days")
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (bonus != null) "+$bonus MB" else "—",
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            when {
                                record?.signed != true -> "今日未签"
                                days != null -> "连续签到 $days 天"
                                else -> "今日已签"
                            },
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                        )
                        if (capacity != null) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "总容量 ${formatCloudCapacity(capacity)}",
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
            Platform.VIVO -> {
                val points = record?.rewards?.get("points")
                val days = record?.rewards?.get("days")
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        when {
                            points != null -> "+$points 积分"
                            days != null -> "$days 天"
                            record?.signed == true -> "已签"
                            else -> "—"
                        },
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            when {
                                record?.signed != true -> "今日未签"
                                points != null -> "今日签到积分"
                                days != null -> "连续签到"
                                else -> "今日已签"
                            },
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                        )
                        if (days != null) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "连签 $days 天",
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
            Platform.ZAIMANHUA -> {
                val points = record?.rewards?.get("points")
                val days = record?.rewards?.get("days")
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        when {
                            points != null -> "+$points 积分"
                            days != null -> "$days 天"
                            record?.signed == true -> "已签"
                            else -> "—"
                        },
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            when {
                                record?.signed != true -> "今日未签"
                                points != null -> "今日签到积分"
                                days != null -> "连续签到"
                                else -> "今日已签"
                            },
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                        )
                        if (days != null) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "连签 $days 天",
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
            Platform.QIDIAN -> {
                val days = record?.rewards?.get("days")
                val week = record?.rewards?.get("week")
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        when {
                            days != null -> "$days 天"
                            record?.signed == true -> "已签"
                            else -> "—"
                        },
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            when {
                                record?.signed != true -> "今日未签"
                                days != null -> "连续签到"
                                else -> "今日已签"
                            },
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                        )
                        if (week != null) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "本周签到 $week/7 天",
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                        record?.balance?.let {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "点币余额 $it",
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
            Platform.BAIDUPAN -> {
                val growth = record?.rewards?.get("growth")
                val days = record?.rewards?.get("days")
                val growthValue = record?.rewards?.get("growth_value")
                val points = record?.rewards?.get("points") ?: record?.balance
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        when {
                            growth != null -> "+$growth"
                            record?.signed == true -> "已签"
                            else -> "—"
                        },
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            when {
                                record?.signed != true -> "今日未签"
                                growth != null -> "今日成长值"
                                else -> "今日已签"
                            },
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                        )
                        if (days != null || growthValue != null) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                listOfNotNull(
                                    days?.let { "连签 $it 天" },
                                    growthValue?.let { "成长值 $it" },
                                ).joinToString(" · "),
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                        if (points != null) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "积分余额 $points",
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
            Platform.WORKBUDDY -> {
                val credit = record?.rewards?.get("credit")
                val growth = record?.rewards?.get("growth")
                val days = record?.rewards?.get("days")
                val monthDays = record?.rewards?.get("month_days")
                val intl = workBuddyIntl || (monthDays != null && growth == null && days == null)
                // 大字是「今天一共拿到多少积分」：签到积分 + 成长中心积分（国际版没有成长中心）。
                val total = (credit ?: 0L) + (growth ?: 0L)
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        when {
                            total > 0L -> "+$total"
                            record?.signed == true -> "已签"
                            else -> "—"
                        },
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            when {
                                record?.signed != true -> "今日未签"
                                total > 0L -> "今日积分"
                                else -> "今日已签"
                            },
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                        )
                        if (growth != null) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "成长中心 +$growth",
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                        val shownDays = if (intl) monthDays else days
                        if (shownDays != null) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                if (intl) "本月累计 $shownDays 天" else "连签 $shownDays 天",
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                        record?.balance?.let {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "积分余额 $it",
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
            Platform.OPPO -> {
                val points = record?.rewards?.get("points")
                val days = record?.rewards?.get("days")
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        when {
                            points != null -> "+$points 积分"
                            record?.signed == true -> "已签"
                            else -> "—"
                        },
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            when {
                                record?.signed != true -> "今日未签"
                                points != null -> "今日积分"
                                else -> "今日已签"
                            },
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                        )
                        if (days != null) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "累计 $days 天",
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                        record?.balance?.let {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "积分余额 $it",
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
            Platform.CUSTOM -> {
                val rewardText = (record?.rewards ?: emptyMap()).entries
                    .sortedBy { it.key }
                    .joinToString(" · ") { "${it.key} +${it.value}" }
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (record?.signed == true) "今日已签" else "—",
                        style = NumberStyle,
                        color = Ink.ink,
                        fontSize = 30.sp,
                    )
                    val subtitle = when {
                        record?.signed != true -> "今日未签"
                        rewardText.isNotEmpty() -> rewardText
                        else -> ""
                    }
                    if (subtitle.isNotEmpty()) {
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                subtitle,
                                style = NumberSmall,
                                color = Ink.muted,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }
            }
        }
        // 天翼云盘、什么值得买的余额快照对账：详情页也标一句，不只藏在记录日历里
        if (record?.signUnpaid == true &&
            entry.platform != Platform.HEYBOX &&
            entry.platform != Platform.BILIBILI
        ) {
            Spacer(Modifier.height(8.dp))
            Text(
                "签到奖励暂未入账 · 平台账本里还没有这笔",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.accent,
                fontSize = 11.5.sp,
            )
        }
    }
}

/** 容量以 MB 存；全程整数运算，不受系统语言的小数点影响。 */
internal fun formatCloudCapacity(mb: Long): String {
    val units = listOf("MB", "GB", "TB")
    var value = mb
    var unit = 0
    // 换到「不足十个下一级单位」为止，再往上小数位就太粗了
    while (value >= 10_240L && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    if (value < 1024L || unit == units.lastIndex) return "$value ${units[unit]}"
    val tenths = value * 10 / 1024
    return "${tenths / 10}.${tenths % 10} ${units[unit + 1]}"
}

/** 详情页的小节标题 + 内容槽。 */
@Composable
internal fun DetailSection(title: String, content: @Composable () -> Unit) {
    Text(title, style = MaterialTheme.typography.labelSmall, color = Ink.muted)
    Spacer(Modifier.height(10.dp))
    content()
}

/** 小黑盒的每日四件：签到 + 三个分享开关。 */
@Composable
private fun HeyboxTaskRows(
    record: RunRecord?,
    enabledShares: Set<String>,
    onToggleShare: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        DetailTaskRow(
            label = "签到",
            state = when {
                record == null -> "—"
                record.signed -> "已完成"
                else -> "待执行"
            },
            trailing = null,
        )
        ShareTaskRow("分享帖子", SHARE_POST, enabledShares, onToggleShare)
        ShareTaskRow("分享游戏", SHARE_GAME, enabledShares, onToggleShare)
        ShareTaskRow("分享游戏评价", SHARE_REVIEW, enabledShares, onToggleShare)
    }
}

@Composable
private fun ShareTaskRow(
    label: String,
    id: String,
    enabledShares: Set<String>,
    onToggleShare: (String) -> Unit,
) {
    DetailTaskRow(
        label = label,
        state = null,
        trailing = {
            Switch(
                checked = id in enabledShares,
                onCheckedChange = { onToggleShare(id) },
                colors = switchColors(),
                modifier = Modifier.semantics { contentDescription = label },
            )
        },
    )
}

/** B 站的任务开关。分享默认关：会发动态。投币已移除（B 站网页端一律要人机验证）。 */
@Composable
private fun BilibiliTaskRows(
    options: PlatformOptions,
    record: RunRecord?,
    onToggle: (String, Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        DetailTaskRow(
            label = "观看视频",
            state = null,
            trailing = {
                Switch(
                    checked = options.watch,
                    onCheckedChange = { onToggle("watch", it) },
                    colors = switchColors(),
                    modifier = Modifier.semantics { contentDescription = "观看视频" },
                )
            },
        )
        val shareState = record?.taskStates?.get("share")
        DetailTaskRow(
            label = "分享视频",
            state = when {
                !options.share -> null
                shareState == "blocked" -> "已暂停"
                shareState == "finish" -> "已完成"
                shareState == "executed" -> "未完成"
                else -> null
            },
            note = if (shareState == "blocked") "B站风控，过几天再试" else "会发动态",
            trailing = {
                Switch(
                    checked = options.share,
                    onCheckedChange = { onToggle("share", it) },
                    colors = switchColors(),
                    modifier = Modifier.semantics { contentDescription = "分享视频" },
                )
            },
        )
        DetailTaskRow(
            label = "漫画签到",
            state = null,
            trailing = {
                Switch(
                    checked = options.manga,
                    onCheckedChange = { onToggle("manga", it) },
                    colors = switchColors(),
                    modifier = Modifier.semantics { contentDescription = "漫画签到" },
                )
            },
        )
        DetailTaskRow(
            label = "大会员权益",
            state = null,
            trailing = {
                Switch(
                    checked = options.vip,
                    onCheckedChange = { onToggle("vip", it) },
                    colors = switchColors(),
                    modifier = Modifier.semantics { contentDescription = "大会员权益" },
                )
            },
        )
    }
}

/** 贴吧：一次签到多少个吧。 */
@Composable
private fun TiebaTaskRows(
    options: PlatformOptions,
    onMaxForumsChange: (Int) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        DetailTaskRow(
            label = "关注吧签到",
            state = null,
            note = "失败不影响其它",
            trailing = null,
        )
        DetailTaskRow(
            label = "单次上限",
            state = null,
            trailing = {
                MaxForumsStepper(value = options.maxForums, onChange = onMaxForumsChange)
            },
        )
    }
}

/** 网易云：成长值和云贝是两个入口，各记一行；下面两个是账号级的开关。 */
@Composable
private fun NeteaseTaskRows(
    options: PlatformOptions,
    record: RunRecord?,
    onToggle: (String, Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        DetailTaskRow(
            label = "每日签到",
            state = when {
                record == null -> "—"
                record.signed -> "已完成"
                else -> "待执行"
            },
            trailing = null,
        )
        val yunbeiState = record?.taskStates?.get("yunbei")
        DetailTaskRow(
            label = "云贝签到",
            state = when (yunbeiState) {
                "finish" -> "已完成"
                "failed" -> "失败"
                else -> if (record?.signed == true) "待执行" else "—"
            },
            trailing = null,
        )
        val vipState = record?.taskStates?.get("vip")
        DetailTaskRow(
            label = "黑胶乐签",
            state = when {
                !options.vipSign -> null
                vipState == "finish" -> "已完成"
                vipState == "executed" -> "未完成"
                vipState == "failed" -> "失败"
                else -> "待执行"
            },
            note = if (options.vipSign) "会员领成长值" else null,
            trailing = {
                Switch(
                    checked = options.vipSign,
                    onCheckedChange = { onToggle("vip_sign", it) },
                    colors = switchColors(),
                    modifier = Modifier.semantics { contentDescription = "黑胶乐签" },
                )
            },
        )
        DetailTaskRow(
            label = "登录态续期",
            state = null,
            note = "过期自动换一张",
            trailing = {
                Switch(
                    checked = options.autoRenew,
                    onCheckedChange = { onToggle("auto_renew", it) },
                    colors = switchColors(),
                    modifier = Modifier.semantics { contentDescription = "登录态续期" },
                )
            },
        )
    }
}

/** 米游社：每款游戏各自开关，签到会覆盖每个游戏下的所有绑定角色。 */
@Composable
private fun MihoyoTaskRows(
    options: PlatformOptions,
    record: RunRecord?,
    onToggle: (String, Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        // 游戏清单按枚举来：以后加新游戏只改 MihoyoGame 一处
        MihoyoGame.entries.forEach { game ->
            MihoyoGameRow(game.label, game.id, options, record, onToggle)
        }
    }
}

/** 森空岛：明日方舟和终末地各自开关。 */
@Composable
private fun SklandTaskRows(
    options: PlatformOptions,
    record: RunRecord?,
    onToggle: (String, Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        MihoyoGameRow("明日方舟", "arknights", options, record, onToggle)
        MihoyoGameRow("终末地", "endfield", options, record, onToggle)
    }
}

@Composable
private fun MihoyoGameRow(
    label: String,
    key: String,
    options: PlatformOptions,
    record: RunRecord?,
    onToggle: (String, Boolean) -> Unit,
) {
    val enabled = key in options.games
    val state = record?.taskStates?.get(key)
    DetailTaskRow(
        label = label,
        state = when {
            !enabled -> null
            state == "finish" -> "已完成"
            state == "already" -> "今日已签"
            state == "failed" -> "失败"
            state == "none" -> "无角色"
            else -> null
        },
        trailing = {
            Switch(
                checked = enabled,
                onCheckedChange = { onToggle(key, it) },
                colors = switchColors(),
                modifier = Modifier.semantics { contentDescription = label },
            )
        },
    )
}

/** 米游社：社区打卡（原神·酒馆），每天领米游币。 */
@Composable
private fun MihoyoBbsRow(
    enabled: Boolean,
    state: String?,
    record: RunRecord?,
    hasStoken: Boolean,
    busy: Boolean,
    error: String?,
    onToggle: (Boolean) -> Unit,
    onRescan: () -> Unit,
) {
    // 米游社的社区打卡被判风控人机验证（1034）时，重新扫码和反复重试都没用：
    // 要用户去官方 App 手动打完卡、过掉弹窗验证，凭据不改也会自己恢复。
    val captcha = state != "finish" &&
        listOfNotNull(record?.error, record?.summary).any { it.contains("人机验证") }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        DetailTaskRow(
            label = "酒馆打卡",
            state = when {
                busy -> "补全凭据中…"
                state == "finish" -> "已完成"
                captcha -> "需验证"
                state == "executed" -> "未完成"
                state == "waiting" -> "待扫码"
                else -> null
            },
            note = when {
                error != null -> error
                !enabled -> "每天领米游币"
                captcha -> "去米游社 App 手动打卡一次"
                record?.error?.contains("社区") == true -> "社区打卡失败"
                !hasStoken -> "缺少社区凭据"
                state == "executed" -> "打卡失败"
                else -> null
            },
            trailing = {
                Switch(
                    checked = enabled,
                    onCheckedChange = onToggle,
                    enabled = !busy,
                    colors = switchColors(),
                    modifier = Modifier.semantics { contentDescription = "酒馆打卡" },
                )
            },
        )
        // 风控验证时重新扫码没用，别把这个入口摆在提示下面误导人
        val rescanSource = remember { MutableInteractionSource() }
        if (enabled && !captcha) {
            Text(
                "重新扫码",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.accent,
                fontSize = 12.sp,
                modifier = Modifier
                    .pressScale(rescanSource, pressedScale = 0.92f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Ink.accent.copy(alpha = 0.12f))
                    .clickable(interactionSource = rescanSource) { onRescan() }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

/** 库街区：鸣潮和战双各自开关，每天各签到一次。 */
@Composable
private fun KuroTaskRows(
    options: PlatformOptions,
    record: RunRecord?,
    onToggle: (String, Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        MihoyoGameRow("鸣潮", "wuthering", options, record, onToggle)
        MihoyoGameRow("战双", "pgr", options, record, onToggle)
    }
}

/** 杉果：每天一次任务中心签到。 */
@Composable
private fun SonkwoTaskRows(record: RunRecord?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        DetailTaskRow(
            label = "每日签到",
            state = when {
                record == null -> "—"
                record.signed -> "已完成"
                else -> "待执行"
            },
            trailing = null,
        )
    }
}

@Composable
private fun WeiboTaskRows(record: RunRecord?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        DetailTaskRow(
            label = "超话签到",
            state = when {
                record == null -> "—"
                record.signed -> "已完成"
                else -> "待执行"
            },
            trailing = null,
        )
    }
}

/** 天翼云盘：每天一次网页端签到，奖励是随机的网盘空间。 */
@Composable
private fun Cloud189TaskRows(record: RunRecord?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        DetailTaskRow(
            label = "每日签到",
            state = when {
                record == null -> "—"
                record.signed -> "已完成"
                else -> "待执行"
            },
            trailing = null,
        )
    }
}

/** 什么值得买：每天一次签到，奖励金币/碎银。 */
@Composable
private fun SmzdmTaskRows(record: RunRecord?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        DetailTaskRow(
            label = "每日签到",
            state = when {
                record == null -> "—"
                record.signed -> "已完成"
                !record.error.isNullOrBlank() -> "失败"
                else -> "待执行"
            },
            note = null,
            trailing = null,
        )
    }
}

/** 夸克网盘：每天一次签到，奖励网盘空间。 */
@Composable
private fun QuarkTaskRows(record: RunRecord?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        DetailTaskRow(
            label = "每日签到",
            state = when {
                record == null -> "—"
                record.signed -> "已完成"
                !record.error.isNullOrBlank() -> "失败"
                else -> "待执行"
            },
            note = null,
            trailing = null,
        )
    }
}

/** vivo 社区：每天一次签到，领积分。 */
@Composable
private fun VivoTaskRows(record: RunRecord?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        DetailTaskRow(
            label = "每日签到",
            state = when {
                record == null -> "—"
                record.signed -> "已完成"
                !record.error.isNullOrBlank() -> "失败"
                else -> "待执行"
            },
            note = null,
            trailing = null,
        )
    }
}

/** 再漫画：每天一次签到，领积分。 */
@Composable
private fun ZaimanhuaTaskRows(record: RunRecord?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        DetailTaskRow(
            label = "每日签到",
            state = when {
                record == null -> "—"
                record.signed -> "已完成"
                !record.error.isNullOrBlank() -> "失败"
                else -> "待执行"
            },
            note = null,
            trailing = null,
        )
    }
}

/** OPPO 商城：每天一次签到，领积分；累计签到到档位时顺带领券。 */
@Composable
private fun OppoTaskRows(record: RunRecord?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        DetailTaskRow(
            label = "每日签到",
            state = when {
                record == null -> "—"
                record.signed -> "已完成"
                !record.error.isNullOrBlank() -> "失败"
                else -> "待执行"
            },
            note = null,
            trailing = null,
        )
    }
}

/** 起点读书：每日签到 + 本周进度、连签天数。 */
@Composable
private fun QidianTaskRows(record: RunRecord?) {
    val note = if (record?.signed == true) {
        listOfNotNull(
            record.rewards["week"]?.let { "本周签到 $it/7 天" },
            record.rewards["days"]?.let { "连签 $it 天" },
        ).joinToString(" · ").takeIf { it.isNotBlank() }
    } else {
        null
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        DetailTaskRow(
            label = "每日签到",
            state = when {
                record == null -> "—"
                record.signed -> "已完成"
                !record.error.isNullOrBlank() -> "失败"
                else -> "待执行"
            },
            note = note,
            trailing = null,
        )
    }
}

/** 百度网盘：成长值签到、每日答题、PC 积分签到。 */
@Composable
private fun BaiduPanTaskRows(record: RunRecord?) {
    fun state(key: String): String = when (record?.taskStates?.get(key)) {
        "finish" -> "已完成"
        "skipped" -> "未开放"
        "failed" -> "失败"
        else -> when {
            record == null -> "—"
            // 老记录没有 taskStates：整次成功就按已完成显示，别写成「待执行」
            record.taskStates.isEmpty() && record.signed -> "已完成"
            else -> "待执行"
        }
    }
    fun note(key: String): String? = when {
        record?.taskStates?.get(key) == "skipped" -> "需要超级会员"
        else -> null
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        DetailTaskRow(label = "成长值签到", state = state("growth"), note = note("growth"))
        DetailTaskRow(label = "每日答题", state = state("answer"), note = note("answer"))
        DetailTaskRow(label = "积分签到", state = state("points"), note = note("points"))
    }
}

/** WorkBuddy：每日签到；国内版另有成长中心领奖（国际版没有）。 */
@Composable
private fun WorkBuddyTaskRows(
    options: PlatformOptions,
    record: RunRecord?,
    onToggle: (String, Boolean) -> Unit,
    showGrowth: Boolean = true,
) {
    val taskState = record?.taskStates?.get("checkin")
    val state = when (taskState) {
        "finish" -> "已完成"
        "skipped" -> "未开放"
        "failed" -> "失败"
        else -> when {
            record == null -> "—"
            record.taskStates.isEmpty() && record.signed -> "已完成"
            else -> "待执行"
        }
    }
    val note = when {
        taskState == "skipped" && record.summary.orEmpty().contains("企业") -> "企业账号不支持个人签到"
        taskState == "skipped" -> "当前没有签到活动"
        else -> null
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        DetailTaskRow(label = "每日签到", state = state, note = note)
        if (showGrowth) {
            DetailTaskRow(
                label = "成长中心",
                state = growthState(record),
                note = if (options.growth) "领已完成任务的奖励" else null,
                trailing = {
                    Switch(
                        checked = options.growth,
                        onCheckedChange = { onToggle("growth", it) },
                        colors = switchColors(),
                        modifier = Modifier.semantics { contentDescription = "成长中心" },
                    )
                },
            )
        }
    }
}

/**
 * 成长中心这一行的状态。
 *
 * 成长中心有六个子步骤（任务、礼包、活动、补登、兑换、盲盒/Buddy），
 * 任何一个领到了都算这一行有收获。
 *
 * 子步骤状态缺失时（比如旧记录没存下来）看积分：领到过就说明做成了。
 */
private fun growthState(record: RunRecord?): String? {
    if (record == null) return "—"
    val states = record.taskStates
        .filterKeys { it != "checkin" }
        .values
        .toList()
    if (states.isNotEmpty()) {
        return when {
            states.any { it == "finish" } -> "已完成"
            states.any { it == "failed" } -> "失败"
            else -> "无可领"
        }
    }
    return if ((record.rewards["growth"] ?: 0L) > 0L) "已完成" else "待执行"
}

/** 详情页里的一行任务：左标题右开关。 */
@Composable
private fun DetailTaskRow(
    label: String,
    state: String?,
    note: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = Ink.ink, fontSize = 14.sp)
            if (note != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    note,
                    style = NumberTiny,
                    color = Ink.muted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (state != null) {
            DetailTaskStatus(state)
            if (trailing != null) Spacer(Modifier.width(10.dp))
        }
        trailing?.invoke()
    }
}

private enum class TaskMark { DONE, TODO, FAIL, SKIP }

/** 任务行右侧的状态：常见状态用图标 + 颜色表达，读屏仍能听到中文状态。 */
@Composable
private fun DetailTaskStatus(state: String) {
    when (state) {
        "已完成", "今日已签" -> TaskStatusMark(TaskMark.DONE, state)
        "待执行" -> TaskStatusMark(TaskMark.TODO, state)
        "失败" -> TaskStatusMark(TaskMark.FAIL, state)
        "未开放", "无角色" -> Row(verticalAlignment = Alignment.CenterVertically) {
            TaskStatusMark(TaskMark.SKIP, state)
            Spacer(Modifier.width(5.dp))
            Text(state, style = NumberTiny, color = Ink.muted, fontSize = 11.sp, maxLines = 1)
        }
        else -> Text(state, style = NumberTiny, color = Ink.muted, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
private fun TaskStatusMark(kind: TaskMark, state: String) {
    val color = when (kind) {
        TaskMark.DONE -> Ink.success
        TaskMark.FAIL -> Ink.error
        else -> Ink.muted
    }
    val bg = when (kind) {
        TaskMark.DONE -> Ink.success.copy(alpha = 0.14f)
        TaskMark.FAIL -> Ink.error.copy(alpha = 0.14f)
        else -> Ink.raised
    }
    Box(
        modifier = Modifier
            .size(20.dp)
            .clip(CircleShape)
            .background(bg)
            .semantics { contentDescription = state },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(12.dp)) {
            val w = size.width
            val h = size.height
            val stroke = 1.6.dp.toPx()
            when (kind) {
                TaskMark.DONE -> {
                    drawLine(color, Offset(w * 0.18f, h * 0.53f), Offset(w * 0.42f, h * 0.77f), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(color, Offset(w * 0.42f, h * 0.77f), Offset(w * 0.84f, h * 0.25f), strokeWidth = stroke, cap = StrokeCap.Round)
                }
                TaskMark.FAIL -> {
                    drawLine(color, Offset(w * 0.22f, h * 0.22f), Offset(w * 0.78f, h * 0.78f), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(color, Offset(w * 0.78f, h * 0.22f), Offset(w * 0.22f, h * 0.78f), strokeWidth = stroke, cap = StrokeCap.Round)
                }
                TaskMark.TODO -> drawCircle(color = color, radius = w * 0.32f, style = Stroke(width = 1.5.dp.toPx()))
                TaskMark.SKIP -> drawLine(color, Offset(w * 0.18f, h * 0.5f), Offset(w * 0.82f, h * 0.5f), strokeWidth = stroke, cap = StrokeCap.Round)
            }
        }
    }
}

/** 单次签多少个吧：贴在详情里的固定档位，从 30 兜底。 */
internal val MaxForumSteps = listOf(10, 30, 50, 100)

internal fun maxForumStepIndex(value: Int): Int {
    val index = MaxForumSteps.indexOf(value)
    return if (index >= 0) index else MaxForumSteps.indexOf(30)
}

/** 单次签多少个吧。 */
@Composable
private fun MaxForumsStepper(value: Int, onChange: (Int) -> Unit) {
    val steps = MaxForumSteps
    val index = maxForumStepIndex(value)
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Ink.raised.copy(alpha = 0.7f))
            .padding(horizontal = 2.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val decSource = remember { MutableInteractionSource() }
        Box(
            modifier = Modifier
                .size(48.dp)
                .pressScale(decSource, pressedScale = 0.88f, enabled = index > 0)
                .clip(CircleShape)
                .clickable(
                    interactionSource = decSource,
                    enabled = index > 0,
                    role = Role.Button,
                ) { onChange(steps[index - 1]) },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "−",
                style = MaterialTheme.typography.bodyMedium,
                color = if (index == 0) Ink.muted else Ink.ink,
                fontSize = 15.sp,
            )
        }
        SpringStepValue(
            value = "$value",
            style = NumberSmall,
            color = Ink.ink,
            fontSize = 13.sp,
            modifier = Modifier
                .widthIn(min = 28.dp)
                .heightIn(min = 20.dp),
        )
        val incSource = remember { MutableInteractionSource() }
        Box(
            modifier = Modifier
                .size(48.dp)
                .pressScale(incSource, pressedScale = 0.88f, enabled = index < steps.lastIndex)
                .clip(CircleShape)
                .clickable(
                    interactionSource = incSource,
                    enabled = index < steps.lastIndex,
                    role = Role.Button,
                ) { onChange(steps[index + 1]) },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "＋",
                style = MaterialTheme.typography.bodyMedium,
                color = if (index == steps.lastIndex) Ink.muted else Ink.ink,
                fontSize = 15.sp,
            )
        }
    }
}
