package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.MAX_ACCOUNTS_TOTAL
import com.heybox.checkin.ui.theme.AppRadius
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.glass

/**
 * 账号管理二级页（Native）：所有平台的所有账号都在这里。
 *
 * 每个账号一块 26 圆角玻璃面板：第一行是平台线稿、名字（带改名铅笔）与状态标签，
 * 右侧是「自动签到」开关；分隔线下是「重新登录 / 删除」文字操作。
 */
@Composable
internal fun AccountScreen(
    accounts: List<AccountEntry>,
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onRelogin: (com.heybox.checkin.data.AccountRef) -> Unit,
    onTogglePause: (com.heybox.checkin.data.AccountRef, Boolean) -> Unit,
    onLogout: (com.heybox.checkin.data.AccountRef) -> Unit,
    /** 改名：保存后由外层刷新账号列表。 */
    onRename: (com.heybox.checkin.data.AccountRef, String) -> Unit,
) {
    BackHandler { onBack() }
    var askLogout by remember { mutableStateOf<AccountEntry?>(null) }
    var renameTarget by remember { mutableStateOf<AccountEntry?>(null) }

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
            "账号与平台",
            style = AppType.pageTitle,
            color = Ink.ink,
            modifier = Modifier.padding(start = 2.dp),
        )

        Spacer(Modifier.height(14.dp))
        if (accounts.isEmpty()) {
            Text(
                "还没有账号，点下面添加平台开始。",
                style = AppType.note,
                color = Ink.ink2,
                modifier = Modifier.padding(start = 2.dp, bottom = 12.dp),
            )
        }
        accounts.forEach { account ->
            AccountRow(
                account = account,
                onRelogin = { onRelogin(account.ref) },
                onTogglePause = { paused -> onTogglePause(account.ref, paused) },
                onLogout = { askLogout = account },
                onRename = { renameTarget = account },
            )
            Spacer(Modifier.height(12.dp))
        }

        if (accounts.size < MAX_ACCOUNTS_TOTAL) {
            val addSource = remember { MutableInteractionSource() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .pressScale(addSource, pressedScale = 0.98f)
                    .glass(AppRadius.Panel, raised = true)
                    .clickable(interactionSource = addSource, onClick = onAdd, role = Role.Button),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlusGlyph(Modifier.size(16.dp), color = Ink.accentText)
                Spacer(Modifier.width(6.dp))
                Text(
                    "添加平台",
                    style = AppType.button,
                    color = Ink.accentText,
                )
            }
        }

        Spacer(Modifier.height(30.dp))
    }

    askLogout?.let { target ->
        GlassDialog(onDismissRequest = { askLogout = null }) {
            DialogTitle("删除「${target.label}」？")
            Spacer(Modifier.height(10.dp))
            DialogBody(
                "会清掉这个账号的登录态、签到历史和定时，无法恢复；其他账号继续自动签到。",
            )
            DialogActions(
                primary = "删除",
                onPrimary = {
                    askLogout = null
                    onLogout(target.ref)
                },
                secondary = "取消",
                onSecondary = { askLogout = null },
                danger = true,
            )
        }
    }

    renameTarget?.let { target ->
        RenameDialog(
            platform = target.platform,
            // 输入框用原始备注，不要把「平台昵称」误存成备注
            current = target.alias,
            onDismiss = { renameTarget = null },
            onSave = { name ->
                renameTarget = null
                onRename(target.ref, name)
            },
        )
    }
}

/**
 * 改名的小铅笔：18dp 线稿，44dp 触控区，不再套一层底色方块。
 */
@Composable
private fun RenameButton(onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val tint = Ink.ink2
    Box(
        modifier = Modifier
            .size(44.dp)
            .pressScale(source, pressedScale = 0.90f)
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "改名" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(16.dp)) {
            val stroke = androidx.compose.ui.graphics.drawscope.Stroke(
                width = 1.7.dp.toPx(),
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
                join = androidx.compose.ui.graphics.StrokeJoin.Round,
            )
            val w = size.width
            val h = size.height
            // 铅笔：一道斜笔身 + 一个笔尖
            drawLine(
                color = tint,
                start = androidx.compose.ui.geometry.Offset(w * 0.30f, h * 0.78f),
                end = androidx.compose.ui.geometry.Offset(w * 0.80f, h * 0.28f),
                strokeWidth = stroke.width,
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
            drawPath(
                path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(w * 0.14f, h * 0.90f)
                    lineTo(w * 0.26f, h * 0.86f)
                    lineTo(w * 0.34f, h * 0.72f)
                    lineTo(w * 0.22f, h * 0.76f)
                    close()
                },
                color = tint,
                style = androidx.compose.ui.graphics.drawscope.Fill,
            )
        }
    }
}

@Composable
private fun AccountRow(
    account: AccountEntry,
    onRelogin: () -> Unit,
    onTogglePause: (Boolean) -> Unit,
    onLogout: () -> Unit,
    onRename: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(AppRadius.Panel, raised = true),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 10.dp, top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(30.dp), contentAlignment = Alignment.CenterStart) {
                PlatformIcon(
                    platform = account.platform,
                    iconSize = 20,
                    description = null,
                    boxed = false,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        account.label,
                        style = AppType.rowTitle,
                        color = Ink.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        // 长名/大字号下先收名字，后面的改名与状态标签始终留在屏幕里
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    // 改名：铅笔是说动作的图形，和状态标签不是一回事
                    RenameButton(onClick = onRename)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(bottom = 2.dp),
                ) {
                    Text(
                        account.platform.label,
                        style = AppType.rowSub,
                        color = Ink.ink2,
                    )
                    if (account.expired) {
                        AccountTag("已过期", Ink.error)
                    } else if (!account.hasCredentials) {
                        AccountTag("未登录", Ink.error)
                    }
                    // 登录快到期：到期后要重新登录，提前标出来比等签到失败强
                    val expiresAt = account.expiresAt
                    if (!account.expired && expiresAt != null) {
                        val days = daysUntilExpiry(expiresAt, System.currentTimeMillis())
                        if (days in 1..3) {
                            AccountTag("即将到期", Ink.accentText)
                        }
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AppSwitch(
                    checked = !account.paused,
                    onCheckedChange = { onTogglePause(!it) },
                    enabled = !account.expired,
                    contentDescription = "自动签到",
                )
                Spacer(Modifier.height(2.dp))
                Text("自动签到", style = AppType.caption, color = Ink.ink2, maxLines = 1)
            }
        }

        RowDivider(inset = 60.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 18.dp, top = 2.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (account.expired || !account.hasCredentials) {
                TextAction(
                    text = "重新登录",
                    onClick = onRelogin,
                    color = Ink.accentText,
                )
            }
            Spacer(Modifier.weight(1f))
            TextAction(
                text = "删除",
                onClick = onLogout,
                color = Ink.error,
            )
        }
    }
}

@Composable
private fun AccountTag(text: String, color: Color) {
    Text(
        text,
        style = AppType.caption.copy(fontWeight = FontWeight.Medium, fontSize = 11.sp),
        color = color,
        modifier = Modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(Ink.well)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}
