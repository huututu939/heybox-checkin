package com.heybox.checkin.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.abs
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.MAX_ACCOUNTS_TOTAL
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberSmall
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 今天页的进场编排时间线（毫秒，未按系统动画倍率缩放）。
 *
 * 三层：标题与进度卡先落 → 数字滚上去 → 按钮/分段条/要处理卡跟着落 →
 * 待签到卡一张张错开落下。账号一多时每张只错开 44ms、最多 7 档，
 * 后面的卡一起落，免得最后一排要等太久。
 */
internal object TodayMotion {
    /** 整段进场播多久：超过它才组合出来的项不再补播。 */
    const val WindowMs = 1600

    const val TitleStartMs = 0
    const val ProgressStartMs = 70
    const val NumberStartMs = 140
    const val ButtonStartMs = 190
    const val SegStartMs = 240
    const val GroupWarnStartMs = 280
    const val WarnCardStartMs = 300
    const val GroupPendingStartMs = 330
    const val CardStartMs = 340
    const val CardStepMs = 44
    const val MaxCardSteps = 7
    const val DoneSummaryStartMs = 480

    /** 卡片进场从下方落多少 dp。 */
    const val CardDistanceDp = 22f
}

/**
 * 统一签到看板：今天页的主体。
 *
 * 账号少的时候（≤3 个）保持原来的平铺：上面是总进度，下面每个账号一张等重的卡。
 * 小黑盒只是其中一张，B 站、贴吧的卡长得一样——用户不需要先想「我在哪个平台」。
 *
 * 账号多起来以后（最多 18 个平台 × 2 = 36 张卡）平铺会糊成一片同权重的白卡，
 * 分不出哪些要管、哪些已经完事。改按状态分组：
 * **要处理 → 待签到 → 已完成（收成一行）→ 已暂停（收成一行）**。
 * 今天页回答的是「我现在该做什么」，不是「我有哪些平台」。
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
    /** 点标题旁的放大镜：打开全 App 搜索层。 */
    onOpenSearch: () -> Unit = {},
    /** 今天各平台的收益，按平台一行。 */
    gains: List<TodayGain> = emptyList(),
    /** 点开「查看全部」：进今日收益全屏页。 */
    onOpenGains: () -> Unit = {},
    onOpenAccount: (AccountRef) -> Unit,
    onAddPlatform: () -> Unit,
    onRunAll: () -> Unit,
    onRunAllForce: () -> Unit,
    onRunAccount: (AccountRef) -> Unit,
    onPause: (AccountRef) -> Unit,
    onRelogin: (AccountRef) -> Unit,
    onResume: (AccountRef) -> Unit,
    onInbox: () -> Unit,
    /** 长按拖完一次顺序：传回完整的新顺序。 */
    onReorder: (List<AccountRef>) -> Unit,
) {
    val scroll = rememberLazyListState()
    val scale = rememberMotionScale()
    // 进场闸门：每个元素自己的弹簧、自己的延迟；每次切进这一页都从零播一遍。
    val gate = rememberEnterGate(TodayMotion.WindowMs)
    val bounce = rememberBounceOverscroll()

    // 拖完先本地生效，不等存储回读——回读要一次 IO，中间会闪回旧顺序
    var order by remember { mutableStateOf(accounts.map { it.ref }) }
    LaunchedEffect(accounts) {
        val fresh = accounts.map { it.ref }
        if (fresh != order) order = fresh
    }
    val sorted = remember(accounts, order) {
        if (order.isEmpty()) {
            accounts
        } else {
            val rank = order.withIndex().associate { (index, ref) -> ref to index }
            accounts.sortedBy { rank[it.ref] ?: Int.MAX_VALUE }
        }
    }

    // 刚签完、还留在原地收窄的账号。
    // 收窄动画（收矮 + 光点 + 归档竖线）要播完才把它收进「已完成」那一行，
    // 不然用户只看到卡片「啪」地没了，那一下仪式就白做了。
    val recentDone = remember { mutableStateMapOf<AccountRef, Long>() }
    val scope = rememberCoroutineScope()
    val markJustDone: (AccountRef) -> Unit = { ref ->
        val stamp = System.currentTimeMillis()
        recentDone[ref] = stamp
        scope.launch {
            delay(JustDoneHoldMs)
            // 期间又签完一次的话，交给后一次的那个计时器收尾
            if (recentDone[ref] == stamp) recentDone.remove(ref)
        }
    }
    // 状态变了但不再是「已完成」的（重跑、跨天重置）：不用留在原地了
    LaunchedEffect(states) {
        states.forEach { (ref, s) -> if (s.kind != AccountState.DONE) recentDone.remove(ref) }
    }

    val groups = groupAccounts(sorted, states, recentDone.keys)
    // 账号少的时候不分组：组标题对三张卡来说纯是噪音
    val grouped = accounts.size > 3
    var doneOpen by rememberSaveable { mutableStateOf(false) }
    var pausedOpen by rememberSaveable { mutableStateOf(false) }
    // 收起动画播完之前，卡片还得留在列表里
    val doneCards = rememberGroupExpanded(doneOpen)
    val pausedCards = rememberGroupExpanded(pausedOpen)
    // 刚点开的一小会儿：这时才组合出来的卡片走展开动画，之后滚回来的直接到位
    val doneFresh = rememberOpenFresh(doneOpen)
    val pausedFresh = rememberOpenFresh(pausedOpen)

    // 长按拖拽的现场：拖的是谁、拖到第几位、手指移了多少
    var drag by remember { mutableStateOf<DragState?>(null) }
    // 侧滑展开的那一张：同一时间只允许一行露着操作
    var swipedRef by remember { mutableStateOf<AccountRef?>(null) }
    LaunchedEffect(swipedRef) {
        val ref = swipedRef ?: return@LaunchedEffect
        val holdMs = if (scale <= 0f) 4500L else Motion.scaledMs(4500, scale).toLong()
        delay(holdMs)
        if (swipedRef == ref) swipedRef = null
    }
    val haptic = LocalHapticFeedback.current
    val gapPx = with(LocalDensity.current) { 10.dp.toPx() }
    val openAccount: (AccountRef) -> Unit = { ref ->
        swipedRef = null
        onOpenAccount(ref)
    }
    val swipeOpenChange: (AccountRef, Boolean) -> Unit = { ref, open ->
        if (open) {
            swipedRef = ref
        } else if (swipedRef == ref) {
            swipedRef = null
        }
    }
    // 正在跑的是谁：顶部「执行现场」要写平台和账号
    val runningEntry = remember(accounts, runningRef) {
        runningRef?.let { ref -> accounts.firstOrNull { it.ref == ref } }
    }
    // 用 LazyColumn：以前是 Column + verticalScroll，屏外的账号卡也全部组合一遍，
    // 账号一多就白花时间。列表长的时候只有看得见的那些会被组合。
    ProvideEnterGate(gate) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 20.dp, end = 20.dp, top = 6.dp),
        state = scroll,
        overscrollEffect = bounce,
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                val titleEnter = rememberEnter(key = "title", startMs = TodayMotion.TitleStartMs)
                val inboxEnter = rememberEnter(key = "inbox", startMs = TodayMotion.TitleStartMs)
                Column(
                    modifier = Modifier.enterReveal(titleEnter, distance = 12.dp, fromScale = 0.99f),
                ) {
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
                Row(
                    modifier = Modifier.enterReveal(inboxEnter, distance = 12.dp, fromScale = 0.90f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SearchButton(onClick = onOpenSearch)
                    InboxButton(unread = inboxUnread, onClick = onInbox)
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        if (accounts.isNotEmpty()) {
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
                )
                Spacer(Modifier.height(14.dp))
            }
        }

        // 今日收益：进度卡说「签了几个」，这张卡说「领到了什么」。
        // 只在真有收益时出现——今天还没跑的时候没有可说的。
        if (gains.isNotEmpty()) {
            item(key = "gains") {
                val (shown, rest) = splitGains(gains, GainsVisiblePlatforms)
                TodayGainCard(
                    gains = shown,
                    restCount = rest,
                    onOpenAll = onOpenGains,
                )
                Spacer(Modifier.height(14.dp))
            }
        }

        if (accounts.isEmpty()) {
            item(key = "empty") { EmptyBoard(onAddPlatform) }
        } else if (!grouped) {
            // 账号少：保持平铺，跟以前一模一样
            itemsIndexed(
                items = sorted,
                key = { _, entry -> entry.ref.id },
            ) { index, entry ->
                AccountItem(
                    entry = entry,
                    modifier = Modifier.animateItem(
                        fadeInSpec = MotionToken.Control.spec(scale),
                        placementSpec = MotionToken.Bounce.spec(scale),
                        fadeOutSpec = MotionToken.Control.spec(scale),
                    ),
                    enterIndex = index,
                    groupIndex = index,
                    first = index == 0,
                    group = null,
                    groupItems = sorted,
                    scroll = scroll,
                    states = states,
                    running = running,
                    drag = drag,
                    order = order,
                    gapPx = gapPx,
                    haptic = haptic,
                    onDrag = { drag = it },
                    onOpenAccount = openAccount,
                                onRunAccount = onRunAccount,
                                onPause = onPause,
                                swipeOpen = swipedRef == entry.ref,
                                onSwipeOpen = { open -> swipeOpenChange(entry.ref, open) },
                    onRelogin = onRelogin,
                    onResume = onResume,
                    onJustDone = markJustDone,
                    onReorder = { next ->
                        order = next
                        onReorder(next)
                    },
                )
            }
        } else {
            val problem = groups[BoardGroup.PROBLEM].orEmpty()
            val pending = groups[BoardGroup.PENDING].orEmpty()
            val done = groups[BoardGroup.DONE].orEmpty()
            val paused = groups[BoardGroup.PAUSED].orEmpty()

            if (problem.isNotEmpty()) {
                item(key = "group_problem") {
                    BoardGroupHeader(BoardGroup.PROBLEM.label, problem.size, warn = true)
                }
                itemsIndexed(
                    items = problem,
                    key = { _, entry -> entry.ref.id },
                ) { index, entry ->
                    AccountItem(
                        entry = entry,
                        modifier = Modifier.animateItem(
                            fadeInSpec = MotionToken.Control.spec(scale),
                            placementSpec = MotionToken.Bounce.spec(scale),
                            fadeOutSpec = MotionToken.Control.spec(scale),
                        ),
                        enterIndex = index,
                    groupIndex = index,
                        first = index == 0,
                        group = BoardGroup.PROBLEM,
                    groupItems = problem,
                        scroll = scroll,
                        states = states,
                        running = running,
                        drag = drag,
                        order = order,
                        gapPx = gapPx,
                        haptic = haptic,
                        onDrag = { drag = it },
                        onOpenAccount = openAccount,
                                onRunAccount = onRunAccount,
                                onPause = onPause,
                                swipeOpen = swipedRef == entry.ref,
                                onSwipeOpen = { open -> swipeOpenChange(entry.ref, open) },
                        onRelogin = onRelogin,
                        onResume = onResume,
                        onJustDone = markJustDone,
                        onReorder = { next ->
                            order = next
                            onReorder(next)
                        },
                    )
                }
            }

            if (pending.isNotEmpty()) {
                item(key = "group_pending") {
                    BoardGroupHeader(BoardGroup.PENDING.label, pending.size)
                }
                itemsIndexed(
                    items = pending,
                    key = { _, entry -> entry.ref.id },
                ) { index, entry ->
                    AccountItem(
                        entry = entry,
                        modifier = Modifier.animateItem(
                            fadeInSpec = MotionToken.Control.spec(scale),
                            placementSpec = MotionToken.Bounce.spec(scale),
                            fadeOutSpec = MotionToken.Control.spec(scale),
                        ),
                        // 编排次序接着「要处理」那组：要紧的先落
                        enterIndex = problem.size + index,
                        groupIndex = index,
                        first = index == 0,
                        group = BoardGroup.PENDING,
                        groupItems = pending,
                        scroll = scroll,
                        states = states,
                        running = running,
                        drag = drag,
                        order = order,
                        gapPx = gapPx,
                        haptic = haptic,
                        onDrag = { drag = it },
                        onOpenAccount = openAccount,
                                onRunAccount = onRunAccount,
                                onPause = onPause,
                                swipeOpen = swipedRef == entry.ref,
                                onSwipeOpen = { open -> swipeOpenChange(entry.ref, open) },
                        onRelogin = onRelogin,
                        onResume = onResume,
                        onJustDone = markJustDone,
                        onReorder = { next ->
                            order = next
                            onReorder(next)
                        },
                    )
                }
            }

            if (done.isNotEmpty()) {
                item(key = "summary_done") {
                    BoardSummaryRow(
                        label = "今天已完成",
                        count = done.size,
                        expanded = doneOpen,
                        marked = true,
                        onToggle = { doneOpen = !doneOpen },
                    )
                }
                if (doneCards) {
                    itemsIndexed(
                        items = done,
                        key = { _, entry -> entry.ref.id },
                    ) { index, entry ->
                        SummaryCard(visible = doneOpen, animateEnter = doneFresh) {
                            AccountItem(
                                entry = entry,
                                enterIndex = 0,
                                groupIndex = index,
                                first = index == 0,
                                group = BoardGroup.DONE,
                                groupItems = done,
                                scroll = scroll,
                                states = states,
                                running = running,
                                drag = drag,
                                order = order,
                                gapPx = gapPx,
                                haptic = haptic,
                                onDrag = { drag = it },
                                onOpenAccount = openAccount,
                                onRunAccount = onRunAccount,
                                onPause = onPause,
                                swipeOpen = swipedRef == entry.ref,
                                onSwipeOpen = { open -> swipeOpenChange(entry.ref, open) },
                                onRelogin = onRelogin,
                                onResume = onResume,
                                onJustDone = markJustDone,
                                onReorder = { next ->
                                    order = next
                                    onReorder(next)
                                },
                            )
                        }
                    }
                }
            }

            if (paused.isNotEmpty()) {
                item(key = "summary_paused") {
                    BoardSummaryRow(
                        label = "已暂停",
                        count = paused.size,
                        expanded = pausedOpen,
                        marked = false,
                        onToggle = { pausedOpen = !pausedOpen },
                    )
                }
                if (pausedCards) {
                    itemsIndexed(
                        items = paused,
                        key = { _, entry -> entry.ref.id },
                    ) { index, entry ->
                        SummaryCard(visible = pausedOpen, animateEnter = pausedFresh) {
                            AccountItem(
                                entry = entry,
                                enterIndex = 0,
                                groupIndex = index,
                                first = index == 0,
                                group = BoardGroup.PAUSED,
                                groupItems = paused,
                                scroll = scroll,
                                states = states,
                                running = running,
                                drag = drag,
                                order = order,
                                gapPx = gapPx,
                                haptic = haptic,
                                onDrag = { drag = it },
                                onOpenAccount = openAccount,
                                onRunAccount = onRunAccount,
                                onPause = onPause,
                                swipeOpen = swipedRef == entry.ref,
                                onSwipeOpen = { open -> swipeOpenChange(entry.ref, open) },
                                onRelogin = onRelogin,
                                onResume = onResume,
                                onJustDone = markJustDone,
                                onReorder = { next ->
                                    order = next
                                    onReorder(next)
                                },
                            )
                        }
                    }
                }
            }
        }

        if (accounts.isNotEmpty() && accounts.size < MAX_ACCOUNTS_TOTAL) {
            item(key = "add") {
                Spacer(Modifier.height(2.dp))
                AddPlatformRow(onAddPlatform)
            }
        }
        // 底栏是浮在内容上面的玻璃：留白放在列表末尾（而不是列表容器的 padding），
        // 这样内容才能滑到栏底下去——那正是玻璃该有的样子。
        item(key = "tail") { Spacer(Modifier.height(TAB_BOTTOM)) }
    }
    }
}

/** 刚签完的卡在原地留多久（毫秒），够收窄动画播完再收进摘要。 */
private const val JustDoneHoldMs = 1200L

/** 收起动画播完再移出卡片的留白时间（毫秒，未缩放）。 */
private const val CollapseHoldMs = 420

/** 展开动画的时长：这段时间里组合出来的卡片才播展开（毫秒，未缩放）。 */
private const val ExpandFreshMs = 480

/**
 * 折叠组展开 / 收起时，卡片还要不要留在列表里。
 *
 * 点开时立刻在；收起要等收回动画播完才移出列表，否则卡片会「啪」地消失。
 * 半路再点开：收起被打断，卡片从当前高度直接弹回去。
 */
@Composable
private fun rememberGroupExpanded(open: Boolean): Boolean {
    val scale = rememberMotionScale()
    var lingering by remember { mutableStateOf(false) }
    LaunchedEffect(open) {
        if (open) {
            lingering = true
        } else if (lingering) {
            if (scale > 0f) delay(Motion.scaledMs(CollapseHoldMs, scale).toLong())
            lingering = false
        }
    }
    return open || lingering
}

/**
 * 刚点开的一小会儿为 true。
 *
 * 折叠组点开后这段时间里才组合出来的卡片走展开动画；
 * 之后滚出屏幕再滚回来的卡片已经是「展开过的」，直接到位、不重播。
 */
@Composable
private fun rememberOpenFresh(open: Boolean): Boolean {
    val scale = rememberMotionScale()
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(open) {
        if (!open) {
            settled = false
            return@LaunchedEffect
        }
        settled = false
        if (scale > 0f) delay(Motion.scaledMs(ExpandFreshMs, scale).toLong())
        settled = true
    }
    return open && !settled
}

/**
 * 折叠组里的一张卡：展开时从 0 高度长出来，同时淡入并轻轻滑下；收起反向收回。
 *
 * 高度用不过冲的 Settle 弹簧——卡片是叠着排的，高度过冲会把整组的间距一起弹开；
 * 弹感交给卡片自己的淡入和滑入，它们只动图层、不挤邻居。
 *
 * @param animateEnter 第一次组合时要不要从 0 播展开；滚出屏幕又滚回来的卡片传 false，
 *   否则每次滚回来都会重新长一遍
 */
@Composable
private fun SummaryCard(
    visible: Boolean,
    animateEnter: Boolean,
    content: @Composable () -> Unit,
) {
    val scale = rememberMotionScale()
    // 刚点开时从收起态开始（0 → 1 展开）；之后组合出来的直接是展开态
    val state = remember { MutableTransitionState(!animateEnter) }
    LaunchedEffect(visible) { state.targetState = visible }
    AnimatedVisibility(
        visibleState = state,
        enter = expandVertically(
            animationSpec = MotionToken.Settle.spec(scale),
            expandFrom = Alignment.Top,
        ) + fadeIn(animationSpec = MotionToken.Control.spec(scale)) +
            slideInVertically(animationSpec = MotionToken.Bounce.spec(scale)) { -it / 5 },
        exit = shrinkVertically(
            animationSpec = MotionToken.Settle.spec(scale),
            shrinkTowards = Alignment.Top,
        ) + fadeOut(animationSpec = MotionToken.Control.spec(scale)),
    ) {
        content()
    }
}

/**
 * 一张账号卡：外加长按拖拽排序。
 *
 * 拖拽只在组内生效：组的顺序是固定的（要处理 → 待签到 → 已完成 → 已暂停），
 * 跨组拖没有意义——拖不出「这个账号今天该在什么状态」。
 */
@Composable
private fun AccountItem(
    entry: AccountEntry,
    enterIndex: Int,
    /** 这一张在自己那组里的位置——拖拽让位要拿它比，不能拿编排次序比。 */
    groupIndex: Int,
    /** 这一张属于哪一组；平铺（不分组）时是 null。 */
    group: BoardGroup?,
    first: Boolean,
    groupItems: List<AccountEntry>,
    scroll: LazyListState,
    states: Map<AccountRef, AccountCardState>,
    running: Boolean,
    drag: DragState?,
    order: List<AccountRef>,
    gapPx: Float,
    haptic: androidx.compose.ui.hapticfeedback.HapticFeedback,
    /** 这一行是否正侧滑露着操作。 */
    swipeOpen: Boolean,
    onSwipeOpen: (Boolean) -> Unit,
    /** 调用方给的修饰符：animateItem 只能在列表的作用域里拿到。 */
    modifier: Modifier = Modifier,
    onDrag: (DragState?) -> Unit,
    onOpenAccount: (AccountRef) -> Unit,
    onRunAccount: (AccountRef) -> Unit,
    onPause: (AccountRef) -> Unit,
    onRelogin: (AccountRef) -> Unit,
    onResume: (AccountRef) -> Unit,
    onJustDone: (AccountRef) -> Unit,
    onReorder: (List<AccountRef>) -> Unit,
) {
    val isDragged = drag?.ref == entry.ref
    val info = drag
    // 横向滑动进行中就别启动长按排序，两个手势别打架
    val swiping = remember { mutableStateOf(false) }
    // 拖拽过程中列表会重排，这两份要用最新的那份
    val currentItems by rememberUpdatedState(groupItems)
    val currentDrag by rememberUpdatedState(drag)
    val currentOrder by rememberUpdatedState(order)
    Column(
        modifier = modifier
            .zIndex(if (isDragged) 1f else 0f)
            .graphicsLayer {
                // 拖拽期间只做视觉位移，不动布局——布局一动 LazyColumn 就会重排，
                // 跟手会断。松手时才真的改顺序，那时交给 animateItem 过渡。
                if (info != null && info.group == group) {
                    translationY = when {
                        isDragged -> info.offset
                        info.to < info.from && groupIndex in info.to until info.from ->
                            info.height + gapPx
                        info.to > info.from && groupIndex in (info.from + 1)..info.to ->
                            -(info.height + gapPx)
                        else -> 0f
                    }
                    if (isDragged) {
                        scaleX = 1.03f
                        scaleY = 1.03f
                    }
                }
            }
            .pointerInput(entry.ref.id) {
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        if (swiping.value) return@detectDragGesturesAfterLongPress
                        // 用 ref 反查位置：item 被 LazyColumn 复用时，
                        // 组合期捕获的 index 可能是旧的，会拖错卡
                        val items = currentItems
                        val idx = items.indexOfFirst { it.ref == entry.ref }
                        val box = scroll.layoutInfo.visibleItemsInfo
                            .firstOrNull { it.key == entry.ref.id }
                        if (idx >= 0 && box != null) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onDrag(
                                DragState(
                                    ref = entry.ref,
                                    group = group,
                                    from = idx,
                                    to = idx,
                                    offset = 0f,
                                    height = box.size.toFloat(),
                                ),
                            )
                        }
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        val d = currentDrag ?: return@detectDragGesturesAfterLongPress
                        val offset = d.offset + amount.y
                        val box = scroll.layoutInfo.visibleItemsInfo
                            .firstOrNull { it.key == d.ref.id }
                            ?: return@detectDragGesturesAfterLongPress
                        // 目标位置 = 有几张卡的中心在被拖卡中心之上。
                        // 用「中心」而不是指针：手指在卡片任何位置按下去都算数。
                        val center = box.offset + box.size / 2f + offset
                        var target = 0
                        currentItems.forEachIndexed { i, other ->
                            if (i == d.from) return@forEachIndexed
                            val oi = scroll.layoutInfo.visibleItemsInfo
                                .firstOrNull { it.key == other.ref.id }
                                ?: return@forEachIndexed
                            if (oi.offset + oi.size / 2f < center) target++
                        }
                        if (target != d.to) {
                            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        }
                        onDrag(d.copy(offset = offset, to = target))
                    },
                    onDragEnd = {
                        val d = currentDrag
                        onDrag(null)
                        if (d != null && d.to != d.from) {
                            val items = currentItems
                            val next = items.map { it.ref }.toMutableList()
                            val moved = next.removeAt(d.from)
                            next.add(d.to.coerceIn(0, next.size), moved)
                            // 只改组内的先后，组的顺序不动
                            onReorder(mergeGroupOrder(currentOrder, items.map { it.ref }, next))
                        }
                    },
                    onDragCancel = { onDrag(null) },
                )
            },
    ) {
        if (!first) Spacer(Modifier.height(10.dp))
        val state = states[entry.ref] ?: AccountCardState(AccountState.NONE, "—")
        SwipeableAccountCard(
            entry = entry,
            state = state,
            runningAny = running,
            dragRing = isDragged,
            enterIndex = enterIndex,
            open = swipeOpen,
            onOpenChange = onSwipeOpen,
            reorderActive = drag != null,
            onSwipingChange = { swiping.value = it },
            onClick = { onOpenAccount(entry.ref) },
            onRelogin = { onRelogin(entry.ref) },
            onResume = { onResume(entry.ref) },
            onAction = { action ->
                when (action.key) {
                    "run" -> onRunAccount(entry.ref)
                    "pause" -> onPause(entry.ref)
                    "resume" -> onResume(entry.ref)
                    "relogin" -> onRelogin(entry.ref)
                }
            },
            onJustDone = { onJustDone(entry.ref) },
        )
    }
}

/* ------------------------------------------------------------------ 侧滑快捷操作 */

internal enum class SwipeTone { Exec, Neutral }

internal data class SwipeAction(val key: String, val label: String, val tone: SwipeTone)

/** 侧滑露出的操作跟着账号状态走：能跑的给「执行」，已暂停的给「继续」。 */
internal fun swipeActionsFor(state: AccountState): List<SwipeAction> = when (state) {
    AccountState.PENDING, AccountState.FAILED, AccountState.DONE -> listOf(
        SwipeAction("run", "执行", SwipeTone.Exec),
        SwipeAction("pause", "暂停", SwipeTone.Neutral),
    )
    AccountState.RUNNING -> listOf(SwipeAction("pause", "暂停", SwipeTone.Neutral))
    AccountState.PAUSED -> listOf(SwipeAction("resume", "继续", SwipeTone.Exec))
    AccountState.EXPIRED -> listOf(SwipeAction("relogin", "重新登录", SwipeTone.Exec))
    AccountState.NONE -> listOf(SwipeAction("relogin", "登录", SwipeTone.Exec))
}

/** 侧滑露出的宽度（dp）。 */
internal const val SwipeRevealDp = 160

/**
 * 松手后要不要吸附到展开：按 位置 + 0.125 × 速度 预测，超过展开宽度的 48% 就开。
 *
 * 位置是负值（往左滑），速度单位 px/s（往左为负）。
 */
internal fun swipeShouldOpen(positionPx: Float, velocityPxPerSec: Float, revealPx: Float): Boolean {
    if (revealPx <= 0f) return false
    val projected = positionPx + velocityPxPerSec * 0.125f
    return projected < -revealPx * 0.48f
}

/**
 * 账号卡 + 侧滑露出快捷操作。
 *
 * 卡片右边缘跟着手指往左收，左边头像和名字一直留在屏幕里；
 * 露出到底时右边是一条 160dp 的轨道，最多两个按钮。
 */
@Composable
private fun SwipeableAccountCard(
    entry: AccountEntry,
    state: AccountCardState,
    runningAny: Boolean,
    dragRing: Boolean,
    enterIndex: Int,
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    reorderActive: Boolean,
    onSwipingChange: (Boolean) -> Unit,
    onClick: () -> Unit,
    onRelogin: () -> Unit,
    onResume: () -> Unit,
    onAction: (SwipeAction) -> Unit,
    onJustDone: () -> Unit,
) {
    val scale = rememberMotionScale()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val revealPx = with(density) { SwipeRevealDp.dp.toPx() }
    val offset = remember { mutableFloatStateOf(0f) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    var openState by remember { mutableStateOf(open) }
    var dragging by remember { mutableStateOf(false) }
    val reorderNow by rememberUpdatedState(reorderActive)
    val actions = remember(state.kind) { swipeActionsFor(state.kind) }
    val revealFraction = (-offset.floatValue / revealPx).coerceIn(0f, 1f)

    fun settleTo(target: Float, velocity: Float = 0f) {
        settleJob?.cancel()
        settleJob = scope.launch {
            val anim = Animatable(offset.floatValue)
            anim.animateTo(
                targetValue = target,
                animationSpec = Motion.springSpec(0.38f, 0.72f, scale),
                initialVelocity = velocity,
            ) {
                offset.floatValue = value
            }
        }
    }

    LaunchedEffect(open, scale) {
        if (openState != open) {
            openState = open
            if (!dragging) {
                settleTo(if (open) -revealPx else 0f)
            }
        }
    }

    Box(modifier = Modifier.fillMaxWidth()) {
        // 轨道在半透明卡片下面；matchParentSize 让它和卡片一样高
        Box(modifier = Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
            Row(
                modifier = Modifier
                    .width(SwipeRevealDp.dp)
                    .fillMaxHeight()
                    .graphicsLayer { alpha = revealFraction }
                    .background(Ink.raised, RoundedCornerShape(24.dp))
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                actions.forEach { action ->
                    val isExec = action.tone == SwipeTone.Exec
                    val tint = if (isExec) Ink.accent else Ink.ink
                    val bg = if (isExec) Ink.accent.copy(alpha = 0.16f) else Ink.surface
                    val source = remember(action.key) { MutableInteractionSource() }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .pressScale(source, pressedScale = 0.93f, enabled = open)
                            .clip(RoundedCornerShape(18.dp))
                            .background(bg)
                            .clickable(
                                interactionSource = source,
                                enabled = open,
                                role = Role.Button,
                                onClick = {
                                    openState = false
                                    onOpenChange(false)
                                    settleTo(0f)
                                    onAction(action)
                                },
                            )
                            .padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        SwipeGlyph(action.key, tint)
                        Spacer(Modifier.height(3.dp))
                        Text(
                            action.label,
                            style = MaterialTheme.typography.bodySmall,
                            color = tint,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
        // 前景卡片：右边缘往左收，账号头像和名字一直留在视野里
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = with(density) { (revealFraction * revealPx).toDp() })
                .pointerInput(entry.ref.id, scale, revealPx) {
                    val touchSlop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var totalX = 0f
                        var totalY = 0f
                        var horizontal = false
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, Offset.Zero)
                        val startX = offset.floatValue
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val dx = change.positionChange().x
                            val dy = change.positionChange().y
                            totalX += dx
                            totalY += dy
                            if (!horizontal && !reorderNow && abs(totalX) > touchSlop && abs(totalX) > abs(totalY)) {
                                horizontal = true
                                dragging = true
                                onSwipingChange(true)
                                settleJob?.cancel()
                            }
                            if (horizontal) {
                                change.consume()
                                tracker.addPosition(change.uptimeMillis, Offset(totalX, 0f))
                                var pos = startX + totalX
                                if (pos > 0f) pos = minOf(12f, pos * 0.08f)
                                if (pos < -revealPx) pos = -revealPx + (pos + revealPx) * 0.14f
                                offset.floatValue = pos
                            }
                        }
                        if (horizontal) {
                            dragging = false
                            onSwipingChange(false)
                            val velocity = tracker.calculateVelocity().x
                            val shouldOpen = swipeShouldOpen(offset.floatValue, velocity, revealPx)
                            if (shouldOpen != openState) {
                                openState = shouldOpen
                                onOpenChange(shouldOpen)
                            }
                            settleTo(if (shouldOpen) -revealPx else 0f, velocity)
                        }
                    }
                },
        ) {
            AccountCard(
                entry = entry,
                state = state,
                runningAny = runningAny,
                dragRing = dragRing,
                onClick = {
                    if (openState) {
                        openState = false
                        onOpenChange(false)
                        settleTo(0f)
                    } else {
                        onClick()
                    }
                },
                onRelogin = onRelogin,
                onResume = onResume,
                enterIndex = enterIndex,
                onJustDone = onJustDone,
            )
        }
    }
}

@Composable
private fun SwipeGlyph(key: String, tint: Color) {
    Canvas(Modifier.size(16.dp)) {
        val w = size.width
        val h = size.height
        when (key) {
            "pause" -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.24f, h * 0.16f),
                    size = Size(w * 0.2f, h * 0.68f),
                    cornerRadius = CornerRadius(w * 0.07f),
                )
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.56f, h * 0.16f),
                    size = Size(w * 0.2f, h * 0.68f),
                    cornerRadius = CornerRadius(w * 0.07f),
                )
            }
            "relogin" -> {
                val stroke = Stroke(
                    width = 1.8.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )
                val box = Path().apply {
                    moveTo(w * 0.56f, h * 0.22f)
                    lineTo(w * 0.8f, h * 0.22f)
                    lineTo(w * 0.8f, h * 0.78f)
                    lineTo(w * 0.56f, h * 0.78f)
                }
                drawPath(box, tint, style = stroke)
                drawLine(tint, Offset(w * 0.12f, h * 0.5f), Offset(w * 0.62f, h * 0.5f), stroke.width, StrokeCap.Round)
                val head = Path().apply {
                    moveTo(w * 0.46f, h * 0.32f)
                    lineTo(w * 0.64f, h * 0.5f)
                    lineTo(w * 0.46f, h * 0.68f)
                }
                drawPath(head, tint, style = stroke)
            }
            else -> {
                val path = Path().apply {
                    moveTo(w * 0.3f, h * 0.18f)
                    lineTo(w * 0.82f, h * 0.5f)
                    lineTo(w * 0.3f, h * 0.82f)
                    close()
                }
                drawPath(path, tint)
            }
        }
    }
}

/**
 * 组标题：一个小点 + 名字 + 几个。
 *
 * 「要处理」那组要点成琥珀色、字也重一点——它要处理的事跟别的不一样。
 */
@Composable
private fun BoardGroupHeader(label: String, count: Int, warn: Boolean = false) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 2.dp, top = 18.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(if (warn) Ink.accent else Ink.muted.copy(alpha = 0.45f)),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (warn) Ink.ink else Ink.muted,
            fontSize = 12.sp,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            "($count)",
            style = MaterialTheme.typography.labelSmall,
            color = Ink.muted.copy(alpha = 0.75f),
            fontSize = 12.sp,
        )
    }
}

/**
 * 折叠摘要行：「今天已完成 5 个 ›」。
 *
 * 做完的卡收进这一行——它们是终态，不该继续占一屏地方。
 * 点开才看见收窄的卡片。
 */
@Composable
private fun BoardSummaryRow(
    label: String,
    count: Int,
    expanded: Boolean,
    marked: Boolean,
    onToggle: () -> Unit,
) {
    val scale = rememberMotionScale()
    val pressSource = remember { MutableInteractionSource() }
    // 数字变了弹一下：刚签完一个，一眼看见「多了一个」
    val popScale = rememberPopScale(count, amplitude = 0.18f)
    // 折叠箭头：弹簧转 90°，不再直接跳变
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = MotionToken.Control.spec(scale),
        label = "summaryChevron",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(pressSource, pressedScale = 0.975f)
            .clickable(interactionSource = pressSource, onClick = onToggle, role = Role.Button)
            .padding(start = 2.dp, end = 2.dp, top = 13.dp, bottom = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (marked) {
            MarkCheck()
        } else {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(Ink.raised),
                contentAlignment = Alignment.Center,
            ) {
                Text("–", color = Ink.muted, fontSize = 11.sp)
            }
        }
        Spacer(Modifier.width(9.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.muted,
            fontSize = 13.sp,
        )
        Spacer(Modifier.width(4.dp))
        Text(
            "$count",
            style = NumberSmall,
            color = Ink.ink,
            fontSize = 13.sp,
            modifier = Modifier.graphicsLayer {
                scaleX = popScale.value
                scaleY = popScale.value
            },
        )
        Text(" 个", style = MaterialTheme.typography.bodyMedium, color = Ink.muted, fontSize = 13.sp)
        Spacer(Modifier.weight(1f))
        Text(
            "›",
            color = Ink.muted,
            fontSize = 16.sp,
            modifier = Modifier.graphicsLayer { rotationZ = rotation },
        )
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
    val addSource = remember { MutableInteractionSource() }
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
        Spacer(Modifier.height(16.dp))
        Text(
            "添加平台",
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.onInk,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            modifier = Modifier
                .pressScale(addSource, pressedScale = 0.94f)
                .clip(RoundedCornerShape(999.dp))
                .background(Ink.ink)
                .clickable(interactionSource = addSource, onClick = onAddPlatform, role = Role.Button)
                .padding(horizontal = 18.dp, vertical = 10.dp),
        )
    }
}

/** 列表末尾的「添加平台」：虚线框，和账号卡明显不同。 */
@Composable
private fun AddPlatformRow(onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .pressScale(source, pressedScale = 0.97f)
            .clip(RoundedCornerShape(20.dp))
            .border(
                1.dp,
                Ink.muted.copy(alpha = 0.45f),
                RoundedCornerShape(20.dp),
            )
            .clickable(interactionSource = source, onClick = onClick, role = Role.Button),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("＋", style = MaterialTheme.typography.titleMedium, color = Ink.muted, fontSize = 15.sp)
        Spacer(Modifier.width(6.dp))
        Text("添加平台", style = MaterialTheme.typography.bodyMedium, color = Ink.muted, fontSize = 13.sp)
    }
}

/**
 * 一次拖拽的现场。
 *
 * 只记「拖到第几位」，不真的改列表——拖拽中改顺序会让 LazyColumn 重排、跟手断掉。
 * 松手时才把新顺序交出去。
 */
private data class DragState(
    val ref: AccountRef,
    /** 拖的是哪一组：只有同一组的卡会让位，别的组不参与。 */
    val group: BoardGroup?,
    /** 在这一组里的位置。 */
    val from: Int,
    /** 松手后会落在的位置。 */
    val to: Int,
    /** 手指移动了多少 px。 */
    val offset: Float,
    /** 被拖那张卡的高度（让位要用）。 */
    val height: Float,
)
