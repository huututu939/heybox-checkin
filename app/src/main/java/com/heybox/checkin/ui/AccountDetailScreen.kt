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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.graphics.Color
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
import com.heybox.checkin.ui.theme.AppRadius
import com.heybox.checkin.ui.theme.AppType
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
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BackCircleButton(onBack = onBack)
            Spacer(Modifier.weight(1f))
            val relogin = entry.expired || !entry.hasCredentials
            val resumeAction: () -> Unit = { onTogglePause(false) }
            val action: (() -> Unit)? = when {
                running -> null
                relogin -> onRelogin
                entry.paused -> resumeAction
                busy -> null
                else -> onRun
            }
            val actionLabel = when {
                running -> "执行中"
                relogin -> "重新登录"
                entry.paused -> "继续"
                busy -> "稍候"
                else -> "执行"
            }
            val actionSource = remember { MutableInteractionSource() }
            if (relogin || running || busy) {
                Text(
                    actionLabel,
                    style = AppType.button,
                    color = when {
                        busy -> Ink.ink2
                        running || relogin -> Ink.accentText
                        else -> Ink.ink
                    },
                    modifier = Modifier
                        .pressScale(actionSource, pressedScale = 0.94f, enabled = action != null)
                        .then(
                            if (action == null) {
                                Modifier
                            } else {
                                Modifier.clickable(
                                    interactionSource = actionSource,
                                    indication = null,
                                    role = Role.Button,
                                    onClick = action,
                                )
                            },
                        )
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 4.dp, vertical = 13.dp),
                )
            } else {
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .pressScale(actionSource, pressedScale = 0.94f, enabled = action != null)
                        .clip(RoundedCornerShape(percent = 50))
                        .background(if (action != null) Ink.glow else Ink.well)
                        .then(
                            if (action == null) {
                                Modifier
                            } else {
                                Modifier.clickable(
                                    interactionSource = actionSource,
                                    indication = null,
                                    role = Role.Button,
                                    onClick = action,
                                )
                            },
                        )
                        .padding(horizontal = 18.dp, vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(actionLabel, style = AppType.button, color = if (action != null) Ink.onGlow else Ink.ink2)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            "${entry.platform.label} · 今日",
            style = AppType.eyebrow,
            color = Ink.ink2,
            modifier = Modifier.padding(start = 2.dp),
        )
        Spacer(Modifier.height(2.dp))
        Text(
            entry.label,
            style = AppType.detailName,
            color = Ink.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 2.dp),
        )

        if (running) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                MarkSpinner()
                Spacer(Modifier.width(8.dp))
                Text(
                    stage.ifBlank { "正在执行…" },
                    style = AppType.rowSub,
                    color = Ink.accentText,
                )
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = Ink.accentText,
                trackColor = Ink.well,
            )
        }

        Spacer(Modifier.height(16.dp))
        SummaryCard(entry = entry, record = record, onRelogin = onRelogin, workBuddyIntl = workBuddyIntl)
        if (record?.error != null) {
            Spacer(Modifier.height(12.dp))
            FailureCard(
                record = record,
                // 页头已经常驻「重新登录」时，失败卡不再重复同一个动作
                onRelogin = if (entry.expired || !entry.hasCredentials) null else onRelogin,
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
                val store = remember(entry.ref) { com.heybox.checkin.data.CustomStore(context) }
                val account = remember(entry.ref) { store.account(entry.ref) }
                val isScript = account?.kind == com.heybox.checkin.data.CustomKind.SCRIPT
                DetailSection(if (isScript) "自定义脚本" else "自定义配方") {
                    val open = onOpenCustomRecipe
                    InsetList {
                        InsetRow(
                            title = when {
                                account == null -> if (isScript) "本地脚本" else "本地 YAML 配方"
                                isScript -> account.name
                                else -> account.baseUrl
                            },
                            showDivider = false,
                            onClick = open,
                            trailing = if (open != null) {
                                {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            if (isScript) "管理脚本" else "管理配方",
                                            style = AppType.rowSub.copy(fontWeight = FontWeight.SemiBold),
                                            color = Ink.accentText,
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        ChevronIcon(Modifier.size(13.dp), color = Ink.ink2, strokeWidth = 1.8.dp)
                                    }
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        Text(
            "最近七天",
            style = AppType.sectionLabel,
            color = Ink.ink2,
            modifier = Modifier.padding(start = 2.dp, bottom = 8.dp),
        )
        WeekRow(cells)

        Spacer(Modifier.height(18.dp))
        Text(
            "账号",
            style = AppType.sectionLabel,
            color = Ink.ink2,
            modifier = Modifier.padding(start = 2.dp, bottom = 8.dp),
        )
        InsetList {
            InsetRow(
                title = "暂停此账号",
                showDivider = false,
                trailing = {
                    AppSwitch(
                        checked = entry.paused,
                        onCheckedChange = { onTogglePause(it) },
                        contentDescription = "暂停此账号",
                    )
                },
            )
            RowDivider(inset = 18.dp)
            val deleteSource = remember { MutableInteractionSource() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .pressScale(deleteSource, pressedScale = 0.985f)
                    .clickable(interactionSource = deleteSource, role = Role.Button) { askDelete = true }
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("删除账号", style = AppType.rowTitle, color = Ink.error)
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
    onRelogin: (() -> Unit)?,
    onRun: () -> Unit,
    onOpenFaq: (section: String, question: String?) -> Unit,
    onOpenStartupHelp: () -> Unit,
) {
    val kind = FailureKind.from(record.errorKind)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(AppRadius.Panel, raised = true)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "本次未签到",
                style = AppType.sectionLabel,
                color = Ink.error,
                modifier = Modifier.weight(1f),
            )
            Text(kind.label, style = AppType.caption, color = Ink.error)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            record.error ?: "没有留下失败原因",
            style = AppType.note,
            color = Ink.ink,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            failureGuidance(kind),
            style = AppType.caption,
            color = Ink.ink2,
            lineHeight = 18.sp,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (kind) {
                FailureKind.SESSION -> if (onRelogin != null) SmallAction("重新登录", Ink.error, onRelogin)
                FailureKind.CAPTCHA -> SmallAction("查看处理方法", Ink.accentText) {
                    onOpenFaq("checkin", "提示需要人机验证")
                }
                FailureKind.STALLED -> SmallAction("检查后台限制", Ink.accentText, onOpenStartupHelp)
                else -> SmallAction("立即重试", Ink.accentText, onRun)
            }
            SmallAction("常见问题", Ink.ink2) {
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
            .glass(AppRadius.Hero, raised = true)
            .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 16.dp),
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
                    .pressScale(reloginSource, pressedScale = 0.98f)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(Ink.well)
                    .clickable(interactionSource = reloginSource, onClick = onRelogin, role = Role.Button)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(5.dp).clip(CircleShape).background(Ink.tint))
                Spacer(Modifier.width(8.dp))
                Text(
                    "登录态 $daysLeft 天后到期",
                    style = AppType.rowSub,
                    color = Ink.ink,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "重新登录",
                    style = AppType.rowSub.copy(fontWeight = FontWeight.SemiBold),
                    color = Ink.accentText,
                )
            }
            Spacer(Modifier.height(14.dp))
        }
        when (entry.platform) {
            Platform.HEYBOX -> {
                SummaryHero(
                    big = record?.let { "+${it.coinDelta}" } ?: "—",
                    unit = "H币",
                    meta = listOf(
                        record?.let { "余额 ${it.coin}" } ?: "余额 —",
                        record?.let { "经验 ${it.exp}" } ?: "经验 —",
                    ),
                    notes = if (record?.signUnpaid == true) {
                        listOf("签到奖励暂未入账" to Ink.accent)
                    } else {
                        emptyList()
                    },
                )
            }
            Platform.BILIBILI -> {
                val exp = record?.rewards?.get("exp")
                val balance = record?.balance
                SummaryHero(
                    big = if (exp != null) "+$exp" else "—",
                    unit = if (exp != null) "经验" else null,
                    meta = listOf(if (balance != null) "B币余额 $balance" else "B币余额 —"),
                    notes = if (record?.signUnpaid == true) {
                        listOf("经验未入账 · 服务端未记账" to Ink.accent)
                    } else {
                        emptyList()
                    },
                )
            }
            Platform.TIEBA -> {
                val forums = record?.rewards?.get("forums")
                // 大数字已经说明「28 个吧」；副行只留失败/屏蔽这种异常信息，不再复述已签到数
                val tiebaMeta = record?.summary
                    ?.split("·")
                    ?.map { it.trim() }
                    ?.filter { it.isNotBlank() && !it.endsWith("已签到") }
                    .orEmpty()
                SummaryHero(
                    big = forums?.toString() ?: "—",
                    unit = if (forums != null) "个吧" else null,
                    meta = tiebaMeta,
                )
            }
            Platform.NETEASE -> {
                val point = record?.rewards?.get("point")
                val yunbei = record?.rewards?.get("yunbei")
                val yunbeiState = record?.taskStates?.get("yunbei")
                val yunbeiLine = when {
                    yunbei != null -> "云贝 +$yunbei"
                    yunbeiState == "failed" -> "云贝签到失败"
                    yunbeiState == "finish" -> "云贝已领"
                    record?.signed == true -> "云贝未签"
                    else -> "云贝 —"
                }
                val yunbeiFailed = yunbeiState == "failed"
                SummaryHero(
                    big = if (point != null) "+$point" else "—",
                    unit = if (point != null) "成长值" else null,
                    meta = buildList {
                        if (point == null) add(if (record?.signed == true) "今日已签" else "今日未签")
                        if (!yunbeiFailed) add(yunbeiLine)
                    },
                    notes = if (yunbeiFailed) listOf(yunbeiLine to Ink.error) else emptyList(),
                )
            }
            Platform.MIHOYO -> {
                val signed = record?.rewards?.get("signed")
                val roles = record?.rewards?.get("roles")
                // 社区打卡给的米游币：以前采集了却从没显示过
                val points = record?.rewards?.get("bbs_points")
                SummaryHero(
                    big = signed?.toString() ?: "—",
                    unit = if (signed != null) "个角色" else null,
                    meta = buildList {
                        add(if (record?.signed == true) "今日已签" else "今日未签")
                        if (roles != null && roles > (signed ?: 0L)) add("共绑定 $roles 个角色")
                        if (points != null && points > 0L) add("米游币 +$points")
                    },
                )
            }
            Platform.SKLAND -> {
                val signed = record?.rewards?.get("signed")
                val roles = record?.rewards?.get("roles")
                SummaryHero(
                    big = signed?.toString() ?: "—",
                    unit = if (signed != null) "个角色" else null,
                    meta = buildList {
                        add(if (record?.signed == true) "今日已签" else "今日未签")
                        if (roles != null && roles > (signed ?: 0L)) add("共绑定 $roles 个角色")
                    },
                )
            }
            Platform.KURO -> {
                val signed = record?.rewards?.get("signed")
                SummaryHero(
                    big = signed?.toString() ?: "—",
                    unit = if (signed != null) "个游戏" else null,
                    meta = listOf(if (record?.signed == true) "今日已签" else "今日未签"),
                )
            }
            Platform.SONKWO -> {
                val beans = record?.rewards?.get("beans")
                SummaryHero(
                    big = if (beans != null) "+$beans" else "—",
                    unit = if (beans != null) "果豆" else null,
                    meta = listOf(if (record?.signed == true) "今日已签" else "今日未签"),
                )
            }
            Platform.WEIBO -> {
                val topics = record?.rewards?.get("topics")
                val signed = record?.rewards?.get("signed")
                SummaryHero(
                    big = signed?.toString() ?: "—",
                    unit = if (signed != null) "个超话" else null,
                    meta = buildList {
                        add(if (record?.signed == true) "今日已签" else "今日未签")
                        if (topics != null && topics > (signed ?: 0L)) add("关注 $topics 个超话")
                    },
                )
            }
            Platform.CLOUD189 -> {
                val bonus = record?.rewards?.get("bonus")
                val capacity = record?.rewards?.get("capacity")
                SummaryHero(
                    big = if (bonus != null) "+$bonus" else "—",
                    unit = if (bonus != null) "MB" else null,
                    meta = buildList {
                        add(if (record?.signed == true) "今日已签" else "今日未签")
                        if (capacity != null) add("总容量 ${formatCloudCapacity(capacity)}")
                    },
                )
            }
            Platform.SMZDM -> {
                val days = record?.rewards?.get("days")
                val gold = record?.rewards?.get("gold")
                val silver = record?.rewards?.get("silver")
                SummaryHero(
                    big = days?.toString() ?: "—",
                    unit = if (days != null) "天" else null,
                    meta = buildList {
                        add(
                            when {
                                record?.signed != true -> "今日未签"
                                days != null -> "连续签到"
                                else -> "今日已签"
                            },
                        )
                        if (gold != null) {
                            add(
                                buildString {
                                    append("金币余额 $gold")
                                    if (silver != null) append(" · 碎银余额 $silver")
                                },
                            )
                        }
                    },
                )
            }
            Platform.QUARK -> {
                val bonus = record?.rewards?.get("bonus")
                val capacity = record?.rewards?.get("capacity")
                val days = record?.rewards?.get("days")
                SummaryHero(
                    big = if (bonus != null) "+$bonus" else "—",
                    unit = if (bonus != null) "MB" else null,
                    meta = buildList {
                        add(
                            when {
                                record?.signed != true -> "今日未签"
                                days != null -> "连续签到 $days 天"
                                else -> "今日已签"
                            },
                        )
                        if (capacity != null) add("总容量 ${formatCloudCapacity(capacity)}")
                    },
                )
            }
            Platform.VIVO -> {
                val points = record?.rewards?.get("points")
                val days = record?.rewards?.get("days")
                SummaryHero(
                    big = when {
                        points != null -> "+$points"
                        days != null -> days.toString()
                        else -> "—"
                    },
                    unit = when {
                        points != null -> "积分"
                        days != null -> "天"
                        else -> null
                    },
                    meta = buildList {
                        add(
                            when {
                                record?.signed != true -> "今日未签"
                                points != null -> "今日签到积分"
                                days != null -> "连续签到"
                                else -> "今日已签"
                            },
                        )
                        if (days != null && points != null) add("连签 $days 天")
                    },
                )
            }
            Platform.ZAIMANHUA -> {
                val points = record?.rewards?.get("points")
                val days = record?.rewards?.get("days")
                SummaryHero(
                    big = when {
                        points != null -> "+$points"
                        days != null -> days.toString()
                        else -> "—"
                    },
                    unit = when {
                        points != null -> "积分"
                        days != null -> "天"
                        else -> null
                    },
                    meta = buildList {
                        add(
                            when {
                                record?.signed != true -> "今日未签"
                                points != null -> "今日签到积分"
                                days != null -> "连续签到"
                                else -> "今日已签"
                            },
                        )
                        if (days != null && points != null) add("连签 $days 天")
                    },
                )
            }
            Platform.QIDIAN -> {
                val days = record?.rewards?.get("days")
                val week = record?.rewards?.get("week")
                SummaryHero(
                    big = days?.toString() ?: "—",
                    unit = if (days != null) "天" else null,
                    meta = buildList {
                        add(
                            when {
                                record?.signed != true -> "今日未签"
                                days != null -> "连续签到"
                                else -> "今日已签"
                            },
                        )
                        if (week != null) add("本周签到 $week/7 天")
                        record?.balance?.let { add("点币余额 $it") }
                    },
                )
            }
            Platform.BAIDUPAN -> {
                val growth = record?.rewards?.get("growth")
                val days = record?.rewards?.get("days")
                val growthValue = record?.rewards?.get("growth_value")
                val points = record?.rewards?.get("points") ?: record?.balance
                SummaryHero(
                    big = if (growth != null) "+$growth" else "—",
                    unit = if (growth != null) "成长值" else null,
                    meta = buildList {
                        add(
                            when {
                                record?.signed != true -> "今日未签"
                                growth != null -> "今日成长值"
                                else -> "今日已签"
                            },
                        )
                        if (days != null || growthValue != null) {
                            add(
                                listOfNotNull(
                                    days?.let { "连签 $it 天" },
                                    growthValue?.let { "成长值 $it" },
                                ).joinToString(" · "),
                            )
                        }
                        if (points != null) add("积分余额 $points")
                    },
                )
            }
            Platform.WORKBUDDY -> {
                val credit = record?.rewards?.get("credit")
                val growth = record?.rewards?.get("growth")
                val days = record?.rewards?.get("days")
                val monthDays = record?.rewards?.get("month_days")
                val intl = workBuddyIntl || (monthDays != null && growth == null && days == null)
                // 大字是「今天一共拿到多少积分」：签到积分 + 成长中心积分（国际版没有成长中心）。
                val total = (credit ?: 0L) + (growth ?: 0L)
                val shownDays = if (intl) monthDays else days
                SummaryHero(
                    big = if (total > 0L) "+$total" else "—",
                    unit = if (total > 0L) "积分" else null,
                    meta = buildList {
                        add(
                            when {
                                record?.signed != true -> "今日未签"
                                total > 0L -> "今日积分"
                                else -> "今日已签"
                            },
                        )
                        if (growth != null) add("成长中心 +$growth")
                        if (shownDays != null) {
                            add(if (intl) "本月累计 $shownDays 天" else "连签 $shownDays 天")
                        }
                        record?.balance?.let { add("积分余额 $it") }
                    },
                )
            }
            Platform.OPPO -> {
                val points = record?.rewards?.get("points")
                val days = record?.rewards?.get("days")
                SummaryHero(
                    big = if (points != null) "+$points" else "—",
                    unit = if (points != null) "积分" else null,
                    meta = buildList {
                        add(
                            when {
                                record?.signed != true -> "今日未签"
                                points != null -> "今日积分"
                                else -> "今日已签"
                            },
                        )
                        if (days != null) add("累计 $days 天")
                        record?.balance?.let { add("积分余额 $it") }
                    },
                )
            }
            Platform.CUSTOM -> {
                val rewardText = (record?.rewards ?: emptyMap()).entries
                    .sortedBy { it.key }
                    .joinToString(" · ") { "${it.key} +${it.value}" }
                val subtitle = when {
                    record?.signed != true -> "今日未签"
                    rewardText.isNotEmpty() -> rewardText
                    else -> "今日已签"
                }
                SummaryHero(big = "—", meta = listOf(subtitle))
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
                style = AppType.rowSub,
                color = Ink.accentText,
            )
        }
    }
}

/** 摘要卡的 hero 内容：64/500 面板大数字 + 26 单位 + 一行说明 + 附注。 */
@Composable
private fun SummaryHero(
    big: String,
    unit: String? = null,
    meta: List<String> = emptyList(),
    notes: List<Pair<String, Color>> = emptyList(),
) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(
            big,
            style = AppType.panelNumber,
            color = Ink.ink,
            maxLines = 1,
        )
        if (!unit.isNullOrBlank()) {
            Text(
                unit,
                style = AppType.panelUnit,
                color = Ink.ink2,
                modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
            )
        }
    }
    if (meta.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text(
            meta.filter { it.isNotBlank() }.joinToString(" · "),
            style = AppType.rowSub,
            color = Ink.ink2,
        )
    }
    notes.forEach { (text, color) ->
        Spacer(Modifier.height(4.dp))
        Text(text, style = AppType.rowSub, color = color)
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
    Text(
        title,
        style = AppType.sectionLabel,
        color = Ink.ink2,
        modifier = Modifier.padding(start = 2.dp),
    )
    Spacer(Modifier.height(8.dp))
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
            .glass(AppRadius.Panel, raised = true),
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
        TaskRowDivider()
        ShareTaskRow("分享帖子", SHARE_POST, enabledShares, onToggleShare)
        TaskRowDivider()
        ShareTaskRow("分享游戏", SHARE_GAME, enabledShares, onToggleShare)
        TaskRowDivider()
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
            AppSwitch(
                checked = id in enabledShares,
                onCheckedChange = { onToggleShare(id) },
                contentDescription = label,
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
            .glass(AppRadius.Panel, raised = true),
    ) {
        DetailTaskRow(
            label = "观看视频",
            state = null,
            trailing = {
                AppSwitch(
                    checked = options.watch,
                    onCheckedChange = { onToggle("watch", it) },
                    contentDescription = "观看视频",
                )
            },
        )
        TaskRowDivider()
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
                AppSwitch(
                    checked = options.share,
                    onCheckedChange = { onToggle("share", it) },
                    contentDescription = "分享视频",
                )
            },
        )
        TaskRowDivider()
        DetailTaskRow(
            label = "漫画签到",
            state = null,
            trailing = {
                AppSwitch(
                    checked = options.manga,
                    onCheckedChange = { onToggle("manga", it) },
                    contentDescription = "漫画签到",
                )
            },
        )
        TaskRowDivider()
        DetailTaskRow(
            label = "大会员权益",
            state = null,
            trailing = {
                AppSwitch(
                    checked = options.vip,
                    onCheckedChange = { onToggle("vip", it) },
                    contentDescription = "大会员权益",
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
            .glass(AppRadius.Panel, raised = true),
    ) {
        DetailTaskRow(
            label = "关注吧签到",
            state = null,
            note = null,
            trailing = null,
        )
        TaskRowDivider()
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
            .glass(AppRadius.Panel, raised = true),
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
        TaskRowDivider()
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
        TaskRowDivider()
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
                AppSwitch(
                    checked = options.vipSign,
                    onCheckedChange = { onToggle("vip_sign", it) },
                    contentDescription = "黑胶乐签",
                )
            },
        )
        TaskRowDivider()
        DetailTaskRow(
            label = "登录态续期",
            state = null,
            note = "过期自动换一张",
            trailing = {
                AppSwitch(
                    checked = options.autoRenew,
                    onCheckedChange = { onToggle("auto_renew", it) },
                    contentDescription = "登录态续期",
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
            .glass(AppRadius.Panel, raised = true),
    ) {
        // 游戏清单按枚举来：以后加新游戏只改 MihoyoGame 一处
        MihoyoGame.entries.forEachIndexed { index, game ->
            if (index > 0) TaskRowDivider()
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
            .glass(AppRadius.Panel, raised = true),
    ) {
        MihoyoGameRow("明日方舟", "arknights", options, record, onToggle)
        TaskRowDivider()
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
            AppSwitch(
                checked = enabled,
                onCheckedChange = { onToggle(key, it) },
                contentDescription = label,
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
            .glass(AppRadius.Panel, raised = true),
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
                AppSwitch(
                    checked = enabled,
                    onCheckedChange = onToggle,
                    enabled = !busy,
                    contentDescription = "酒馆打卡",
                )
            },
        )
        // 风控验证时重新扫码没用，别把这个入口摆在提示下面误导人
        val rescanSource = remember { MutableInteractionSource() }
        if (enabled && !captcha) {
            Text(
                "重新扫码",
                style = AppType.rowSub.copy(fontWeight = FontWeight.SemiBold),
                color = Ink.accentText,
                modifier = Modifier
                    .padding(start = 18.dp, bottom = 10.dp)
                    .pressScale(rescanSource, pressedScale = 0.92f)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(Ink.tint.copy(alpha = 0.12f))
                    .clickable(interactionSource = rescanSource) { onRescan() }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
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
            .glass(AppRadius.Panel, raised = true),
    ) {
        MihoyoGameRow("鸣潮", "wuthering", options, record, onToggle)
        TaskRowDivider()
        MihoyoGameRow("战双", "pgr", options, record, onToggle)
    }
}

/** 杉果：每天一次任务中心签到。 */
@Composable
private fun SonkwoTaskRows(record: RunRecord?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(AppRadius.Panel, raised = true),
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
            .glass(AppRadius.Panel, raised = true),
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
            .glass(AppRadius.Panel, raised = true),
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
            .glass(AppRadius.Panel, raised = true),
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
            .glass(AppRadius.Panel, raised = true),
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
            .glass(AppRadius.Panel, raised = true),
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
            .glass(AppRadius.Panel, raised = true),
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
            .glass(AppRadius.Panel, raised = true),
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
            .glass(AppRadius.Panel, raised = true),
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
            .glass(AppRadius.Panel, raised = true),
    ) {
        DetailTaskRow(label = "成长值签到", state = state("growth"), note = note("growth"))
        TaskRowDivider()
        DetailTaskRow(label = "每日答题", state = state("answer"), note = note("answer"))
        TaskRowDivider()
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
            .glass(AppRadius.Panel, raised = true),
    ) {
        DetailTaskRow(label = "每日签到", state = state, note = note)
        if (showGrowth) {
            TaskRowDivider()
            DetailTaskRow(
                label = "成长中心",
                state = growthState(record),
                note = if (options.growth) "领已完成任务的奖励" else null,
                trailing = {
                    AppSwitch(
                        checked = options.growth,
                        onCheckedChange = { onToggle("growth", it) },
                        contentDescription = "成长中心",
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
            .heightIn(min = 54.dp)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = AppType.rowTitle, color = Ink.ink)
            if (note != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    note,
                    style = AppType.rowSub,
                    color = Ink.ink2,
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

/** 任务行之间的分隔线：左缩进 18dp，与面板行对齐。 */
@Composable
private fun TaskRowDivider() {
    RowDivider(inset = 18.dp)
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
            Text(state, style = AppType.rowValue, color = Ink.ink2, maxLines = 1)
        }
        else -> Text(state, style = AppType.rowValue, color = Ink.ink2, maxLines = 1)
    }
}

@Composable
private fun TaskStatusMark(kind: TaskMark, state: String) {
    val color = when (kind) {
        TaskMark.DONE -> Ink.success
        TaskMark.FAIL -> Ink.error
        TaskMark.TODO -> Ink.ink2
        TaskMark.SKIP -> Ink.ink2
    }
    Box(
        modifier = Modifier
            .size(20.dp)
            .semantics { contentDescription = state },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(13.dp)) {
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
                TaskMark.TODO -> drawCircle(color = color, radius = w * 0.34f, style = Stroke(width = 1.5.dp.toPx()))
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
    MiniStepper(
        value = "$value",
        canDec = index > 0,
        canInc = index < steps.lastIndex,
        onDec = { onChange(steps[index - 1]) },
        onInc = { onChange(steps[index + 1]) },
        contentDescription = "单次上限 $value",
    )
}
