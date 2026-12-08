package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass

/** 一条常见问题：问题 + 可以直接照做的解决办法。 */
private data class Faq(
    val question: String,
    val answer: String,
)

private data class FaqSection(
    val title: String,
    val items: List<Faq>,
)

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
                "签到成功，但 H 币 / 经验没到账",
                "平台结算有时比签到状态晚几分钟到几十分钟。盒签会先用签到接口返回的奖励补上；当天再跑一次时会重新核对余额。\n\n" +
                    "如果流水里始终没有这笔，今天页会写「签到奖励暂未入账」，记录页按月也有「未入账 N 天」。" +
                    "这通常是账号触发了平台风控，可到官方 App 看签到记录；盒签不会绕过这个限制。",
            ),
            Faq(
                "某天完全没跑",
                "多半是后台被杀。到「设置 → 值守」逐项检查：通知权限、忽略电池优化、精确闹钟、自启动。\n\n" +
                    "另外在最近任务里把盒签卡片锁定，能少被系统清一次。记录页里没有那天，就是真的没执行。",
            ),
            Faq(
                "提示需要人机验证",
                "自动签到过不去这一关，需要打开小黑盒手动签一次。盒签不会反复重试，避免把账号打成高频。",
            ),
            Faq(
                "今天显示「已由其它入口完成」",
                "当天已经在官方 App 或其他设备签到过了，本次不会重复执行。这是正常情况，不是失败。",
            ),
            Faq(
                "连续两天没签上会怎样",
                "会响一次提醒（这条不走静音），首页顶部也会出现提示条。点「立即重试」或等下一次自动重试都可以。",
            ),
        ),
    ),
    FaqSection(
        title = "登录",
        items = listOf(
            Faq(
                "首页显示「登录已过期」",
                "点横幅上的「重新登录」，走一遍验证码流程即可。定时、外观、历史记录都不会丢。",
            ),
            Faq(
                "发验证码时提示「官网设备令牌组件已更新」",
                "官方换了设备指纹组件，旧版本无法再登录。到「关于盒签 → 检查更新」装最新版后再试。",
            ),
            Faq(
                "收不到验证码",
                "先确认手机号输入正确、这台机器能上网；短信有 60 秒冷却，等一会儿再点「获取验证码」。\n\n" +
                    "仍然收不到，看看主手机是否拦截了陌生号码短信。",
            ),
            Faq(
                "登录会把手机端挤下线",
                "这是官方的「新设备」机制，每个账号只会发生一次。重新登录手机端小黑盒即可。",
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
        ),
    ),
    FaqSection(
        title = "数据与备份",
        items = listOf(
            Faq(
                "换手机或重装后历史没了",
                "盒签每次执行后会把历史自动备份到「Documents/盒签/盒签备份.json」。\n\n" +
                    "新机上登录同一个账号后，首页会提示恢复；也可以到「设置 → 数据与备份 → 导入备份」手动选文件。",
            ),
            Faq(
                "导出的 CSV 用 Excel 打开乱码",
                "文件带 UTF-8 BOM，Excel 直接双击打开不会乱码。如果用了别的软件，手动选 UTF-8 编码导入。",
            ),
            Faq(
                "两个账号的记录会混在一起吗",
                "不会。两个账号各自保存历史，今日页和记录页跟随当前账号，切换账号即可看另一个。",
            ),
        ),
    ),
    FaqSection(
        title = "两个账号",
        items = listOf(
            Faq(
                "怎么加第二个账号",
                "今日页点账号名 →「管理账号」→「添加账号」，走一次短信验证码登录。最多两个。",
            ),
            Faq(
                "两个账号会同时签到吗",
                "不会。两个账号各自在同一个时段里独立随机，万一撞到一起也会串行执行，不会并发请求。",
            ),
            Faq(
                "可以只给一个账号开分享吗",
                "可以。三个分享开关按账号独立，设置页里跟随当前账号，切到另一个账号单独设置即可。",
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
                "成功检查后 12 小时内不重复。到「关于盒签 → 检查更新」可以立即查一次。",
            ),
        ),
    ),
)

@Composable
internal fun FaqScreen(onBack: () -> Unit) {
    BackHandler { onBack() }
    var expanded by remember { mutableStateOf<Set<String>>(emptySet()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }

        Spacer(Modifier.height(10.dp))
        Text("常见问题", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
        Spacer(Modifier.height(3.dp))
        Text(
            "先在这里找；找不到再抓日志发出来。",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.5.sp,
        )

        SECTIONS.forEach { section ->
            Spacer(Modifier.height(18.dp))
            Text(
                section.title,
                style = MaterialTheme.typography.labelSmall,
                color = Ink.muted,
                modifier = Modifier.padding(start = 2.dp, bottom = 8.dp),
            )
            section.items.forEach { item ->
                FaqCard(
                    faq = item,
                    expanded = item.question in expanded,
                    onToggle = {
                        expanded = if (item.question in expanded) {
                            expanded - item.question
                        } else {
                            expanded + item.question
                        }
                    },
                )
                Spacer(Modifier.height(8.dp))
            }
        }

        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun FaqCard(faq: Faq, expanded: Boolean, onToggle: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(RoundedCornerShape(20.dp), raised = false)
            .clickable(onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(if (expanded) Ink.accent else Ink.muted.copy(alpha = 0.45f)),
            )
            Spacer(Modifier.size(9.dp))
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
                if (expanded) "收起" else "展开",
                style = NumberTiny,
                color = Ink.muted,
                fontSize = 10.sp,
            )
        }
        if (expanded) {
            Spacer(Modifier.height(8.dp))
            Text(
                faq.answer,
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 12.5.sp,
                lineHeight = 20.sp,
                modifier = Modifier.padding(start = 14.dp),
            )
        }
    }
}
