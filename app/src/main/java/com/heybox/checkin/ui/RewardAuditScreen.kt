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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.rewardAuditReport
import com.heybox.checkin.data.rewardLedger
import com.heybox.checkin.ui.theme.AppRadius
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.glass

/**
 * 奖励对账页（Native）：本月哪些账号的奖励对上了、哪些没到账、哪些平台根本没法核对。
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
    var methodOpen by rememberSaveable { mutableStateOf(false) }

    BackHandler { onBack() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        BackCircleButton(onBack = onBack)
        Spacer(Modifier.height(12.dp))
        Text(
            "奖励对账",
            style = AppType.pageTitle,
            color = Ink.ink,
            modifier = Modifier.padding(start = 2.dp),
        )

        Spacer(Modifier.height(14.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .glass(AppRadius.Hero, raised = true)
                .padding(horizontal = 18.dp, vertical = 16.dp),
        ) {
            Text("本月", style = AppType.sectionLabel, color = Ink.ink2)
            Spacer(Modifier.height(2.dp))
            if (report.unpaidDays == 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("已对上", style = AppType.keyWord, color = Ink.ink)
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(Ink.success),
                    )
                }
            } else {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("${report.unpaidDays}", style = AppType.panelNumber, color = Ink.ink)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "天未到账",
                        style = AppType.rowSub,
                        color = Ink.error,
                        modifier = Modifier.padding(bottom = 10.dp),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "${report.signedDays} 天签到记录 · ${report.auditableAccounts} 个账号可核对",
                style = AppType.rowSub,
                color = Ink.ink2,
            )
            if (report.hasIssue) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "有账号连续多天奖励未到账，可能受平台限制",
                    style = AppType.rowSub,
                    color = Ink.accentText,
                )
            }
        }

        // 规则说明折成一行可展开：默认收起，让账号列表紧跟汇总卡
        Spacer(Modifier.height(12.dp))
        val methodSource = remember { MutableInteractionSource() }
        val motion = rememberMotionScale()
        val rotation by animateFloatAsState(
            targetValue = if (methodOpen) 90f else 0f,
            animationSpec = MotionToken.Control.spec(motion),
            label = "auditChevron",
        )
        ListPanel {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .pressScale(methodSource, pressedScale = 0.985f)
                    .clickable(interactionSource = methodSource, role = Role.Button) { methodOpen = !methodOpen }
                    .semantics { stateDescription = if (methodOpen) "已展开" else "已收起" }
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "自动核对方式",
                    style = AppType.rowTitle,
                    color = Ink.ink,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "支持 ${Platform.entries.count { it.rewardLedger() != null }} 个平台",
                    style = AppType.caption.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
                    color = Ink.ink2,
                    modifier = Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .background(Ink.well)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
                Spacer(Modifier.width(8.dp))
                ChevronIcon(
                    Modifier
                        .size(13.dp)
                        .graphicsLayer { rotationZ = rotation },
                    color = Ink.ink2,
                    strokeWidth = 1.8.dp,
                )
            }
        }
        AnimatedVisibility(
            visible = methodOpen,
            enter = expandVertically(animationSpec = MotionToken.Control.spec(motion)) +
                fadeIn(animationSpec = MotionToken.Control.spec(motion)),
            exit = shrinkVertically(animationSpec = MotionToken.Control.spec(motion)) +
                fadeOut(animationSpec = MotionToken.Control.spec(motion)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .glass(AppRadius.Panel, raised = true)
                    .padding(horizontal = 18.dp, vertical = 14.dp),
            ) {
                Platform.entries.mapNotNull { platform -> platform.rewardLedger()?.let { platform to it } }
                    .forEachIndexed { index, (platform, ledger) ->
                        if (index > 0) Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(Ink.tint),
                            )
                            Spacer(Modifier.width(9.dp))
                            Text(
                                platform.label,
                                style = AppType.rowSub.copy(fontWeight = FontWeight.Medium),
                                color = Ink.ink,
                                modifier = Modifier.width(82.dp),
                            )
                            Text(
                                ledger.label,
                                style = AppType.rowSub,
                                color = Ink.ink2,
                            )
                        }
                    }
                Spacer(Modifier.height(10.dp))
                Text(
                    "其余平台只返回签到结果，没有可读的余额 / 流水，标为无法核对。",
                    style = AppType.caption,
                    color = Ink.ink2,
                    lineHeight = 18.sp,
                )
            }
        }

        SectionLabel("账号", top = 18.dp)
        ListPanel {
            if (report.accounts.isEmpty()) {
                Text(
                    "还没有账号记录",
                    style = AppType.note,
                    color = Ink.ink2,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                )
            } else {
                report.accounts.forEachIndexed { index, item ->
                    if (index > 0) RowDivider(inset = 60.dp)
                    AuditAccountRow(item, showDivider = false, onOpenAccount = onOpenAccount)
                }
            }
        }

        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun AuditAccountRow(
    item: com.heybox.checkin.data.AuditAccount,
    showDivider: Boolean,
    onOpenAccount: (AccountRef) -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 66.dp)
            .pressScale(source, pressedScale = 0.985f)
            .clickable(interactionSource = source, role = Role.Button) { onOpenAccount(item.ref) }
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(30.dp), contentAlignment = Alignment.CenterStart) {
            PlatformIcon(platform = item.platform, iconSize = 20, description = null, boxed = false)
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(item.label, style = AppType.rowTitle, color = Ink.ink)
            Spacer(Modifier.height(2.dp))
            Text(
                buildString {
                    append(item.platform.label)
                    append(" · 已签 ")
                    append(item.signedDays)
                    append(" 天")
                },
                style = AppType.rowSub,
                color = Ink.ink2,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            when {
                !item.auditable -> "无法核对"
                item.unpaidDays > 0 -> "未到账 ${item.unpaidDays} 天"
                item.signedDays == 0 -> "本月暂无记录"
                else -> "已核对"
            },
            style = AppType.rowSub.copy(fontWeight = FontWeight.SemiBold),
            color = when {
                !item.auditable -> Ink.ink2
                item.unpaidDays > 0 -> Ink.error
                else -> Ink.success
            },
            maxLines = 1,
        )
        Spacer(Modifier.width(5.dp))
        ChevronIcon(Modifier.size(13.dp), color = Ink.ink2, strokeWidth = 1.8.dp)
    }
}
