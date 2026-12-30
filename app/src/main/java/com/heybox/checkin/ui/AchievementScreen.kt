package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.heybox.checkin.data.ACHIEVEMENTS
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AchievementEngine
import com.heybox.checkin.data.AchievementGroup
import com.heybox.checkin.data.AchievementRarity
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
import com.heybox.checkin.ui.theme.glass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 成就页：总览 + 展示台 + 稀有度统计 + 接下来目标 + 分类筛选 + 2 列收藏卡。
 *
 * 进度在 IO 线程从全部账号的 365 天历史算一次；页面只是渲染结果。
 * 66 张带 Canvas 勋章的卡片放在 LazyVerticalGrid 里，一次只组合可见部分。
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
    val scope = rememberCoroutineScope()
    var storeRevision by remember { mutableStateOf(0) }
    val stored by produceState<AchievementStored?>(initialValue = null, refreshTick, storeRevision) {
        value = withContext(Dispatchers.IO) { store.stored() }
    }
    val snapshot by produceState<AchievementSnapshot?>(null, histories, accounts, refreshTick, storeRevision) {
        val data = withContext(Dispatchers.IO) { store.stored() }
        value = withContext(Dispatchers.Default) {
            AchievementEngine.evaluate(
                accounts = accounts,
                histories = histories,
                alreadyUnlocked = data.unlockedAt,
                counters = data.counters,
            )
        }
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
    val backfillCount = stored?.backfillCount ?: 0

    LaunchedEffect(snapshot) {
        val snap = snapshot ?: return@LaunchedEffect
        val update = withContext(Dispatchers.IO) {
            store.updateDetailed(snap.states)
        }
        // 第一次看到历史成就时把解锁时间补进 state，卡片才能显示日期而不是只写「已解锁」；
        // 升级补发也要刷新一次，成就页顶部的「历史补发 N 枚」才会冒出来。
        if (update.newly.isNotEmpty() || update.backfilled > 0) storeRevision++
    }
    // 不在打开页面的瞬间就把新解锁标成已读：先让卡片把「新」点显示出来，离开页面再记已读
    DisposableEffect(Unit) {
        onDispose {
            runCatching { store.markAllSeen() }
        }
    }
    BackHandler {
        if (selected != null) selectedId = null else onBack()
    }

    val orderOf = remember { ACHIEVEMENTS.withIndex().associate { it.value.id to it.index } }
    // 大字号下两列会挤到需要省略标题，改成单列让勋章卡保持可读
    val gridColumns = if (LocalDensity.current.fontScale > 1.5f) 1 else 2
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(gridColumns),
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val scale = if (selected == null) 1f else 0.985f
                    scaleX = scale
                    scaleY = scale
                }
                .then(if (selected == null) Modifier else Modifier.blur(8.dp))
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 30.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "header") {
                Column(Modifier.fillMaxWidth()) {
                    TextButton(
                        onClick = onBack,
                        contentPadding = PaddingValues(0.dp),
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
                }
            }
            if (backfillCount > 0) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "backfill") {
                    AchievementBackfillBanner(
                        count = backfillCount,
                        onAccept = {
                            scope.launch {
                                withContext(Dispatchers.IO) { store.consumeBackfill() }
                                storeRevision++
                            }
                        },
                    )
                }
            }
            val snap = snapshot
            if (snap == null) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "loading") {
                    Text("正在整理勋章…", color = Ink.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                }
            } else {
                item(span = { GridItemSpan(maxLineSpan) }, key = "overview") {
                    AchievementOverviewCard(snap)
                }
                item(span = { GridItemSpan(maxLineSpan) }, key = "showcase") {
                    AchievementShowcase(snap.states) { selectedId = it }
                }
                item(span = { GridItemSpan(maxLineSpan) }, key = "rarity") {
                    AchievementRarityStats(snap.states)
                }
                item(span = { GridItemSpan(maxLineSpan) }, key = "next") {
                    AchievementNextUp(snap.states) { selectedId = it }
                }
                annual?.let {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "annual") {
                        AnnualEntryCard(it) { onOpenAnnualReport(it.year) }
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }, key = "filter") {
                    AchievementFilterRow(filter) { filter = it }
                }
                val selectedGroup = filter?.let { name ->
                    AchievementGroup.entries.firstOrNull { it.name == name }
                }
                val groups = selectedGroup?.let { listOf(it) } ?: AchievementGroup.entries
                groups.forEach { group ->
                    val list = snap.states.filter { it.def.group == group }
                    val count = list.count { it.unlocked }
                    item(span = { GridItemSpan(maxLineSpan) }, key = "g-${group.name}") {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(group.tint()))
                            Spacer(Modifier.width(7.dp))
                            Text(group.label, color = Ink.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.width(7.dp))
                            Text("$count / ${list.size}", color = Ink.muted, fontSize = 9.5.sp)
                        }
                    }
                    items(
                        items = list,
                        key = { state -> state.def.id },
                        span = { GridItemSpan(1) },
                    ) { state ->
                        AchievementCard(
                            state = state,
                            index = orderOf[state.def.id] ?: 0,
                            isNew = state.def.id in newIds,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { selectedId = state.def.id },
                        )
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }, key = "share") {
                    val shareSource = remember { MutableInteractionSource() }
                    Spacer(Modifier.height(4.dp))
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
            }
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
private fun AchievementBackfillBanner(count: Int, onAccept: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Ink.accent.copy(alpha = 0.08f))
            .border(1.dp, Ink.accent.copy(alpha = 0.22f), RoundedCornerShape(16.dp))
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("↺", color = Ink.accent, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "按过去 365 天记录补发 $count 枚勋章",
                color = Ink.ink,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "静默入账，不逐条弹庆祝",
                color = Ink.muted,
                fontSize = 9.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.width(8.dp))
        val source = remember { MutableInteractionSource() }
        Box(
            Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(Ink.accent)
                .clickable(interactionSource = source, role = Role.Button, onClick = onAccept)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text("收下", color = Ink.onAccent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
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
            Column(
                modifier = Modifier
                    .padding(start = 6.dp)
                    .widthIn(max = 150.dp),
                horizontalAlignment = Alignment.End,
            ) {
                Text(rank.first, color = Ink.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(
                    rank.second,
                    color = Ink.muted,
                    fontSize = 9.sp,
                    textAlign = TextAlign.End,
                    maxLines = 2,
                )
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
private fun AchievementShowcase(states: List<AchievementState>, onSelect: (String) -> Unit) {
    val top = remember(states) {
        states.filter { it.unlocked }
            .sortedWith(
                compareByDescending<AchievementState> { it.def.rarity.ordinal }
                    .thenByDescending { it.achievedAt ?: 0L }
                    .thenBy { state -> ACHIEVEMENTS.indexOfFirst { it.id == state.def.id } },
            )
            .take(3)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(
                Brush.verticalGradient(
                    listOf(
                        Ink.accent.copy(alpha = 0.09f),
                        MaterialTheme.colorScheme.surface,
                    ),
                ),
            )
            .border(1.dp, Ink.accent.copy(alpha = 0.20f), RoundedCornerShape(22.dp))
            .padding(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("勋章展示台", color = Ink.ink, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Text("稀有度优先 · 最近解锁", color = Ink.muted, fontSize = 8.5.sp)
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            if (top.isEmpty()) {
                repeat(3) { EmptyShowcaseSlot(Modifier.weight(1f)) }
            } else {
                top.forEachIndexed { index, state ->
                    ShowcaseItem(
                        state = state,
                        lead = index == 0,
                        modifier = Modifier.weight(1f),
                        onClick = { onSelect(state.def.id) },
                    )
                }
                repeat(3 - top.size) { EmptyShowcaseSlot(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun ShowcaseItem(
    state: AchievementState,
    lead: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val gold = state.def.rarity == AchievementRarity.LEGEND
    Column(
        modifier = modifier
            .pressScale(source, pressedScale = 0.95f)
            .clip(RoundedCornerShape(14.dp))
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier.height(76.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (gold) {
                Box(
                    Modifier
                        .size(if (lead) 74.dp else 62.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                listOf(annualGold().copy(alpha = 0.28f), Color.Transparent),
                            ),
                        ),
                )
            }
            AchievementSeal(
                state = state,
                size = if (lead) 64.dp else 54.dp,
                shine = true,
            )
        }
        Text(
            state.def.title,
            color = Ink.ink,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            state.def.rarity.label,
            color = Ink.muted,
            fontSize = 7.5.sp,
            modifier = Modifier.padding(top = 1.dp),
        )
    }
}

@Composable
private fun EmptyShowcaseSlot(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier.height(76.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(Ink.raised.copy(alpha = 0.65f))
                    .border(1.dp, Ink.line, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text("?", color = Ink.muted.copy(alpha = 0.55f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }
        Text("尚未点亮", color = Ink.muted, fontSize = 8.5.sp)
        Text(" ", color = Ink.muted, fontSize = 7.5.sp)
    }
}

@Composable
private fun AchievementRarityStats(states: List<AchievementState>) {
    val largeFont = LocalDensity.current.fontScale > 1.3f
    val columns = if (largeFont) 2 else 4
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AchievementRarity.entries.chunked(columns).forEach { row ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                row.forEach { rarity ->
                    val all = states.filter { it.def.rarity == rarity }
                    val done = all.count { it.unlocked }
                    val color = rarityTint(rarity)
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(13.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(1.dp, Ink.line, RoundedCornerShape(13.dp))
                            .padding(horizontal = 7.dp, vertical = 6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(5.dp).clip(CircleShape).background(color))
                            Spacer(Modifier.width(4.dp))
                            Text(rarity.label, color = Ink.muted, fontSize = 8.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                        Text(
                            "$done / ${all.size}",
                            color = Ink.ink,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                if (row.size < columns) {
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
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
    val largeFont = LocalDensity.current.fontScale > 1.3f
    val yearSize = if (largeFont) 56.dp else 46.dp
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
                .size(yearSize)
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
                maxLines = 1,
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
            .padding(top = 1.dp)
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
    val def = state.def
    val hidden = def.hidden && !state.unlocked
    val tint = def.group.tint()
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
                    .heightIn(max = 640.dp)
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
                            .background(tint.copy(alpha = 0.10f))
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(5.dp).clip(CircleShape).background(tint))
                        Spacer(Modifier.width(5.dp))
                        Text(def.group.label, color = tint, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(6.dp))
                    RarityPill(rarity = def.rarity, hidden = hidden)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss, contentPadding = PaddingValues(0.dp)) {
                        Text("关闭", color = Ink.muted, fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .size(168.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    listOf(tint.copy(alpha = 0.18f), Color.Transparent),
                                ),
                            ),
                    )
                    AchievementSeal(state, size = 112.dp, shine = true)
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    if (hidden) "???" else def.title,
                    color = Ink.ink,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Text(
                    if (hidden) "稀有度会在解锁后揭晓" else "${def.rarity.label}勋章",
                    color = Ink.muted,
                    fontSize = 9.sp,
                    modifier = Modifier.padding(top = 3.dp),
                )
                Text(
                    if (hidden) (def.hint ?: "隐藏成就") else def.description,
                    color = Ink.muted,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp),
                )
                if (hidden && def.hint != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "线索 · 解锁后显示完整条件",
                        color = Ink.muted,
                        fontSize = 9.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .border(1.dp, Ink.line, RoundedCornerShape(999.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.height(13.dp))
                if (!hidden) AchievementMilestones(state)
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("总进度", color = Ink.muted, fontSize = 9.sp)
                    Text(
                        if (hidden) "???" else "${state.progress} / ${def.target}",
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
                                if (hidden || def.target == 0) 0f
                                else (state.progress.toFloat() / def.target).coerceIn(0f, 1f),
                            )
                            .height(4.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(tint),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    when {
                        state.unlocked && state.achievedAt != null ->
                            "解锁于 ${formatAchievementDate(state.achievedAt)}"
                        state.unlocked -> "已达成"
                        hidden -> "还没被发现"
                        state.progress > 0 -> "还差 ${(def.target - state.progress).coerceAtLeast(0)}"
                        else -> "尚未开始"
                    },
                    color = Ink.muted,
                    fontSize = 9.5.sp,
                )
                Spacer(Modifier.height(10.dp))
                val doneSource = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(999.dp))
                        .background(Ink.ink)
                        .clickable(interactionSource = doneSource, role = Role.Button, onClick = onDismiss)
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (state.unlocked) "知道了" else "收下线索",
                        color = Ink.onInk,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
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
    done >= 56 -> "传奇" to "这座墙已经快被你收集完了"
    done >= 45 -> "老手" to "再收集 ${56 - done} 张到「传奇」"
    done >= 30 -> "达人" to "再收集 ${45 - done} 张到「老手」"
    done >= 15 -> "常客" to "再收集 ${30 - done} 张到「达人」"
    done >= 5 -> "入门" to "再收集 ${15 - done} 张到「常客」"
    else -> "初见" to "再收集 ${5 - done} 张到「入门」"
}
