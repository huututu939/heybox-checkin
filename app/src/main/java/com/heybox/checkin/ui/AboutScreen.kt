package com.heybox.checkin.ui

import androidx.compose.foundation.interaction.MutableInteractionSource

import android.content.Context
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import com.heybox.checkin.BuildConfig
import com.heybox.checkin.R
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.DiagnosisBundle
import com.heybox.checkin.data.Diagnostics
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.UpdateCheck
import com.heybox.checkin.data.UpdateInfo
import com.heybox.checkin.data.sanitizeFeedbackEmail
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.glass
import com.heybox.checkin.ui.theme.NumberSmall
import com.heybox.checkin.ui.theme.NumberTiny
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val URL_DAILY = "https://github.com/Cansiny0320/heybox-daily"
private const val URL_CORE = "https://github.com/XiaHouSheng/heybox-core"
private const val URL_CHECKIN = "https://github.com/Sitoi/dailycheckin"
private const val URL_GENSHIN = "https://github.com/seriaati/genshin.py"
private const val URL_SKLAND = "https://github.com/GuGuMur/nonebot-plugin-skland-arksign"
private const val URL_BROWSER_CHECKIN = "https://github.com/NameHitherto/browser-checkin"
private const val URL_CLOUD189_SDK = "https://github.com/wes-lin/cloud189-sdk"
private const val URL_SMZDM_SCRIPT = "https://github.com/hex-ci/smzdm_script"
private const val URL_MAGPIE = "https://github.com/nircikt/magpie-kbot"
private const val URL_ZAIMANHUA = "https://github.com/WeMingT/zaimanhua-auto-chick-in"
private const val URL_WORKBUDDY_DAILY = "https://github.com/L0NE-6/WorkBuddy-Daily"
private const val URL_WORKBUDDY_SIGNIN = "https://github.com/88lin/workbuddy-auto-signin"
private const val URL_WORKBUDDY_INTL = "https://github.com/HMuSeaB/wbmux"
private const val URL_MIHOYO_BBS = "https://github.com/Womsxd/MihoyoBBSTools"
private const val URL_MIYOQIAN = "https://github.com/Marchen-orz/MiyoQian"
private const val URL_REPO_GITHUB = "https://github.com/huututu939/heybox-checkin"
private const val URL_REPO_GITEE = "https://gitee.com/hututu00/heybox-checkin"

/**
 * 「关于」页：只放三件事——这是什么、参考了谁、别拿它干什么。
 * 视觉与首页同一套色板，不引入新的组件风格。
 */
@Composable
fun AboutScreen(
    onBack: () -> Unit,
    resumeTick: Int = 0,
    feedbackEmail: String? = null,
    feedbackSyncing: Boolean = false,
    onRefreshFeedback: () -> Unit = {},
) {
    // 这几层的状态都必须在任何提前 return 之前声明：从许可页返回时要能回到参考项目页，
    // 声明在后面的话提前 return 期间状态会被销毁、回来直接落到关于首页。
    var showLicenses by remember { mutableStateOf(false) }
    var showReferences by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    if (showLicenses) {
        LicensesScreen(onBack = { showLicenses = false })
        return
    }
    if (showReferences) {
        ReferencesScreen(
            onBack = { showReferences = false },
            onOpenLicenses = { showLicenses = true },
        )
        return
    }
    if (showLog) {
        LogScreen(onBack = { showLog = false })
        return
    }
    // 关于页是首页里的条件分支，不注册返回回调的话系统返回会直接 finish Activity。
    BackHandler { onBack() }

    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    var bundling by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(
            onClick = onBack,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
        ) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }

        Spacer(Modifier.height(12.dp))
        Text(
            "关于",
            style = MaterialTheme.typography.displayLarge,
            color = Ink.ink,
        )
        Spacer(Modifier.height(2.dp))
        Text(
                "盒签 · 多平台自动签到",
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.muted,
        )

        Spacer(Modifier.height(20.dp))
        AboutCard(title = "版本") {
            Text(
                "v${BuildConfig.VERSION_NAME}（build ${BuildConfig.VERSION_CODE}）",
                style = NumberSmall,
                color = Ink.ink,
            )
            Spacer(Modifier.height(4.dp))
            // 这里原来还有一段技术说明（协议层直调、不跑 Docker、设备指纹…），
            // 是给维护者看的，不是版本信息。版本卡只留版本号与更新检查。
            UpdateRow(resumeTick)
        }

        Spacer(Modifier.height(14.dp))
        SupportCard()

        Spacer(Modifier.height(14.dp))
        Card {
            ChevronRow(
                text = "参考项目",
                note = "15 个开源项目",
                onClick = { showReferences = true },
            )
        }

        Spacer(Modifier.height(14.dp))
        AboutCard(title = "免责声明") {
            Disclaimer("盒签直连各平台官方接口，没有中转服务器，也不采集数据。")
            Disclaimer("本工具为非官方客户端，与小黑盒、哔哩哔哩、百度贴吧、网易云音乐、米哈游、鹰角网络、库洛游戏、杉果、微博、中国电信、什么值得买、夸克网盘、vivo 社区、再漫画、起点读书、百度网盘、WorkBuddy（含国内版、国际版）、OPPO 商城均无任何关联或授权。")
            Disclaimer("仅供个人学习，请勿用于代签、售卖等商业行为。")
            Disclaimer("因使用本工具产生的账号风险或数据异常，由使用者自行承担。")
        }

        Spacer(Modifier.height(14.dp))
        AboutCard(title = "遇到问题") {
            // 常见问题入口只在「设置 → 更多」保留一处，这里只做诊断与反馈
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolButton(
                    text = if (bundling) "正在生成…" else "生成诊断包",
                    enabled = !bundling,
                    modifier = Modifier.weight(1f),
                ) {
                    if (!bundling) {
                        bundling = true
                        scope.launch {
                            val result = runCatching { DiagnosisBundle.create(context) }
                            bundling = false
                            result
                                .onSuccess { shareDiagnosisBundle(context, it) }
                                .onFailure {
                                    ToastCenter.show(
                                        context,
                                        "生成失败：${describe(it)}",
                                        ToastKind.Error,
                                    )
                                }
                        }
                    }
                }
                ToolButton(
                    text = if (copied) "已复制" else "复制诊断信息",
                    modifier = Modifier.weight(1f),
                ) {
                    copyToClipboard(context, AppLog.redact(Diagnostics.report(context)))
                    copied = true
                    ToastCenter.show(context, "诊断信息已复制", ToastKind.Ok)
                }
                ToolButton(text = "抓取日志", modifier = Modifier.weight(1f)) { showLog = true }
            }
            Spacer(Modifier.height(4.dp))
            val email = sanitizeFeedbackEmail(feedbackEmail)
            if (email != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val mailSource = remember { MutableInteractionSource() }
                    Text(
                        "写封反馈 →",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.accent,
                        fontSize = 12.5.sp,
                        modifier = Modifier
                            .pressScale(mailSource, pressedScale = 0.94f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(interactionSource = mailSource) { writeFeedbackEmail(context, email) }
                            .padding(vertical = 6.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    val copySource = remember { MutableInteractionSource() }
                    Text(
                        email,
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.muted,
                        fontSize = 10.5.sp,
                        modifier = Modifier
                            .pressScale(copySource, pressedScale = 0.94f)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(interactionSource = copySource) {
                                copyToClipboard(context, email)
                                ToastCenter.show(context, "邮箱地址已复制", ToastKind.Ok)
                            }
                            .padding(vertical = 6.dp),
                    )
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (feedbackSyncing) "正在同步反馈邮箱…" else "反馈邮箱尚未同步",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.muted,
                        fontSize = 11.5.sp,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onRefreshFeedback,
                        enabled = !feedbackSyncing,
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) {
                        Text(
                            if (feedbackSyncing) "同步中…" else "立即同步",
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.accent,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(30.dp))
        Text(
            "By 胡图图",
            style = MaterialTheme.typography.headlineSmall,
            color = Ink.ink,
            fontSize = 24.sp,
        )
        Spacer(Modifier.height(40.dp))
    }
}

@Composable
private fun LicensesScreen(onBack: () -> Unit) {
    BackHandler { onBack() }
    val context = LocalContext.current
    val text = remember {
        runCatching {
            context.resources.openRawResource(R.raw.third_party_notices)
                .bufferedReader()
                .use { it.readText() }
        }.getOrDefault("许可文本读取失败")
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Ink.canvas)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(
            onClick = onBack,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
        ) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }
        Spacer(Modifier.height(12.dp))
        Text("开源许可", style = MaterialTheme.typography.displayLarge, color = Ink.ink, fontSize = 34.sp)
        Spacer(Modifier.height(14.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.sp,
        )
        Spacer(Modifier.height(40.dp))
    }
}

/**
 * 参考项目二级页：所有参考项目的入口和「分别参考了什么」都收在这里，
 * 关于页只留一行入口，不再占一整屏。
 */
@Composable
private fun ReferencesScreen(onBack: () -> Unit, onOpenLicenses: () -> Unit) {
    BackHandler { onBack() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(
            onClick = onBack,
            contentPadding = PaddingValues(0.dp),
        ) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }

        Spacer(Modifier.height(12.dp))
        Text("参考项目", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
        Spacer(Modifier.height(2.dp))
        Text(
            "这些项目让盒签少走了很多弯路，均以 MIT License 授权。",
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.muted,
        )

        Spacer(Modifier.height(20.dp))
        Card {
            ReferenceRepo("heybox-daily", "github.com/Cansiny0320/heybox-daily", URL_DAILY)
            RepoDivider()
            ReferenceRepo("heybox-core", "github.com/XiaHouSheng/heybox-core", URL_CORE)
            RepoDivider()
            ReferenceRepo("dailycheckin", "github.com/Sitoi/dailycheckin", URL_CHECKIN)
            RepoDivider()
            ReferenceRepo("genshin.py", "github.com/seriaati/genshin.py", URL_GENSHIN)
            RepoDivider()
            ReferenceRepo(
                "nonebot-plugin-skland-arksign",
                "github.com/GuGuMur/nonebot-plugin-skland-arksign",
                URL_SKLAND,
            )
            RepoDivider()
            ReferenceRepo("browser-checkin", "github.com/NameHitherto/browser-checkin", URL_BROWSER_CHECKIN)
            RepoDivider()
            ReferenceRepo("MihoyoBBSTools", "github.com/Womsxd/MihoyoBBSTools", URL_MIHOYO_BBS)
            RepoDivider()
            ReferenceRepo("MiyoQian", "github.com/Marchen-orz/MiyoQian", URL_MIYOQIAN)
            RepoDivider()
            ReferenceRepo("cloud189-sdk", "github.com/wes-lin/cloud189-sdk", URL_CLOUD189_SDK)
            RepoDivider()
            ReferenceRepo("smzdm_script", "github.com/hex-ci/smzdm_script", URL_SMZDM_SCRIPT)
            RepoDivider()
            ReferenceRepo("magpie-kbot", "github.com/nircikt/magpie-kbot", URL_MAGPIE)
            RepoDivider()
            ReferenceRepo("zaimanhua-auto-chick-in", "github.com/WeMingT/zaimanhua-auto-chick-in", URL_ZAIMANHUA)
            RepoDivider()
            ReferenceRepo("WorkBuddy-Daily", "github.com/L0NE-6/WorkBuddy-Daily", URL_WORKBUDDY_DAILY)
            RepoDivider()
            ReferenceRepo("workbuddy-auto-signin", "github.com/88lin/workbuddy-auto-signin", URL_WORKBUDDY_SIGNIN)
            RepoDivider()
            ReferenceRepo("wbmux", "github.com/HMuSeaB/wbmux", URL_WORKBUDDY_INTL)
        }

        Spacer(Modifier.height(14.dp))
        AboutCard(title = "分别参考了什么") {
            ReferenceBullet("小黑盒", "签到 / 分享流程、请求签名与设备指纹实现，移植自 heybox-daily 与 heybox-core。")
            ReferenceBullet("贴吧、网易云", "登录态判定与签到流程参考 dailycheckin。")
            ReferenceBullet(
                "米游社",
                "DS 签名与 luna 签到接口参考 genshin.py；社区打卡的 BBS 接口与 DS 参考 MihoyoBBSTools 与 MiyoQian。",
            )
            ReferenceBullet("森空岛、库街区", "cred / sign 流程与鸣潮活动签到分别参考后两个项目。")
            ReferenceBullet("杉果", "按官网任务中心的公开请求实现。")
            ReferenceBullet("微博", "超话列表与签到按网页端公开请求实现。")
            ReferenceBullet("天翼云盘", "扫码登录、换会话与续期移植自 cloud189-sdk；签到与容量按网页端公开请求实现。")
            ReferenceBullet("什么值得买", "App 签到签名、sk 与设备标识生成移植自 smzdm_script；签到按 App 公开接口实现。")
            ReferenceBullet("夸克网盘", "扫码登录与凭据计算移植自 magpie-kbot；签到与容量按网页端公开请求实现。")
            ReferenceBullet("再漫画", "网页登录后的 Bearer token、任务列表与签到积分领取参考 zaimanhua-auto-chick-in；签到按公开接口实现。")
            ReferenceBullet("起点读书", "App 签到签名与福利中心接口按公开的 qdapi 协议整理实现；凭据从起点 App 抓包获取。")
            ReferenceBullet("百度网盘", "成长值签到与每日答题参考 dailycheckin 的 baiduwp 模块；PC 积分签到按客户端公开请求实现。")
            ReferenceBullet("WorkBuddy", "插件授权登录、签到状态、成长中心领奖与错误码处理参考 WorkBuddy-Daily 与 workbuddy-auto-signin；国际版签到协议与业务码参考 wbmux；只领取服务端已判定完成的奖励，不伪造使用事件。")
            ReferenceBullet("OPPO商城", "登录、活动发现与签到按商城官网公开请求实现；活动 id 每次从活动页动态解析。")
        }

        Spacer(Modifier.height(14.dp))
        Card {
            LinkAction("查看完整开源许可 →", onOpenLicenses)
        }

        Spacer(Modifier.height(40.dp))
    }
}

@Composable
private fun RepoDivider() {
    HorizontalDivider(color = Ink.line, thickness = 1.dp)
}

@Composable
private fun ReferenceRepo(name: String, url: String, link: String) {
    val context = LocalContext.current
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.975f)
            .clickable(interactionSource = source) { openUrl(context, link) }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                name,
                style = MaterialTheme.typography.bodyLarge,
                color = Ink.ink,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
            )
            Spacer(Modifier.height(2.dp))
            Text(url, style = NumberTiny, color = Ink.accent)
        }
        Text("›", style = MaterialTheme.typography.titleMedium, color = Ink.muted)
    }
}

@Composable
private fun ReferenceBullet(label: String, text: String) {
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = Ink.ink, fontWeight = FontWeight.SemiBold)) { append(label) }
            append("：")
            append(text)
        },
        style = MaterialTheme.typography.bodySmall,
        color = Ink.muted,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        modifier = Modifier.padding(vertical = 5.dp),
    )
}

/** 「支持仓库」卡片：一个 Star 徽标、一句说明、两个入口。 */
@Composable
private fun SupportCard() {
    val context = LocalContext.current
    AboutCard(title = "支持仓库") {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Ink.accent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                StarGlyph(22.dp, Ink.accent)
            }
            Spacer(Modifier.width(14.dp))
            Column {
                Text(
                    "给盒签点个 Star",
                    style = MaterialTheme.typography.titleMedium,
                    color = Ink.ink,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.5.sp,
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StarPill("GitHub 点 Star", primary = true) { openUrl(context, URL_REPO_GITHUB) }
                    StarPill("Gitee 镜像", primary = false) { openUrl(context, URL_REPO_GITEE) }
                }
            }
        }
    }
}

@Composable
private fun StarPill(text: String, primary: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(999.dp)
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .height(34.dp)
            .pressScale(source, pressedScale = 0.94f)
            .clip(shape)
            .background(if (primary) Ink.ink else Color.Transparent)
            .then(if (primary) Modifier else Modifier.border(1.dp, Ink.line, shape))
            .clickable(interactionSource = source, onClick = onClick, role = Role.Button)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (primary) {
            StarGlyph(14.dp, Ink.onInk)
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = if (primary) Ink.onInk else Ink.ink,
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.5.sp,
        )
    }
}

/** 五角星：不引图标库，按点画一个就够用。 */
@Composable
private fun StarGlyph(dimension: Dp, tint: Color) {
    Canvas(Modifier.size(dimension)) {
        val outer = size.minDimension / 2f
        val inner = outer * 0.45f
        val path = Path()
        for (i in 0 until 10) {
            val angle = (-90.0 + i * 36.0) * PI / 180.0
            val radius = if (i % 2 == 0) outer else inner
            val x = size.width / 2f + (radius * cos(angle)).toFloat()
            val y = size.height / 2f + (radius * sin(angle)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        drawPath(path, tint)
    }
}

/** 「检查更新」的四种结果，避免用一堆布尔量互相打架。 */
private sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Newer(val info: UpdateInfo) : UpdateState
    data class Failed(val reason: String) : UpdateState
}

/**
 * 版本自检入口（手动）。启动时也会自动查一次，见 HomeScreen；不做后台轮询。
 */
@Composable
private fun UpdateRow(resumeTick: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SessionStore(context) }
    var state by remember { mutableStateOf<UpdateState>(UpdateState.Idle) }
    // 有新版本时不直接跳浏览器，先给「应用内更新 / 浏览器」两个选择
    var dialog by remember { mutableStateOf<UpdateInfo?>(null) }

    val check: () -> Unit = {
        scope.launch {
            state = UpdateState.Checking
            state = UpdateCheck.latest().fold(
                onSuccess = { info ->
                    if (UpdateCheck.isNewer(info.tag, BuildConfig.VERSION_NAME)) {
                        UpdateState.Newer(info)
                    } else {
                        UpdateState.UpToDate
                    }
                },
                onFailure = { UpdateState.Failed(describe(it)) },
            )
        }
    }

    // 失败文案可能很长（例如 DNS 报错），单独占一行，别把后面的下载链接挤出屏幕。
    Column {
        when (val s = state) {
            UpdateState.Idle -> Column {
                LinkAction("检查更新", action = check)
                // 自动检查是静默的：把上次时间和结果摆出来，用户不用猜「到底查没查」
                val checkedAt = store.updateCheckedAt()
                Text(
                    when {
                        checkedAt <= 0L -> "还没有自动检查过"
                        store.updateCheckOk() ->
                            "上次自动检查：${formatTime(checkedAt)}"
                        else ->
                            "上次自动检查失败：${formatTime(checkedAt)} · ${UpdateCheck.AUTO_RETRY_MS / 3_600_000L} 小时后重试"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = Ink.muted,
                    fontSize = 10.5.sp,
                    letterSpacing = 0.sp,
                )
            }
            UpdateState.Checking -> Text(
                "正在检查…",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
            )

            UpdateState.UpToDate -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("已是最新版本", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
                LinkAction("再查一次", action = check)
            }

            is UpdateState.Newer -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("有新版本 ${s.info.tag}", style = MaterialTheme.typography.bodySmall, color = Ink.accent)
                LinkAction("更新 →") { dialog = s.info }
            }

            is UpdateState.Failed -> {
                Text(
                    "检查失败：${s.reason}",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    LinkAction("重试", action = check)
                    LinkAction("打开下载页 →") { openUrl(context, UpdateCheck.RELEASES_URL) }
                }
            }
        }

        dialog?.let { info ->
            UpdateDialog(info = info, onDismiss = { dialog = null }, resumeTick = resumeTick)
        }
    }
}

@Composable
private fun LinkAction(text: String, action: () -> Unit) {
    TextButton(
        onClick = action,
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = Ink.accent)
    }
}

/** 卡片里的次要动作：浅底小按钮，一排几个时共用。 */
@Composable
private fun ToolButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (enabled) Ink.accent else Ink.muted,
        fontSize = 11.5.sp,
        maxLines = 1,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = modifier
            .pressScale(source, pressedScale = 0.94f, enabled = enabled)
            .clip(RoundedCornerShape(11.dp))
            .background(Ink.raised.copy(alpha = 0.55f))
            .clickable(interactionSource = source, enabled = enabled, onClick = onClick)
            .padding(vertical = 9.dp, horizontal = 4.dp),
    )
}

@Composable
private fun AboutCard(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        Text(title, style = MaterialTheme.typography.labelSmall, color = Ink.muted)
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
private fun Disclaimer(text: String) {
    Row(modifier = Modifier.padding(vertical = 4.dp)) {
        Text("·", color = Ink.muted, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.padding(horizontal = 3.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
        )
    }
}
