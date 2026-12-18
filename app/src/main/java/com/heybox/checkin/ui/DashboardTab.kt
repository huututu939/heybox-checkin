package com.heybox.checkin.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.MAX_ACCOUNTS_TOTAL
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass

/**
 * 统一签到看板：今天页的主体。
 *
 * 结构刻意从「小黑盒的主卡」改成「所有账号平铺」：
 * 上面是总进度，下面每个账号一张等重的卡。小黑盒只是其中一张，
 * B 站、贴吧的卡长得一样——用户不需要先想「我在哪个平台」。
 *
 * 一屏只有一个主动作：有待执行时「执行 N」，全部完成后变成「一键执行」重跑一遍。
 * 加平台在列表末尾，重登只出现在过期卡上。
 */
@Composable
internal fun DashboardTab(
    accounts: List<AccountEntry>,
    states: Map<AccountRef, AccountCardState>,
    runningRef: AccountRef?,
    running: Boolean,
    dayStamp: Int,
    nextText: String,
    pendingCount: Int,
    inboxUnread: Int,
    onOpenAccount: (AccountRef) -> Unit,
    onAddPlatform: () -> Unit,
    onRunAll: () -> Unit,
    onRunAllForce: () -> Unit,
    onRelogin: (AccountRef) -> Unit,
    onResume: (AccountRef) -> Unit,
    onInbox: () -> Unit,
) {
    val scroll = rememberLazyListState()
    // 进场编排：进度卡先落下，账号卡再错开上浮。
    // 这条进度由父级持有，账号卡只按自己的次序取一段——所以滑下去再滑回来
    // 不会重放动画（那时进度已经走完了）。
    val reveal = remember { Animatable(0f) }
    val scale = rememberMotionScale()
    LaunchedEffect(Unit) {
        reveal.animateTo(1f, tween(Motion.scaledMs(680, scale), easing = Motion.Ease))
    }
    // 正在跑的是谁：顶部「执行现场」要写平台和账号
    val runningEntry = remember(accounts, runningRef) {
        runningRef?.let { ref -> accounts.firstOrNull { it.ref == ref } }
    }
    // 用 LazyColumn：以前是 Column + verticalScroll，屏外的账号卡也全部组合一遍，
    // 账号一多就白花时间。列表长的时候只有看得见的那些会被组合。
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 20.dp, end = 20.dp, top = 6.dp),
        state = scroll,
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column {
                    Text(
                        "今天",
                        style = MaterialTheme.typography.headlineMedium,
                        color = Ink.ink,
                        fontSize = 22.sp,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        remember(dayStamp) { formatDay(System.currentTimeMillis()) },
                        style = NumberTiny,
                        color = Ink.muted,
                        fontSize = 11.sp,
                    )
                }
                InboxButton(unread = inboxUnread, onClick = onInbox)
            }
            Spacer(Modifier.height(14.dp))
        }

        item(key = "progress") {
            // 暂停的账号不参与进度：它今天不会跑，算进分母会出现「已完成 0/1 + 全部已完成」
            val counted = accounts.filter { states[it.ref]?.kind != AccountState.PAUSED }
            val done = counted.count { states[it.ref]?.kind == AccountState.DONE }
            // 可重跑的账号：有凭据、没暂停、登录没过期（过期的只能先重登）
            val runnable = accounts.count { it.hasCredentials && !it.paused && !it.expired }
            val actionLabel = todayActionLabel(
                running = running,
                pendingCount = pendingCount,
                runnable = runnable,
            )
            val action = when {
                actionLabel == null -> null
                pendingCount > 0 -> onRunAll
                else -> onRunAllForce
            }
            ProgressHeader(
                done = done,
                total = counted.size,
                nextText = nextText,
                actionLabel = actionLabel,
                onAction = action,
                segments = accounts.map { states[it.ref]?.kind ?: AccountState.NONE },
                running = running,
                runningLabel = runningEntry?.let { "${it.platform.label} · ${it.label}" },
                runningStage = runningEntry?.let { states[it.ref]?.subtitle.orEmpty() }.orEmpty(),
                reveal = reveal,
            )
            Spacer(Modifier.height(14.dp))
        }

        if (accounts.isEmpty()) {
            item(key = "empty") { EmptyBoard(onAddPlatform) }
        } else {
            itemsIndexed(
                items = accounts,
                key = { _, entry -> entry.ref.id },
            ) { index, entry ->
                // 已完成的卡会收矮；animateItem 让下面的卡平滑补位，而不是「跳」上来
                Column(modifier = Modifier.animateItem()) {
                    if (index > 0) Spacer(Modifier.height(10.dp))
                    val state = states[entry.ref] ?: AccountCardState(AccountState.NONE, "—")
                    AccountCard(
                        entry = entry,
                        state = state,
                        runningAny = running,
                        onClick = { onOpenAccount(entry.ref) },
                        onRelogin = { onRelogin(entry.ref) },
                        onResume = { onResume(entry.ref) },
                        reveal = reveal,
                        revealIndex = index,
                    )
                }
            }
            if (accounts.size < MAX_ACCOUNTS_TOTAL) {
                item(key = "add") {
                    Spacer(Modifier.height(2.dp))
                    AddPlatformRow(onAddPlatform)
                }
            }
        }
        // 底栏是浮在内容上面的玻璃：留白放在列表末尾（而不是列表容器的 padding），
        // 这样内容才能滑到栏底下去——那正是玻璃该有的样子。
        item(key = "tail") { Spacer(Modifier.height(TAB_BOTTOM)) }
    }
}

/**
 * 今天页右上角唯一的主动作。
 *
 * 有待执行就先跑这些；全部完成后变成「一键执行」，把所有可运行账号重跑一遍
 * （改了设置、修了某个平台之后，不用逐个进详情点执行）。
 */
internal fun todayActionLabel(running: Boolean, pendingCount: Int, runnable: Int): String? = when {
    // 正在执行时别再给按钮：重复点会起第二条串行循环，同一账号可能被跑两次
    running -> null
    pendingCount > 0 -> "执行 $pendingCount"
    runnable > 0 -> "一键执行"
    else -> null
}

/** 一个账号都还没有时的样子：只给一个入口，不堆说明。 */
@Composable
private fun EmptyBoard(onAddPlatform: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(vertical = 28.dp, horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "还没有账号",
            style = MaterialTheme.typography.titleMedium,
            color = Ink.ink,
            fontSize = 15.sp,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "加一个平台就能开始",
            style = NumberTiny,
            color = Ink.muted,
            fontSize = 12.sp,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "添加平台",
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.onInk,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            modifier = Modifier
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(999.dp))
                .background(Ink.ink)
                .clickable(onClick = onAddPlatform)
                .padding(horizontal = 18.dp, vertical = 10.dp),
        )
    }
}

/** 列表末尾的「添加平台」：虚线框，和账号卡明显不同。 */
@Composable
private fun AddPlatformRow(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(20.dp))
            .border(
                1.dp,
                Ink.muted.copy(alpha = 0.45f),
                androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
            )
            .clickable(onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("＋", style = MaterialTheme.typography.titleMedium, color = Ink.muted, fontSize = 15.sp)
        Spacer(Modifier.width(6.dp))
        Text("添加平台", style = MaterialTheme.typography.bodyMedium, color = Ink.muted, fontSize = 13.sp)
    }
}
