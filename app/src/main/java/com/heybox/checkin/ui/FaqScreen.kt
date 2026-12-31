package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.heybox.checkin.core.platform.mihoyo.mihoyoGameNames
import com.heybox.checkin.data.MAX_ACCOUNTS_TOTAL
import com.heybox.checkin.ui.theme.Ink
import kotlin.math.roundToInt

/** 一条常见问题：问题 + 可以直接照做的解决办法。 */
private data class Faq(
    val question: String,
    val answer: String,
)

private data class FaqSection(
    val title: String,
    val items: List<Faq>,
) {
    /** 稳定 key：详情页的失败卡要按分类跳进来，不能依赖中文标题。 */
    val key: String
        get() = when (title) {
            "签到" -> "checkin"
            "登录" -> "login"
            "通知与推送" -> "notify"
            "账号与平台" -> "account"
            "数据与备份" -> "data"
            else -> "other"
        }
}

/**
 * 常见问题页：把散在 README 与实际反馈里的处理办法收进 App。
 *
 * 内容按「用户会怎么描述问题」组织，不是按代码模块；每条都给出下一步动作，
 * 只说「这是正常现象」的条目不放。
 */
private val SECTIONS = listOf(
    FaqSection(
        title = "签到",
        items = listOf(
            Faq(
                "签到成功，但奖励没到账",
                "先看「设置 → 工具 → 奖励对账」：小黑盒的 H 币流水、B 站的今日经验、天翼云盘的总容量和什么值得买的积分余额都会自动核对；连续两天没到账会提醒。\n\n" +
                    "平台结算有时比签到状态晚几分钟到几十分钟，盒签会先按接口返回的奖励补上，并在之后重新核对。其余平台没有可读的余额或流水，只能在对应平台的官方 App 里确认。",
            ),
            Faq(
                "B 站写「经验未入账」，是账号被风控了吗",
                "多数不是。B 站的经验由服务端异步结算：任务刚做完，流水里常常还查不到那笔，一两分钟后才出现。" +
                    "盒签在你回到 App 时会重新核对一次，对上了就把数字和标记一起改回来。\n\n" +
                    "如果当天始终没进账，再到 B 站 App 看一下是不是真的没签上。",
            ),
            Faq(
                "执行时断网了会怎样",
                "会自动重试，不用手动补：整次没连上就隔 10–25 分钟再跑一次（每天两次），窗口结束后还会再补一次。\n\n" +
                    "如果签到到一半断网（比如原神签完了、崩铁没签上），隔一会儿也会自动补跑，摘要里写「断网，稍后自动补跑」。\n\n" +
                    "只有补跑额度也用完、当天又一直没网时，才需要打开 App 手动点一次执行；重复签到不会重复领奖。",
            ),
            Faq(
                "某天完全没跑",
                "偶尔一次多半是后台被杀。到「设置 → 工具 → 保活向导」按机型检查通知、电池优化、精确闹钟和自启动；也可以点「运行状态」看下次执行和近 7 天记录。\n\n" +
                    "如果整晚没有任何记录，盒签会在执行时段结束约两小时后发一条「未执行提醒」。另外在最近任务里把盒签卡片锁定，能少被系统清一次。记录页里没有那天，就是真的没执行。",
            ),
            Faq(
                "提示需要人机验证",
                "小黑盒登录或签到时可能要求人工验证：打开小黑盒 App 手动签一次即可。\n\n" +
                    "米游社的社区打卡会提示「需要人机验证」，这是米游社的风控状态，不是登录过期：" +
                    "到米游社 App 里手动完成一次社区打卡并过掉弹窗验证，盒签下一次定时签到就会恢复。\n\n" +
                    "盒签不会自动重试人机验证，也不建议反复重新扫码或连续重跑，避免把账号打成高频。",
            ),
            Faq(
                "贴吧有吧没签上",
                "个别吧可能被限制或已经改名。记录里会写成功 / 失败的数量，下次执行会重新尝试；" +
                    "长期失败可以到贴吧 App 手动签一次，看它给的提示。",
            ),
            Faq(
                "连续两天没签上会怎样",
                "会响一次提醒（这条不走静音），今天页那张卡会显示失败。点卡片进去可以手动重试，也可以等下一次自动重试。",
            ),
        ),
    ),
    FaqSection(
        title = "登录",
        items = listOf(
            Faq(
                "卡片显示「登录已过期」",
                "点那张卡进详情，再点「重新登录」。定时、外观、历史都不会丢，只需要重新走一次登录。",
            ),
            Faq(
                "B 站怎么登录",
                "两种都行：扫码（用另一台设备上的 B 站扫）或手机号。手机号用的是 B 站官方登录页，" +
                    "输手机号 + 验证码即可，登录成功后自动回到 App。手机里装了 B 站也不影响，用手机号登录就行。",
            ),
            Faq(
                "贴吧怎么登录",
                "在百度账号页输手机号 →「下一步」→ 短信验证码（或用密码）。登录成功后会自动继续；" +
                    "没继续的话，点页面下方的「我已登录」再试一次。",
            ),
            Faq(
                "网易云音乐怎么登录",
                "两种都行：扫码，或者手机号验证码。\n\n" +
                    "同一台手机装了网易云时没法扫自己屏幕，直接用「手机号」页签；" +
                    "扫码如果提示「请切换其他登录方式」或安全风险（8821），也是被网易云风控拦了，切手机号用官方页面收短信即可。\n\n" +
                    "签到每天领两笔：网页端成长值 +2，云贝中心再领一次云贝。",
            ),
            Faq(
                "米游社怎么登录",
                "进入米游社登录页后，在米哈游通行证官方页面用手机号验证码或账号密码登录；" +
                    "登录成功后自动回到盒签并读取凭据。\n\n" +
                    "登录后会自动读取绑定的 ${mihoyoGameNames(" / ")} 角色，每个角色都会签一遍；" +
                    "社区点赞、评论这类任务不做，也不会在米游社发任何内容。",
            ),
            Faq(
                "米游社酒馆打卡怎么开",
                "到米游社账号详情，把「社区打卡（酒馆）」打开。盒签会先尝试用现有登录换社区凭据；" +
                    "换不到会弹二维码，用米游社 App 扫一次即可。\n\n" +
                    "只做原神频道的酒馆打卡，不浏览、不点赞、不分享；默认关闭。" +
                    "社区凭据失效时，详情里点「重新扫码」。\n\n" +
                    "如果详情里显示「需验证」，是米游社的人机验证，不是凭据失效：" +
                    "去米游社 App 手动完成一次酒馆打卡并过掉弹窗验证，之后盒签会自动恢复。",
            ),
            Faq(
                "森空岛怎么登录",
                "两种都行：扫码，或「网页」页签用森空岛官方网页登录（手机验证码）。\n\n" +
                    "登录后会自动读取明日方舟 / 终末地的绑定角色，签到时逐个角色签；" +
                    "只做每日签到，不领取其他任务奖励。",
            ),
            Faq(
                "库街区怎么登录",
                "库街区官方网页登录为主，手机号 + 短信验证码作为备用。登录后只签鸣潮 / 战双的每日奖励，" +
                    "不会发帖、评论或做社区任务。\n\n" +
                    "网页登录页会自己带人机验证；走手机号通道遇到「人机验证」时切回网页登录即可。",
            ),
            Faq(
                "杉果怎么登录",
                "进入杉果登录页后用手机号 / 邮箱加密码，或手机号快捷登录；" +
                    "登录成功后自动读取凭据。\n\n" +
                    "每天只在任务中心签到领果豆，不做抽奖、下单或其他任务。",
            ),
            Faq(
                "微博怎么登录",
                "在微博官方网页里用短信验证码、账号密码或扫码登录，登录成功后自动读取凭据。\n\n" +
                    "如果短信验证码提示「系统错误（-479）」，是微博对当前环境的登录风控，不是盒签的报错：" +
                    "改用「扫码登录」最稳；也可以在电脑浏览器登录 weibo.com 后，复制 Cookie 点「粘贴 Cookie」。" +
                    "每天会把你关注列表里的超话逐个签一遍，不发微博、不评论、不点赞。",
            ),
            Faq(
                "天翼云盘怎么登录",
                "用天翼云盘 App 扫码，小翼管家、支付宝也能扫；登录后自动读取凭据。\n\n" +
                    "不做账号密码登录：新设备用密码登录会被设备锁拦下，要短信二次验证。" +
                    "每天只做网页端的「每日签到」领网盘空间，不抽奖、不做任务、不动网盘里的文件。",
            ),
            Faq(
                "什么值得买怎么登录",
                "在什么值得买官方网页里用账号密码或手机验证码登录，登录成功后自动读取凭据。\n\n" +
                    "每天只做「每日签到」拿积分、累计连签；金币 / 碎银是账户余额，不是每天新增。" +
                    "不做浏览、点赞、评论、抽奖等任务。",
            ),
            Faq(
                "夸克网盘怎么登录",
                "用夸克 App 扫一次码，手机上点确认就行。" +
                    "登录态过期盒签会自己续，续不动才需要重新扫；" +
                    "每天只做「每日签到」领网盘空间，连签第 2 天翻倍、第 7 天翻十倍，不碰网盘里的文件。",
            ),
            Faq(
                "WorkBuddy 怎么登录",
                "登录页顶部可以选国内版或国际版。" +
                    "国内版在官方授权页里用手机号、微信、QQ 或邮箱登录；" +
                    "国际版用 Google、Email、企业 SSO 或 One ID 登录，" +
                    "如果授权页在应用内打不开，可以点「用浏览器打开」或「复制链接」到系统浏览器完成，盒签会继续自动取回凭据。\n\n" +
                    "国内版每天做「每日签到」领积分并读取连签天数与积分余额；" +
                    "另外会把成长中心里服务端已经判定完成的任务奖励、新手礼包、一次性补偿领回来，" +
                    "有补登卡时补一次断登，连登档位解锁了就兑换，抽奖机会与 Buddy 能量也会用掉。" +
                    "需要真实去用 WorkBuddy 才能完成的任务、跑对话与游戏类任务不做；" +
                    "不想要这些可以在账号详情页把「成长中心」关掉。\n\n" +
                    "国际版每天做「每日签到」领积分与当月累计 3/7/14 天奖励（没有成长中心），" +
                    "详情看得到今日积分、本月累计天数与积分余额；企业账号没有个人签到，盒签会直接提示。",
            ),
            Faq(
                "百度网盘怎么登录",
                "在百度账号官方登录页里登录，登录成功后自动读取凭据；" +
                    "如果已经在盒签登录过贴吧，同一份百度账号会话通常还在，打开登录页确认一下即可。\n\n" +
                    "每天做成长值签到、每日答题和 PC 积分签到：成长值签到只对超级会员开放，" +
                    "每日答题和 PC 积分签到普通账号也能做。任务中心的签到日历、补签和看视频任务不做。",
            ),
            Faq(
                "vivo社区怎么登录",
                "在 vivo 官方登录页里用扫码、手机号短信或账号密码登录，登录成功后自动读取凭据。\n\n" +
                    "每天只做社区「每日签到」领积分，不发帖、不评论，也不做点赞、分享等社区任务。",
            ),
            Faq(
                "再漫画怎么登录",
                "在再漫画官方网页里用账号密码、手机验证码或 QQ / 微博登录，登录成功后自动读取凭据。\n\n" +
                    "每天只做「每日签到」并领取签到积分，不评论、不阅读、不抽奖，也不碰活动页。",
            ),
            Faq(
                "起点读书怎么登录",
                "起点没有网页签到入口，签到只在起点读书 App 的福利中心里。\n\n" +
                    "在起点读书 App 打开一次「福利中心」，用抓包工具抓 h5.if.qidian.com 的请求，" +
                    "复制 QDInfo（Cookie）、SDKSign（请求头）、ywkey 与 ywguid（Cookie）四项，粘贴到登录页即可；" +
                    "ywkey 会过期，过期后需要重新抓一次。\n\n" +
                    "每天只做签到并读取签到详情，不碰宝箱、看广告和游戏中心任务；" +
                    "签到遇到极验验证码时只能去起点 App 里手动签。",
            ),
            Faq(
                "OPPO 商城怎么登录",
                "在 OPPO 账号官方登录页用手机号 + 短信验证码登录（任意手机号都能注册 OPPO 账号），" +
                    "登录成功后自动读取凭据。\n\n" +
                    "每天只做「每日签到」领积分；累计签到到 7/14/21/28 天档位时顺带领券，" +
                    "不碰任务中心、抽奖和浏览商品。活动 id 每月轮换，盒签每次执行会自己从活动页重新解析。",
            ),
            Faq(
                "登录会把手机端小黑盒挤下线",
                "这是官方的「新设备」机制，每个账号只会发生一次。重新登录手机端小黑盒即可。",
            ),
            Faq(
                "发验证码时提示「官网设备令牌组件已更新」",
                "小黑盒换了设备指纹组件，旧版本无法再登录。到「关于盒签 → 检查更新」装最新版后再试。",
            ),
            Faq(
                "收不到验证码",
                "先确认手机号输入正确、这台机器能上网；短信有 60 秒冷却，等一会儿再点「获取验证码」。\n\n" +
                    "如果提示「人机验证」，说明这次短信压根没发出来（是小黑盒的风控，不是手机号或网络的问题）：" +
                    "先用官方小黑盒 App 登录一次这个手机号，再回到盒签点「获取验证码」——" +
                    "盒签会借用官方 App 的设备身份，比自己采集的更容易通过。\n\n" +
                    "仍然收不到，看看主手机是否拦截了陌生号码短信。",
            ),
        ),
    ),
    FaqSection(
        title = "通知与推送",
        items = listOf(
            Faq(
                "收不到签到通知",
                "按顺序查：系统通知权限 →「设置 → 通知 → 签到成功后通知」是否打开 → 夜间静音（22:00–8:00 只压成功通知）。\n\n" +
                    "失败与连续漏签不受这些开关影响，一定会提醒。",
            ),
            Faq(
                "群推送没收到",
                "到「设置 → 通知 → 推送渠道」，点对应渠道的「发送测试」，按回执排查：\n\n" +
                    "· 地址失效或被重置\n" +
                    "· 关键词校验没填「盒签」\n" +
                    "· 开了加签但密钥为空\n" +
                    "· 钉钉 / 飞书的 IP 白名单",
            ),
            Faq(
                "每天群推送太多",
                "账号多的话，每个账号跑完都会推一条。到「设置 → 通知 → 推送渠道」打开「全部跑完再推」：\n\n" +
                    "当天所有账号跑完后合成一条。到兜底时刻（执行时段结束后 2 小时）还没跑完的也会推，没出结果的账号会在汇总里标出来。",
            ),
        ),
    ),
    FaqSection(
        title = "账号与平台",
        items = listOf(
            Faq(
                "磁贴和长按图标能干什么",
                "下拉通知栏的快捷设置里可以放一个「盒签」磁贴：平时显示今天签到几个、总共几个，点一下就把今天还没签的账号签掉，不用打开 App。\n\n" +
                    "长按桌面上的盒签图标会弹出三个入口：立即执行、运行状态、签到记录。\n\n" +
                    "部分机型还需要在系统里允许盒签后台活动，否则磁贴点不动。",
            ),
            Faq(
                "怎么加账号",
                "今天页底部的「添加平台」，或「设置 → 账号与登录 → 添加平台」。每个平台最多 2 个账号，总共 $MAX_ACCOUNTS_TOTAL 个位置。",
            ),
            Faq(
                "多个账号会同时签到吗",
                "不会。按顺序一个一个执行，每个账号仍在执行时段里各自随机，不会并发请求。",
            ),
            Faq(
                "几个账号的记录会混在一起吗",
                "不会。记录页先给全部账号的总览，点某个账号就看它自己的月历与明细。",
            ),
            Faq(
                "能只给一个小黑盒账号开分享吗",
                "可以。分享开关按账号独立，在小黑盒账号的详情里单独设置。",
            ),
        ),
    ),
    FaqSection(
        title = "数据与备份",
        items = listOf(
            Faq(
                "换手机怎么把账号带过去",
                "在旧手机打开「设置 → 数据与备份 → 换机迁移」，两台手机连同一个 Wi-Fi 可以扫码直传；也可以导出带口令的加密迁移包，再到新手机导入。\n\n" +
                    "迁移包包含账号登录态、签到历史、平台选项、推送渠道与设置，导入前会先预览。口令只用于加密，盒签不会保存；忘记口令只能重新登录。请只在自己的设备间传输，用完删除。",
            ),
            Faq(
                "换手机或重装后历史没了",
                "每个账号执行后都会把历史自动备份到「Documents/盒签/」目录（文件名以「盒签备份」开头），新机上登录同一个账号后首页会提示恢复，只补本机缺少的日期。\n\n" +
                    "导出的 CSV 与备份都覆盖全部账号，按账号分开；没登录的账号会先提示登录再导入。历史备份不含登录态，想连账号一起带走请用「换机迁移」。",
            ),
            Faq(
                "导出的 CSV 用 Excel 打开乱码",
                "文件带 UTF-8 BOM，Excel 直接双击打开不会乱码。如果用了别的软件，手动选 UTF-8 编码导入。",
            ),
        ),
    ),
    FaqSection(
        title = "其他",
        items = listOf(
            Faq(
                "遇到这里没有的问题",
                "到「关于盒签 → 遇到问题 → 抓取日志」，复制或分享日志发给我。日志里有每一步请求与返回内容，账号凭据已脱敏。",
            ),
            Faq(
                "打开 App 没看到更新检查",
                "成功检查后 6 小时内不重复。到「关于盒签 → 检查更新」可以立即查一次。",
            ),
        ),
    ),
)

@Composable
internal fun FaqScreen(
    onBack: () -> Unit,
    /** 从失败卡「查看处理」进来时定位到某一节，例如 checkin / login。 */
    initialSectionKey: String? = null,
    /** 进来时自动展开的问题。 */
    initialQuestion: String? = null,
) {
    BackHandler { onBack() }
    var expanded by remember(initialQuestion) {
        mutableStateOf(if (initialQuestion != null) setOf(initialQuestion) else emptySet())
    }
    val scroll = rememberScrollState()
    var sectionY by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(initialSectionKey, sectionY) {
        val y = sectionY
        if (initialSectionKey != null && y != null) scroll.scrollTo(y)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(scroll)
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }

        Spacer(Modifier.height(10.dp))
        Text("常见问题", style = MaterialTheme.typography.displayLarge, color = Ink.ink)

        SECTIONS.forEach { section ->
            Spacer(Modifier.height(18.dp))
            Text(
                section.title,
                style = MaterialTheme.typography.labelSmall,
                color = Ink.muted,
                modifier = Modifier
                    .padding(start = 2.dp, bottom = 8.dp)
                    .onGloballyPositioned { coords ->
                        if (section.key == initialSectionKey) {
                            sectionY = coords.positionInParent().y.roundToInt()
                        }
                    },
            )
            FaqSectionCard(
                section = section,
                expanded = expanded,
                onToggle = { question ->
                    expanded = if (question in expanded) expanded - question else expanded + question
                },
            )
        }

        Spacer(Modifier.height(30.dp))
    }
}

/**
 * 一组问题装一张卡。
 *
 * 以前每条问题各占一张独立白卡：二十一题就是二十一块，滑半天到不了底，
 * 展开一条整页还要重排。现在一组一张卡、条目之间一条细线，
 * 每条前面那颗不表达任何状态的圆点也去掉了。
 */
@Composable
private fun FaqSectionCard(
    section: FaqSection,
    expanded: Set<String>,
    onToggle: (String) -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val borderColor = Ink.line
    val borderWidth = with(androidx.compose.ui.platform.LocalDensity.current) { 1.dp.toPx() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Ink.surface)
            // 不用 glass() 的 border：展开后的答案可能非常高，圆角描边会生成巨型位图直接崩
            .drawBehind {
                drawRoundRect(color = borderColor, style = Stroke(width = borderWidth))
            }
            .padding(horizontal = 16.dp),
    ) {
        section.items.forEachIndexed { index, faq ->
            if (index > 0) {
                androidx.compose.material3.HorizontalDivider(color = Ink.line, thickness = 1.dp)
            }
            FaqRow(
                faq = faq,
                expanded = faq.question in expanded,
                onToggle = { onToggle(faq.question) },
            )
        }
    }
}

@Composable
private fun FaqRow(faq: Faq, expanded: Boolean, onToggle: () -> Unit) {
    val scale = rememberMotionScale()
    val source = remember { MutableInteractionSource() }
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = MotionToken.Control.spec(scale),
        label = "faqChevron",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.975f)
            .clickable(interactionSource = source, onClick = onToggle, role = Role.Button)
            .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            .padding(vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                faq.question,
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.ink,
                fontWeight = FontWeight.Medium,
                fontSize = 13.5.sp,
                lineHeight = 21.sp,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.size(8.dp))
            Text(
                "›",
                style = MaterialTheme.typography.titleMedium,
                color = Ink.muted,
                fontSize = 16.sp,
                modifier = Modifier.graphicsLayer { rotationZ = rotation },
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(animationSpec = MotionToken.Control.spec(scale)) +
                fadeIn(animationSpec = MotionToken.Control.spec(scale)),
            exit = shrinkVertically(animationSpec = MotionToken.Control.spec(scale)) +
                fadeOut(animationSpec = MotionToken.Control.spec(scale)),
        ) {
            Column {
                Spacer(Modifier.height(8.dp))
                Text(
                    faq.answer,
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 12.5.sp,
                    lineHeight = 20.sp,
                )
            }
        }
    }
}
