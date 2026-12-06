package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AccountSummary
import com.heybox.checkin.data.MAX_ACCOUNTS
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass

/**
 * 账号管理二级页：最多两个账号，切换、改备注、重新登录、退出都在这里。
 * 今日页头部那个 chip 只负责快速切换，完整的账号操作走这一页。
 */
@Composable
internal fun AccountScreen(
    accounts: List<AccountSummary>,
    activeSlot: Int,
    onBack: () -> Unit,
    onSwitch: (Int) -> Unit,
    onAdd: () -> Unit,
    onRename: (Int, String) -> Unit,
    onRelogin: (Int) -> Unit,
    onTogglePause: (Int, Boolean) -> Unit,
    onLogout: () -> Unit,
) {
    BackHandler { onBack() }
    var renameTarget by remember { mutableStateOf<AccountSummary?>(null) }
    var renameText by remember { mutableStateOf("") }
    var askLogout by remember { mutableStateOf(false) }
    val current = accounts.firstOrNull { it.slot == activeSlot } ?: accounts.firstOrNull()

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
        Text("账号", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
        Spacer(Modifier.height(3.dp))
        Text(
            "最多两个账号，各自每天自动签到；今日页和记录页跟随当前账号。",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.5.sp,
        )

        Spacer(Modifier.height(16.dp))
        accounts.sortedBy { it.slot }.forEach { account ->
            AccountCard(
                account = account,
                onSwitch = { onSwitch(account.slot) },
                onRename = {
                    renameTarget = account
                    renameText = account.alias
                },
                onRelogin = { onRelogin(account.slot) },
                onTogglePause = { paused -> onTogglePause(account.slot, paused) },
            )
            Spacer(Modifier.height(10.dp))
        }

        if (accounts.size < MAX_ACCOUNTS) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .glass(RoundedCornerShape(18.dp), raised = false)
                    .clickable(onClick = onAdd)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("＋", style = MaterialTheme.typography.headlineSmall, color = Ink.accent, fontSize = 18.sp)
                Spacer(Modifier.height(0.dp))
                Text(
                    "添加账号",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.accent,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }

        if (current != null) {
            Spacer(Modifier.height(18.dp))
            Text(
                if (accounts.size > 1) "退出当前账号" else "退出登录",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.error,
                fontSize = 12.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { askLogout = true }
                    .padding(horizontal = 4.dp, vertical = 6.dp),
            )
        }

        Spacer(Modifier.height(30.dp))
    }

    renameTarget?.let { target ->
        GlassDialog(onDismissRequest = { renameTarget = null }) {
            DialogTitle("账号备注")
            Spacer(Modifier.height(8.dp))
            DialogBody("给这个账号起个好认的名字，比如「大号」「小号」。")
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = renameText,
                onValueChange = { renameText = it.take(20) },
                singleLine = true,
                placeholder = {
                    Text("最多 20 个字", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
                },
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Ink.raised,
                    unfocusedContainerColor = Ink.raised,
                    focusedBorderColor = Ink.accent,
                    unfocusedBorderColor = Ink.line,
                    focusedTextColor = Ink.ink,
                    unfocusedTextColor = Ink.ink,
                    cursorColor = Ink.accent,
                ),
                textStyle = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth(),
            )
            DialogActions(
                primary = "保存",
                onPrimary = {
                    onRename(target.slot, renameText)
                    renameTarget = null
                },
                secondary = "取消",
                onSecondary = { renameTarget = null },
            )
        }
    }

    if (askLogout) {
        GlassDialog(onDismissRequest = { askLogout = false }) {
            DialogTitle(if (accounts.size > 1) "退出这个账号？" else "退出登录？")
            Spacer(Modifier.height(10.dp))
            DialogBody(
                if (accounts.size > 1) {
                    "只会退出当前账号：它的登录态、签到历史和排程会一起清掉，另一个账号继续自动签到。"
                } else {
                    "会清掉登录态、签到历史和排程，自动签到也会停下；重新登录后要再设一次。"
                },
            )
            DialogActions(
                primary = "退出",
                onPrimary = {
                    askLogout = false
                    onLogout()
                },
                secondary = "取消",
                onSecondary = { askLogout = false },
                danger = true,
            )
        }
    }
}

@Composable
private fun AccountCard(
    account: AccountSummary,
    onSwitch: () -> Unit,
    onRename: () -> Unit,
    onRelogin: () -> Unit,
    onTogglePause: (Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(RoundedCornerShape(20.dp), raised = false)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        account.alias,
                        style = MaterialTheme.typography.headlineSmall,
                        color = Ink.ink,
                        fontWeight = FontWeight.Medium,
                    )
                    if (account.current) {
                        Spacer(Modifier.width(6.dp))
                        AccountTag("当前", Ink.accent)
                    }
                    if (account.paused) {
                        Spacer(Modifier.width(6.dp))
                        AccountTag("已暂停", Ink.muted)
                    }
                    if (account.expired) {
                        Spacer(Modifier.width(6.dp))
                        AccountTag("已过期", Ink.error)
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text("heybox_id ${account.heyboxId}", style = NumberTiny, color = Ink.muted)
            }
            if (!account.current) {
                Text(
                    "切到",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.accent,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onSwitch)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(
                "改备注",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.5.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onRename)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            )
            if (account.expired) {
                Text(
                    "重新登录",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.error,
                    fontSize = 11.5.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onRelogin)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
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
                    fontSize = 12.5.sp,
                )
                Text(
                    "暂停后不再自动签到和分享，不影响另一个账号",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 10.5.sp,
                )
            }
            Switch(
                checked = !account.paused,
                onCheckedChange = { onTogglePause(!it) },
                colors = switchColors(),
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
        fontSize = 9.5.sp,
        letterSpacing = 0.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.13f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}