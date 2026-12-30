package com.heybox.checkin.ui

import androidx.compose.foundation.interaction.MutableInteractionSource

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.MAX_ACCOUNTS_TOTAL
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass

/**
 * 账号管理二级页：所有平台的所有账号都在这里。
 *
 * 每个账号一行：平台图标、名字、状态。暂停、重新登录、删除在行内，
 * 不再跳二级页——账号多了以后跳转会让操作变长。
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
            .padding(horizontal = 22.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }

        Spacer(Modifier.height(10.dp))
        Text("账号与平台", style = MaterialTheme.typography.displayLarge, color = Ink.ink)

        Spacer(Modifier.height(16.dp))
        if (accounts.isEmpty()) {
            Text(
                "还没有账号，点下面添加平台开始。",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.muted,
                fontSize = 13.sp,
                modifier = Modifier.padding(bottom = 12.dp),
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
            Spacer(Modifier.height(10.dp))
        }

        if (accounts.size < MAX_ACCOUNTS_TOTAL) {
            val addSource = remember { MutableInteractionSource() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .pressScale(addSource, pressedScale = 0.98f)
                    .glass(20.dp, raised = false)
                    .clickable(interactionSource = addSource, onClick = onAdd, role = Role.Button)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("＋", style = MaterialTheme.typography.headlineSmall, color = Ink.accent, fontSize = 18.sp)
                Text(
                    "添加平台",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.accent,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(start = 8.dp),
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
 * 改名的小铅笔。
 *
 * 图形说动作：铅笔只表示「可以改」，不表示状态。放在账号名后面，
 * 挨着它作用的东西。
 */
@Composable
private fun RenameButton(onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    // Ink 是 Composable getter，画布里取不到：先在外面拿出来
    val tint = Ink.muted
    Box(
        modifier = Modifier
            .size(48.dp)
            .pressScale(source, pressedScale = 0.90f)
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "改名" },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(Ink.raised),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(13.dp)) {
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
            .glass(20.dp, raised = false)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlatformIcon(platform = account.platform, iconSize = 32, description = null)
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        account.label,
                        style = MaterialTheme.typography.titleMedium,
                        color = Ink.ink,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        // 长名/大字号下先收名字，后面的改名与状态标签始终留在屏幕里
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    // 改名：铅笔是说动作的图形，和状态标签（对勾、圆点）不是一回事
                    Spacer(Modifier.width(6.dp))
                    RenameButton(onClick = onRename)
                    if (account.paused) {
                        Spacer(Modifier.width(6.dp))
                        AccountTag("已暂停", Ink.muted)
                    }
                    if (account.expired) {
                        Spacer(Modifier.width(6.dp))
                        AccountTag("已过期", Ink.error)
                    } else if (!account.hasCredentials) {
                        Spacer(Modifier.width(6.dp))
                        AccountTag("未登录", Ink.error)
                    }
                    // 登录快到期：到期后要重新登录，提前标出来比等签到失败强
                    val expiresAt = account.expiresAt
                    if (!account.expired && expiresAt != null) {
                        val days = daysUntilExpiry(expiresAt, System.currentTimeMillis())
                        if (days in 1..3) {
                            Spacer(Modifier.width(6.dp))
                            AccountTag("即将到期", Ink.accent)
                        }
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    account.platform.label,
                    style = NumberTiny,
                    color = Ink.muted,
                    fontSize = 11.sp,
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (account.expired || !account.hasCredentials) {
                val reloginSource = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .pressScale(reloginSource, pressedScale = 0.92f)
                        .clickable(interactionSource = reloginSource, onClick = onRelogin, role = Role.Button),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "重新登录",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.onAccent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(Ink.accent)
                            .padding(horizontal = 11.dp, vertical = 5.dp),
                    )
                }
            }
            val logoutSource = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .pressScale(logoutSource, pressedScale = 0.92f)
                    .clickable(interactionSource = logoutSource, onClick = onLogout, role = Role.Button),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "删除",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.error,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Ink.raised.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                .padding(start = 12.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "自动签到",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.ink,
                    fontSize = 13.sp,
                )
            }
            Switch(
                checked = !account.paused,
                onCheckedChange = { onTogglePause(!it) },
                enabled = !account.expired,
                colors = switchColors(),
                modifier = Modifier.semantics { contentDescription = "自动签到" },
            )
        }
    }
}

@Composable
private fun AccountTag(text: String, color: androidx.compose.ui.graphics.Color) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        fontSize = 10.sp,
        letterSpacing = 0.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.13f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}
