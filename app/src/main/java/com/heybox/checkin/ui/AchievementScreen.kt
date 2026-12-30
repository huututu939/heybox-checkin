package com.heybox.checkin.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.heybox.checkin.data.ACHIEVEMENTS
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AchievementEngine
import com.heybox.checkin.data.AchievementGroup
import com.heybox.checkin.data.AchievementSnapshot
import com.heybox.checkin.data.AchievementState
import com.heybox.checkin.data.AchievementStore
import com.heybox.checkin.data.AchievementStored
import com.heybox.checkin.data.AnnualSummary
import com.heybox.checkin.data.AnnualTier
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.buildCurrentAnnualReport
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberStyle
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 成就页：总览 + 接下来目标 + 分类筛选 + 2 列收藏卡。
 *
 * 进度在 IO 线程从全部账号的 365 天历史算一次；页面只是渲染结果。
 */
@Composable
internal fun AchievementScreen(
    accounts: List<AccountEntry>,
    dayStamp: Int,
    refreshTick: Int,
    previewHistory: Map<Platform, List<RunRecord>>? = null,
    onBack: () -> Unit,
    onOpenAnnualReport: (Int) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val histories by rememberAccountHistories(accounts, dayStamp, refreshTick, previewHistory)
    val store = remember { AchievementStore(context) }
    var storeRevision by remember { mutableStateOf(0) }
    val snapshot by produceState<AchievementSnapshot?>(null, histories, accounts, refreshTick, storeRevision) {
        value = withContext(Dispatchers.Default) {
            AchievementEngine.evaluate(
                accounts = accounts,
                histories = histories,
                alreadyUnlocked = store.stored().unlockedAt,
            )
        }
    }
    val stored by produceState<AchievementStored?>(initialValue = null, refreshTick, storeRevision) {
        value = withContext(Dispatchers.IO) { store.stored() }
    }
    val annual by produceState<AnnualSummary?>(null, histories, accounts) {
        value = withContext(Dispatchers.Default) {
            buildCurrentAnnualReport(accounts, histories)
        }
    }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = snapshot?.states?.firstOrNull { it.def.id == selectedId }
    val newIds = remember(stored) {
        val data = stored ?: return@remember emptySet<String>()
        data.unlockedAt.keys.filter { it !in data.seen }.toSet()
    }

    LaunchedEffect(snapshot) {
        val snap = snapshot ?: return@LaunchedEffect
        val newly = withContext(Dispatchers.IO) {
            store.update(snap.states)
        }
        // 第一次看到历史成就时把解锁时间补进 state，卡片才能显示日期而不是只写「已解锁」
        if (newly.isNotEmpty()) storeRevision++
    }
    // 不在打开页面的瞬间就把新解锁标成已读：先让卡片把「新」点显示出来，离开页面再记已读
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            runCatching { store.markAllSeen() }
        }
    }
    androidx.activity.compose.BackHandler {
        if (selected != null) selectedId = null else onBack()
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val scale = if (selected == null) 1f else 0.985f
                    scaleX = scale
                    scaleY = scale
                }
                .then(if (selected == null) Modifier else Modifier.blur(8.dp))
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(8.dp))
            TextButton(
                onClick = onBack,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
            ) {
                Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
            }
            Spacer(Modifier.height(4.dp))
            Text("成就", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
            Text(
                "你和盒签一起攒下的勋章。",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.5.sp,
            )
            Spacer(Modifier.height(12.dp))

            val snap = snapshot
            if (snap == null) {
                Text("正在整理勋章…", color = Ink.muted, fontSize = 12.sp)
            } else {
                AchievementOverviewCard(snap)
                Spacer(Modifier.height(10.dp))
                AchievementNextUp(snap.states) { selectedId = it }
                annual?.let {
                    Spacer(Modifier.height(10.dp))
                    AnnualEntryCard(it) { onOpenAnnualReport(it.year) }
                }
                Spacer(Modifier.height(12.dp))
                AchievementFilterRow(filter) { filter = it }
                Spacer(Modifier.height(4.dp))
                AchievementGroups(
                    snapshot = snap,
                    filter = filter,
                    newIds = newIds,
                    onSelect = { selectedId = it },
                )
                Spacer(Modifier.height(14.dp))
                val shareSource = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .pressScale(shareSource, pressedScale = 0.97f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Ink.ink)
                        .clickable(interactionSource = shareSource, role = Role.Button) {
                            AchievementPoster.share(context, snap.states)
                        }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "分享成就长图",
                        color = Ink.onInk,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Spacer(Modifier.height(30.dp))
        }

        if (selected != null) {
            AchievementDetailOverlay(
                state = selected,
                onDismiss = { selectedId = null },
            )
        }
    }
}

@Composable
private fun AchievementOverviewCard(snapshot: AchievementSnapshot) {
    val total = snapshot.states.size
    val done = snapshot.unlockedCount
    val rank = achievementRank(done)
    Column(
        Modifier
            .fillMaxWidth()
            .glass(24.dp)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Row(verticalAlignment = Alignment.Bottom) {
                OdometerNumber(
                    value = done,
                    style = NumberStyle,
                    color = Ink.ink,
                    fontSize = 34.sp,
                )
                Text(
                    " / $total 张",
                    color = Ink.muted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Text(rank.first, color = Ink.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(rank.second, color = Ink.muted, fontSize = 9.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Ink.raised),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(if (total == 0) 0f else done.toFloat() / total)
                    .height(5.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Ink.accent),
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("已收集 $done 张", color = Ink.muted, fontSize = 9.5.sp)
            Text("还有 ${total - done} 张等你", color = Ink.muted, fontSize = 9.5.sp)
        }
    }
}

@Composable
private fun AchievementNextUp(states: List<AchievementState>, onClick: (String) -> Unit) {
    val next = states
        .filter { !it.unlocked && !it.def.hidden }
        .maxByOrNull { if (it.def.target == 0) 0f else it.progress.toFloat() / it.def.target }
        ?: states.firstOrNull { !it.unlocked && !it.def.hidden }
        ?: return
    val fraction = if (next.def.target == 0) 0f
    else (next.progress.toFloat() / next.def.target).coerceIn(0f, 1f)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Ink.accent.copy(alpha = 0.05f))
            .border(1.dp, Ink.accent.copy(alpha = 0.18f), RoundedCornerShape(20.dp))
            .clickable { onClick(next.def.id) }
            .padding(13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(50.dp)
                .clip(CircleShape)
                .background(Ink.raised),
            contentAlignment = Alignment.Center,
        ) {
            AchievementSeal(next, size = 40.dp)
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text("接下来", color = Ink.accent, fontSize = 8.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Spacer(Modifier.height(3.dp))
            Text(next.def.title, color = Ink.ink, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
            Text(
                "还差 ${(next.def.target - next.progress).coerceAtLeast(0)} 天 / 步",
                color = Ink.muted,
                fontSize = 9.5.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
            Spacer(Modifier.height(7.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Ink.raised),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction)
                        .height(3.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Ink.accent),
                )
            }
        }
        Text(
            "${(fraction * 100).toInt()}%",
            color = Ink.accent,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
        )
    }
}

@Composable
private fun AnnualEntryCard(summary: AnnualSummary, onClick: () -> Unit) {
    val gold = annualGold()
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.98f)
            .clip(RoundedCornerShape(20.dp))
            .background(gold.copy(alpha = 0.06f))
            .border(1.dp, gold.copy(alpha = 0.25f), RoundedCornerShape(20.dp))
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .padding(13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(46.dp)
                .clip(CircleShape)
                .background(gold.copy(alpha = 0.10f))
                .border(2.dp, gold, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "${summary.year}",
                color = gold,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("${summary.year} 年度报告", color = Ink.ink, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
            Text(
                if (summary.tier == AnnualTier.NONE) "进行中 · 已签到 ${summary.signedDays} 天 · 点开看这一年"
                else "${summary.tier.label}章 · 已签到 ${summary.signedDays} 天 · 点开看这一年",
                color = Ink.muted,
                fontSize = 9.5.sp,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        Text("›", color = Ink.muted, fontSize = 20.sp)
    }
}

@Composable
private fun AchievementFilterRow(selected: String?, onSelect: (String?) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip("全部", selected == null, { onSelect(null) })
        AchievementGroup.entries.forEach { group ->
            FilterChip(group.label, selected == group.name, { onSelect(group.name) })
        }
    }
}

@Composable
private fun AchievementGroups(
    snapshot: AchievementSnapshot,
    filter: String?,
    newIds: Set<String>,
    onSelect: (String) -> Unit,
) {
    val selectedGroup = filter?.let { name -> AchievementGroup.entries.firstOrNull { it.name == name } }
    val groups = selectedGroup?.let { listOf(it) } ?: AchievementGroup.entries
    groups.forEach { group ->
        val list = snapshot.states.filter { it.def.group == group }
        val count = list.count { it.unlocked }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(group.tint()))
            Spacer(Modifier.width(7.dp))
            Text(group.label, color = Ink.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(7.dp))
            Text("$count / ${list.size}", color = Ink.muted, fontSize = 9.5.sp)
        }
        list.chunked(2).forEach { pair ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                pair.forEach { state ->
                    AchievementCard(
                        state = state,
                        index = ACHIEVEMENTS.indexOfFirst { it.id == state.def.id },
                        isNew = state.def.id in newIds,
                        modifier = Modifier.weight(1f),
                        onClick = { onSelect(state.def.id) },
                    )
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun AchievementDetailOverlay(
    state: AchievementState,
    onDismiss: () -> Unit,
) {
    val motion = rememberMotionScale()
    val appear = remember { Animatable(if (motion <= 0f) 1f else 0f) }
    LaunchedEffect(state.def.id) {
        if (motion <= 0f) appear.snapTo(1f)
        else {
            appear.snapTo(0f)
            appear.animateTo(1f, MotionToken.Sheet.spec(motion))
        }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.32f * appear.value))
                .clickable(onClick = onDismiss)
                .padding(horizontal = 24.dp, vertical = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 330.dp)
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState())
                    .graphicsLayer {
                        scaleX = 0.82f + 0.18f * appear.value
                        scaleY = 0.82f + 0.18f * appear.value
                        alpha = appear.value
                    }
                    .clip(RoundedCornerShape(26.dp))
                    .background(Ink.surface)
                    .border(1.dp, Ink.line, RoundedCornerShape(26.dp))
                    // 必须用启用态的点击吃掉卡片上的点击；enabled=false 不消费事件，
                    // 点卡片正文会穿透到外层遮罩，把弹窗关掉
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {}
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(state.def.group.tint().copy(alpha = 0.10f))
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(5.dp).clip(CircleShape).background(state.def.group.tint()))
                        Spacer(Modifier.width(5.dp))
                        Text(state.def.group.label, color = state.def.group.tint(), fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                        Text("关闭", color = Ink.muted, fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                AchievementSeal(state, size = 96.dp)
                Spacer(Modifier.height(9.dp))
                Text(
                    if (state.def.hidden && !state.unlocked) "???" else state.def.title,
                    color = Ink.ink,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Text(
                    if (state.def.hidden && !state.unlocked) "隐藏成就" else state.def.description,
                    color = Ink.muted,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp),
                )
                Spacer(Modifier.height(13.dp))
                AchievementMilestones(state)
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("总进度", color = Ink.muted, fontSize = 9.sp)
                    Text(
                        if (state.def.hidden && !state.unlocked) "???"
                        else "${state.progress} / ${state.def.target}",
                        color = Ink.ink,
                        fontSize = 9.sp,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Ink.raised),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(
                                if (state.def.target == 0) 0f
                                else (state.progress.toFloat() / state.def.target).coerceIn(0f, 1f),
                            )
                            .height(4.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(state.def.group.tint()),
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    when {
                        state.unlocked && state.achievedAt != null ->
                            "解锁于 ${formatAchievementDate(state.achievedAt)}"
                        state.unlocked -> "已达成"
                        state.def.hidden -> "还没被发现"
                        state.progress > 0 -> "还差 ${(state.def.target - state.progress).coerceAtLeast(0)}"
                        else -> "尚未开始"
                    },
                    color = Ink.muted,
                    fontSize = 9.5.sp,
                )
            }
        }
    }
}

@Composable
private fun AchievementMilestones(state: AchievementState) {
    val marks = when {
        state.def.target <= 1 -> listOf(1)
        state.def.group == AchievementGroup.PERSIST ->
            (listOf(7, 15, 30, 100).filter { it < state.def.target } + state.def.target).distinct().sorted()
        else -> listOf(1, (state.def.target / 2).coerceAtLeast(1), state.def.target).distinct().sorted()
    }
    Column(Modifier.fillMaxWidth()) {
        marks.forEachIndexed { index, mark ->
            val done = state.progress >= mark
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(if (done) Ink.success.copy(alpha = 0.14f) else Ink.raised),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (done) "✓" else "${index + 1}",
                        color = if (done) Ink.success else Ink.muted,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    if (state.def.group == AchievementGroup.PERSIST) "$mark 天" else "阶段 ${index + 1}",
                    color = Ink.ink,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    if (done) "已完成" else "未达成",
                    color = Ink.muted,
                    fontSize = 8.5.sp,
                )
            }
        }
    }
}

private fun achievementRank(done: Int): Pair<String, String> = when {
    done >= 30 -> "传奇" to "这座墙已经快被你收集完了"
    done >= 25 -> "老手" to "再收集 ${30 - done} 张到「传奇」"
    done >= 18 -> "达人" to "再收集 ${25 - done} 张到「老手」"
    done >= 10 -> "常客" to "再收集 ${18 - done} 张到「达人」"
    done >= 5 -> "入门" to "再收集 ${10 - done} 张到「常客」"
    else -> "初见" to "再收集 ${5 - done} 张到「入门」"
}
