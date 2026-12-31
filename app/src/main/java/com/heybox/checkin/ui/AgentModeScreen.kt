package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AgentAuditLog
import com.heybox.checkin.data.AgentModeState
import com.heybox.checkin.data.AgentProtocol
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberSmall
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.work.AgentService
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val INSTALL_PROMPT =
    "请安装并阅读盒签自定义配方 Skill：https://github.com/huututu939/heybox-checkin/tree/main/agent-skill" +
        "（Gitee 镜像：https://gitee.com/hututu00/heybox-checkin/tree/master/agent-skill）。" +
        "装好后按 SKILL.md 的说明操作，并用配对串连接盒签。"

/**
 * Agent 模式：开关、配对串、配额、审计日志与「电脑怎么连」引导。
 *
 * 只连 CUSTOM 槽位；Agent 只能写草稿，启用必须用户在配方页点。
 * 手机不显示二维码——电脑端不需要扫码，复制配对串给它即可。
 */
@Composable
internal fun AgentModeScreen(onBack: () -> Unit) {
    BackHandler { onBack() }
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(400)
            tick++
        }
    }
    val running = AgentModeState.running
    val pairing = AgentModeState.pairingUri
    val connected = AgentModeState.connectedHost
    val lastError = AgentModeState.lastError
    val api = AgentModeState.api
    val quota = remember(tick) { api?.quota?.snapshot() }
    val audit = remember(tick) { AgentAuditLog.recent(5) }
    val now = remember(tick) { System.currentTimeMillis() }
    var showStopConfirm by remember { mutableStateOf(false) }
    val statusSubtitle = when {
        running && connected != null ->
            "$connected · ${durationText(now - AgentModeState.connectedSince)}"
        running -> null
        lastError != null -> lastError
        else -> null
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        BackRow(onBack)
        Spacer(Modifier.height(10.dp))
        Text("Agent 模式", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
        Spacer(Modifier.height(14.dp))

        // 状态卡
        Card {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                running && connected != null -> Ink.success
                                running -> Ink.accent
                                else -> Ink.muted
                            },
                        ),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            running && connected != null -> "已连接 · 电脑 Agent"
                            running -> "等待连接 · 配对串已生成"
                            else -> "未开启"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = Ink.ink,
                        fontSize = 14.sp,
                    )
                    statusSubtitle?.let {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (lastError != null && !running) Ink.error else Ink.muted,
                            fontSize = 11.5.sp,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        if (running) {
            Card {
                Text("配对串", style = MaterialTheme.typography.labelSmall, color = Ink.muted)
                Spacer(Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Ink.raised.copy(alpha = 0.65f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text(
                        pairing ?: "",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 17.sp,
                        ),
                        color = Ink.ink,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            PrimaryButton(
                text = "复制配对串",
                onClick = {
                    val value = pairing
                    if (value != null) {
                        copyToClipboard(context, value)
                        ToastCenter.show(context, "已复制配对串", ToastKind.Ok)
                    }
                },
                enabled = pairing != null,
            )
            Spacer(Modifier.height(8.dp))
            OutlineButton(text = "停止 Agent 模式", onClick = { showStopConfirm = true })
            Spacer(Modifier.height(12.dp))

            // 配额
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuotaCell(
                    label = "本分钟",
                    value = "${quota?.perMinuteUsed ?: 0}/${AgentProtocol.REQUESTS_PER_MINUTE}",
                    modifier = Modifier.weight(1f),
                )
                QuotaCell(
                    label = "窗口",
                    value = "${quota?.windowUsed ?: 0}/${AgentProtocol.REQUESTS_PER_WINDOW}",
                    modifier = Modifier.weight(1f),
                )
                QuotaCell(
                    label = "每连接上限",
                    value = "${AgentProtocol.REQUESTS_PER_CONNECTION}",
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(12.dp))

            Card {
                Text("审计日志 · 最近", style = MaterialTheme.typography.labelSmall, color = Ink.muted)
                Spacer(Modifier.height(4.dp))
                if (audit.isEmpty()) {
                    Text("暂无调用", style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 11.5.sp)
                } else {
                    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
                    audit.reversed().forEach { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                timeFormat.format(Date(entry.at)),
                                style = NumberTiny,
                                color = Ink.muted,
                                fontSize = 10.sp,
                                modifier = Modifier.width(38.dp),
                            )
                            Text(
                                entry.method,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.5.sp,
                                ),
                                color = Ink.ink,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                if (entry.ok) (entry.target.ifBlank { "OK" }) else entry.note,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (entry.ok) Ink.muted else Ink.error,
                                fontSize = 10.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(0.9f),
                            )
                        }
                    }
                }
            }
        } else {
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AgentGlyph(iconSize = 34)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("让电脑上的 Agent 写配方", style = MaterialTheme.typography.titleMedium, color = Ink.ink, fontSize = 14.sp)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "通过局域网给盒签提交配方草稿、跑协议探针、查状态。",
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.muted,
                            fontSize = 11.5.sp,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                AgentRuleRow("只能写草稿", "启用 / 停用必须你在 App 里点")
                AgentRuleRow("读不到凭据", "只回配方结构与凭据键名")
            }
            Spacer(Modifier.height(10.dp))
            AgentNotice(
                title = "开启后会一直开放到手动关闭",
                body = "Android 15+ 前台服务每日 6 小时上限，到点会自动关闭并通知。",
                color = Ink.accent,
            )
            Spacer(Modifier.height(12.dp))
            PrimaryButton(
                text = "开始 Agent 模式",
                onClick = {
                    runCatching { AgentService.start(context) }.onFailure {
                        ToastCenter.show(context, "开启失败：${it.message?.take(50) ?: "系统限制"}", ToastKind.Error)
                    }
                },
            )
        }

        if (!(running && connected != null)) {
            Spacer(Modifier.height(20.dp))
            GroupLabel("电脑怎么连（首次）")
            Card {
                Text("1 · 装一次 Skill", style = MaterialTheme.typography.titleMedium, color = Ink.ink, fontSize = 13.5.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    "把盒签仓库里的 agent-skill/ 装到电脑 Agent 的技能目录，或把「安装提示」发给它：",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.5.sp,
                    lineHeight = 18.sp,
                )
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Ink.raised.copy(alpha = 0.65f))
                        .padding(horizontal = 9.dp, vertical = 7.dp),
                ) {
                    Text(
                        "GitHub  huututu939/heybox-checkin/agent-skill\nGitee   hututu00/heybox-checkin/agent-skill",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.5.sp,
                            lineHeight = 16.sp,
                        ),
                        color = Ink.ink,
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlineButton(
                    text = "复制安装提示",
                    onClick = {
                        copyToClipboard(context, INSTALL_PROMPT)
                        ToastCenter.show(context, "已复制安装提示", ToastKind.Ok)
                    },
                )
            }
            Spacer(Modifier.height(10.dp))
            Card {
                Text("2 · 复制配对串给电脑", style = MaterialTheme.typography.titleMedium, color = Ink.ink, fontSize = 13.5.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (running && pairing != null) {
                        "把上方配对串粘到电脑 Agent 对话里，Skill 会解析并主动连接。"
                    } else {
                        "先点「开始 Agent 模式」，再复制配对串给电脑 Agent。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.5.sp,
                    lineHeight = 18.sp,
                )
            }
            Spacer(Modifier.height(10.dp))
            Card {
                Text("3 · 电脑连上后", style = MaterialTheme.typography.titleMedium, color = Ink.ink, fontSize = 13.5.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Agent 写的配方会出现在草稿，启用仍由你在 App 里确认。",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.5.sp,
                    lineHeight = 18.sp,
                )
            }
        }
        Spacer(Modifier.height(30.dp))
    }

    if (showStopConfirm) {
        GlassDialog(onDismissRequest = { showStopConfirm = false }) {
            DialogTitle("停止 Agent 模式？")
            Spacer(Modifier.height(8.dp))
            DialogBody("配对串立即失效，局域网接口关闭；已写入的草稿保留。")
            DialogActions(
                primary = "停止",
                onPrimary = {
                    showStopConfirm = false
                    AgentService.stop(context)
                    ToastCenter.show(context, "已停止 Agent 模式", ToastKind.Info)
                },
                secondary = "取消",
                onSecondary = { showStopConfirm = false },
                danger = true,
            )
        }
    }
}

@Composable
private fun QuotaCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Ink.raised.copy(alpha = 0.55f))
            .padding(horizontal = 9.dp, vertical = 7.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 10.sp)
        Spacer(Modifier.height(1.dp))
        Text(value, style = NumberSmall, color = Ink.ink, fontSize = 13.sp)
    }
}

@Composable
private fun AgentRuleRow(title: String, note: String) {
    val largeFont = LocalDensity.current.fontScale > 1.2f
    if (largeFont) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 5.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodySmall, color = Ink.ink, fontSize = 11.5.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text(note, style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 11.sp)
        }
        return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodySmall, color = Ink.ink, fontSize = 11.5.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        Spacer(Modifier.weight(1f))
        Text(note, style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 11.sp)
    }
}

@Composable
private fun AgentNotice(title: String, body: String, color: Color) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(color.copy(alpha = 0.10f))
            .padding(horizontal = 13.dp, vertical = 11.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = color, fontSize = 12.5.sp)
        Spacer(Modifier.height(3.dp))
        Text(body, style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 11.5.sp, lineHeight = 18.sp)
    }
}

private fun durationText(ms: Long): String {
    val seconds = (ms.coerceAtLeast(0) / 1000).toInt()
    return when {
        seconds < 60 -> "${seconds} 秒"
        else -> "${seconds / 60} 分 ${seconds % 60} 秒"
    }
}
