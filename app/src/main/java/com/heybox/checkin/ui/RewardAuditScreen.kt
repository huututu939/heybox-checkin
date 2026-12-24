package com.heybox.checkin.ui

import androidx.compose.foundation.interaction.MutableInteractionSource

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.rewardAuditReport
import com.heybox.checkin.data.rewardLedger
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberStyle
import com.heybox.checkin.ui.theme.NumberTiny

/**
 * 奖励对账页：本月哪些账号的奖励对上了、哪些没到账、哪些平台根本没法核对。
 *
 * 只展示结论，不在这里重新请求平台接口——所有数据都来自每天执行时留下的记录。
 */
@Composable
internal fun RewardAuditScreen(
    accounts: List<AccountEntry>,
    dayStamp: Int,
    refreshTick: Int,
    previewHistory: Map<Platform, List<RunRecord>>? = null,
    onBack: () -> Unit,
    onOpenAccount: (AccountRef) -> Unit,
) {
    val histories by rememberAccountHistories(accounts, dayStamp, refreshTick, previewHistory)
    val report = remember(histories, accounts, dayStamp) {
        rewardAuditReport(accounts, histories)
    }

    BackHandler { onBack() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onBack, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }
        Spacer(Modifier.height(10.dp))
        Text("奖励对账", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
        Spacer(Modifier.height(3.dp))
        Text(
            "签到成功不等于奖励到账，按平台核对。",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.5.sp,
        )

        GroupLabel("本月", first = true)
        Card {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    if (report.unpaidDays == 0) "已对上" else "${report.unpaidDays}",
                    style = NumberStyle,
                    color = if (report.unpaidDays == 0) Ink.success else Ink.error,
                    fontSize = 30.sp,
                )
                if (report.unpaidDays > 0) {
                    Spacer(Modifier.width(7.dp))
                    Text("天未到账", style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(5.dp))
            Text(
                "${report.signedDays} 天签到记录 · ${report.auditableAccounts} 个账号可核对",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.5.sp,
            )
            if (report.hasIssue) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "有账号连续多天奖励未到账，可能受平台限制",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.accent,
                        fontSize = 11.5.sp,
                    )
                }
            }
        }

        GroupLabel("自动核对方式")
        Card {
            Platform.entries.mapNotNull { platform -> platform.rewardLedger()?.let { platform to it } }
                .forEachIndexed { index, (platform, ledger) ->
                    if (index > 0) Spacer(Modifier.height(7.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("·", color = Ink.accent, fontSize = 15.sp, modifier = Modifier.width(13.dp))
                        Text(
                            platform.label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink.ink,
                            modifier = Modifier.width(82.dp),
                        )
                        Text(
                            ledger.label,
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.muted,
                            fontSize = 11.sp,
                        )
                    }
                }
            Spacer(Modifier.height(9.dp))
            Text(
                "其余平台只返回签到结果，没有可读的余额 / 流水，标为无法核对。",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.sp,
            )
        }

        GroupLabel("账号")
        Card {
            if (report.accounts.isEmpty()) {
                Text(
                    "还没有账号记录",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 12.sp,
                )
            } else {
                report.accounts.forEachIndexed { index, item ->
                    if (index > 0) Spacer(Modifier.height(4.dp))
                    AuditAccountRow(item, onOpenAccount)
                }
            }
        }

        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun AuditAccountRow(
    item: com.heybox.checkin.data.AuditAccount,
    onOpenAccount: (AccountRef) -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.975f)
            .clip(RoundedCornerShape(10.dp))
            .clickable(interactionSource = source, role = Role.Button) { onOpenAccount(item.ref) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlatformIcon(platform = item.platform, iconSize = 32, description = null)
        Spacer(Modifier.width(11.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(item.label, style = MaterialTheme.typography.bodyMedium, color = Ink.ink)
            Spacer(Modifier.height(2.dp))
            Text(
                buildString {
                    append(item.platform.label)
                    append(" · 已签 ")
                    append(item.signedDays)
                    append(" 天")
                },
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.sp,
            )
        }
        Text(
            when {
                !item.auditable -> "无法核对"
                item.unpaidDays > 0 -> "未到账 ${item.unpaidDays} 天"
                item.signedDays == 0 -> "本月暂无记录"
                else -> "已核对"
            },
            style = NumberTiny,
            color = when {
                !item.auditable -> Ink.muted
                item.unpaidDays > 0 -> Ink.error
                else -> Ink.success
            },
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
