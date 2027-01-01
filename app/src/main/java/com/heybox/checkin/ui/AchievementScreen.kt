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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
import com.heybox.checkin.ui.theme.AppRadius
import com.heybox.checkin.ui.theme.AppType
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
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 30.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "header") {
                Column(Modifier.fillMaxWidth()) {
                    BackCircleButton(onBack = onBack)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "成就",
                        style = AppType.pageTitle,
                        color = Ink.ink,
                        modifier = Modifier.padding(start = 2.dp),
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
                    Text(
                        "正在整理勋章…",
                        style = AppType.note,
                        color = Ink.ink2,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            } else {
                item(span = { GridItemSpan(maxLineSpan) }, key = "overview") {
                    AchievementOverviewCard(snap)
                }
                // 0 解锁时不铺三个「尚未点亮」空槽，把首屏留给卡墙；有解锁后再出现
                if (snap.states.any { it.unlocked }) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "showcase") {
                        AchievementShowcase(snap.states) { selectedId = it }
                    }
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
                                .padding(top = 4.dp, start = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(group.tint()))
                            Spacer(Modifier.width(7.dp))
                            Text(
                                group.label,
                                style = AppType.sectionLabel,
                                color = Ink.ink2,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "$count / ${list.size}",
                                style = AppType.caption.copy(fontFeatureSettings = "tnum"),
                                color = Ink.ink2,
                            )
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
                    Spacer(Modifier.height(4.dp))
                    GlowButton(
                        text = "分享成就长图",
                        onClick = { AchievementPoster.share(context, snap.states) },
                    )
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
            .glass(AppRadius.Panel, raised = true)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("↺", color = Ink.accentText, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "按过去 365 天记录补发 $count 枚勋章",
                style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                color = Ink.ink,
            )
            Text(
                "静默入账，不逐条弹庆祝",
                style = AppType.caption,
                color = Ink.ink2,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.width(8.dp))
        val source = remember { MutableInteractionSource() }
        Box(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .pressScale(source, pressedScale = 0.94f)
                .clip(RoundedCornerShape(percent = 50))
                .background(Ink.glow)
                .clickable(interactionSource = source, role = Role.Button, onClick = onAccept)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "收下",
                style = AppType.toolbarPill.copy(fontSize = 13.sp, lineHeight = 16.sp),
                color = Ink.onGlow,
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
            .glass(AppRadius.Hero, raised = true)
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Row(verticalAlignment = Alignment.Bottom) {
                OdometerNumber(
                    value = done,
                    style = AppType.panelNumber,
                    color = Ink.ink,
                    fontSize = 64.sp,
                )
                Text(
                    " / $total 张",
                    style = AppType.rowSub,
                    color = Ink.ink2,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            Column(
                modifier = Modifier
                    .padding(start = 6.dp)
                    .widthIn(max = 150.dp),
                horizontalAlignment = Alignment.End,
            ) {
                Text(rank.first, style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = Ink.accentText)
                Text(
                    rank.second,
                    style = AppType.caption,
                    color = Ink.ink2,
                    textAlign = TextAlign.End,
                    maxLines = 2,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Ink.well),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(if (total == 0) 0f else done.toFloat() / total)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Ink.tint),
            )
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
            .glass(AppRadius.Panel, raised = true)
            .padding(14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("勋章展示台", style = AppType.sectionLabel, color = Ink.ink2)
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
            style = AppType.rowSub.copy(fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
            color = Ink.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            state.def.rarity.label,
            style = AppType.caption,
            color = Ink.ink2,
            fontSize = 10.sp,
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
                    .background(Ink.well.copy(alpha = 0.7f))
                    .border(1.dp, Ink.hairline, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text("?", color = Ink.ink2, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Text("尚未点亮", style = AppType.caption, color = Ink.ink2, fontSize = 10.sp)
        Text(" ", style = AppType.caption, color = Ink.ink2, fontSize = 10.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AchievementNextUp(states: List<AchievementState>, onClick: (String) -> Unit) {
    val next = states
        .filter { !it.unlocked && !it.def.hidden }
        .maxByOrNull { if (it.def.target == 0) 0f else it.progress.toFloat() / it.def.target }
        ?: states.firstOrNull { !it.unlocked && !it.def.hidden }
        ?: return
    val fraction = if (next.def.target == 0) 0f
    else (next.progress.toFloat() / next.def.target).coerceIn(0f, 1f)
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.985f)
            .glass(AppRadius.Panel, raised = true)
            .clickable(interactionSource = source, role = Role.Button) { onClick(next.def.id) }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(50.dp)
                .clip(CircleShape)
                .background(Ink.well),
            contentAlignment = Alignment.Center,
        ) {
            AchievementSeal(next, size = 40.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("接下来", style = AppType.caption.copy(fontWeight = FontWeight.SemiBold), color = Ink.accentText)
            Spacer(Modifier.height(2.dp))
            Text(
                next.def.title,
                style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                color = Ink.ink,
            )
            Text(
                "还差 ${(next.def.target - next.progress).coerceAtLeast(0)} 天 / 步",
                style = AppType.rowSub,
                color = Ink.ink2,
                modifier = Modifier.padding(top = 2.dp),
            )
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Ink.well),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Ink.tint),
                )
            }
        }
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
            .pressScale(source, pressedScale = 0.985f)
            .glass(AppRadius.Panel, raised = true)
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(yearSize)
                .clip(CircleShape)
                .background(Ink.glow.copy(alpha = 0.32f))
                .border(2.dp, gold, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "${summary.year}",
                style = AppType.caption.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                color = Ink.ink,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${summary.year} 年度报告",
                style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                color = Ink.ink,
            )
            Text(
                if (summary.tier == AnnualTier.NONE) "进行中 · 已签到 ${summary.signedDays} 天"
                else "${summary.tier.label}章 · 已签到 ${summary.signedDays} 天",
                style = AppType.rowSub,
                color = Ink.ink2,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        ChevronIcon(Modifier.size(13.dp), color = Ink.ink2, strokeWidth = 1.8.dp)
    }
}

@Composable
private fun AchievementFilterRow(selected: String?, onSelect: (String?) -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(top = 1.dp)
            .rightEdgeFade(Ink.canvas, 28.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(end = 28.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip("全部", selected == null, { onSelect(null) })
            AchievementGroup.entries.forEach { group ->
                FilterChip(group.label, selected == group.name, { onSelect(group.name) })
            }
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
                    .glass(AppRadius.Hero, raised = true)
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
                            .clip(RoundedCornerShape(percent = 50))
                            .background(Ink.well)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(5.dp).clip(CircleShape).background(tint))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            def.group.label,
                            style = AppType.caption.copy(fontWeight = FontWeight.Medium),
                            color = Ink.ink2,
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    RarityPill(rarity = def.rarity, hidden = hidden)
                    Spacer(Modifier.weight(1f))
                    TextAction(text = "关闭", onClick = onDismiss, color = Ink.ink2)
                }
                Spacer(Modifier.height(2.dp))
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .size(168.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    listOf(tint.copy(alpha = 0.16f), Color.Transparent),
                                ),
                            ),
                    )
                    AchievementSeal(state, size = 112.dp, shine = true)
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    if (hidden) "???" else def.title,
                    style = AppType.keyWord,
                    color = Ink.ink,
                    textAlign = TextAlign.Center,
                )
                Text(
                    if (hidden) (def.hint ?: "隐藏成就") else def.description,
                    style = AppType.rowSub,
                    color = Ink.ink2,
                    lineHeight = 21.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp),
                )
                if (hidden && def.hint != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "线索 · 解锁后显示完整条件",
                        style = AppType.caption,
                        color = Ink.ink2,
                        modifier = Modifier
                            .clip(RoundedCornerShape(percent = 50))
                            .background(Ink.well)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
                Spacer(Modifier.height(13.dp))
                if (!hidden) AchievementMilestones(state)
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("总进度", style = AppType.caption, color = Ink.ink2)
                    Text(
                        if (hidden) "???" else "${state.progress} / ${def.target}",
                        style = AppType.caption.copy(fontFeatureSettings = "tnum"),
                        color = Ink.ink2,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Ink.well),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(
                                if (hidden || def.target == 0) 0f
                                else (state.progress.toFloat() / def.target).coerceIn(0f, 1f),
                            )
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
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
                    style = AppType.caption,
                    color = Ink.ink2,
                )
                Spacer(Modifier.height(12.dp))
                GlowButton(
                    text = if (state.unlocked) "知道了" else "收下线索",
                    onClick = onDismiss,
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
                    .semantics { stateDescription = if (done) "已完成" else "未达成" }
                    .padding(vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(Ink.well),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (done) "✓" else "${index + 1}",
                        color = if (done) Ink.success else Ink.ink2,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    if (state.def.group == AchievementGroup.PERSIST) "$mark 天" else "阶段 ${index + 1}",
                    style = AppType.rowSub.copy(fontWeight = FontWeight.Medium),
                    color = Ink.ink,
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
