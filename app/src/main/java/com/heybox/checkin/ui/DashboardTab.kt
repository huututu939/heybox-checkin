package com.heybox.checkin.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.MAX_ACCOUNTS_TOTAL
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberSmall
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 统一签到看板：今天页的主体。
 *
 * 账号少的时候（≤3 个）保持原来的平铺：上面是总进度，下面每个账号一张等重的卡。
 * 小黑盒只是其中一张，B 站、贴吧的卡长得一样——用户不需要先想「我在哪个平台」。
 *
 * 账号多起来以后（最多 11 个平台 × 2 = 22 张卡）平铺会糊成一片同权重的白卡，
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
    onOpenAccount: (AccountRef) -> Unit,
    onAddPlatform: () -> Unit,
    onRunAll: () -> Unit,
    onRunAllForce: () -> Unit,
    onRelogin: (AccountRef) -> Unit,
    onResume: (AccountRef) -> Unit,
    onInbox: () -> Unit,
    /** 长按拖完一次顺序：传回完整的新顺序。 */
    onReorder: (List<AccountRef>) -> Unit,
) {
    val scroll = rememberLazyListState()
    val scale = rememberMotionScale()
    // 进场编排：一条进度线，标题 / 进度 / 账号卡各取自己的一段。
    // 这条进度由父级持有，账号卡只按自己的次序取一段——所以滑下去再滑回来
    // 不会重放动画（那时进度已经走完了）。
    val stage = rememberEnterStage(scale)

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

    // 长按拖拽的现场：拖的是谁、拖到第几位、手指移了多少
    var drag by remember { mutableStateOf<DragState?>(null) }
    val haptic = LocalHapticFeedback.current
    val gapPx = with(LocalDensity.current) { 10.dp.toPx() }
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
                Column(
                    modifier = Modifier.graphicsLayer {
                        // 标题层：最先落下来，跟进度卡一起
                        val p = stageAt(stage.value, 0f, 0, 0f, EnterTimeline.TitleMs.toFloat())
                        alpha = p
                        translationY = (1f - p) * -10.dp.toPx()
                    },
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
                InboxButton(unread = inboxUnread, onClick = onInbox)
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
                    stage = stage,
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
                    modifier = Modifier.animateItem(),
                    enterIndex = index,
                    groupIndex = index,
                    first = index == 0,
                    group = null,
                    groupItems = sorted,
                    scroll = scroll,
                    states = states,
                    running = running,
                    stage = stage,
                    drag = drag,
                    order = order,
                    gapPx = gapPx,
                    haptic = haptic,
                    onDrag = { drag = it },
                    onOpenAccount = onOpenAccount,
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
                        enterIndex = index,
                    groupIndex = index,
                        first = index == 0,
                        group = BoardGroup.PROBLEM,
                    groupItems = problem,
                        scroll = scroll,
                        states = states,
                        running = running,
                        stage = stage,
                        drag = drag,
                        order = order,
                        gapPx = gapPx,
                        haptic = haptic,
                        onDrag = { drag = it },
                        onOpenAccount = onOpenAccount,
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
                        // 编排次序接着「要处理」那组：要紧的先落
                        enterIndex = problem.size + index,
                        groupIndex = index,
                        first = index == 0,
                        group = BoardGroup.PENDING,
                        groupItems = pending,
                        scroll = scroll,
                        states = states,
                        running = running,
                        stage = stage,
                        drag = drag,
                        order = order,
                        gapPx = gapPx,
                        haptic = haptic,
                        onDrag = { drag = it },
                        onOpenAccount = onOpenAccount,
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
                if (doneOpen) {
                    itemsIndexed(
                        items = done,
                        key = { _, entry -> entry.ref.id },
                    ) { index, entry ->
                        AccountItem(
                            entry = entry,
                            modifier = Modifier.animateItem(),
                            enterIndex = 0,
                            groupIndex = index,
                            first = index == 0,
                            group = BoardGroup.DONE,
                            groupItems = done,
                            scroll = scroll,
                            states = states,
                            running = running,
                            stage = stage,
                            drag = drag,
                            order = order,
                            gapPx = gapPx,
                            haptic = haptic,
                            onDrag = { drag = it },
                            onOpenAccount = onOpenAccount,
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
                if (pausedOpen) {
                    itemsIndexed(
                        items = paused,
                        key = { _, entry -> entry.ref.id },
                    ) { index, entry ->
                        AccountItem(
                            entry = entry,
                            modifier = Modifier.animateItem(),
                            enterIndex = 0,
                            groupIndex = index,
                            first = index == 0,
                            group = BoardGroup.PAUSED,
                            groupItems = paused,
                            scroll = scroll,
                            states = states,
                            running = running,
                            stage = stage,
                            drag = drag,
                            order = order,
                            gapPx = gapPx,
                            haptic = haptic,
                            onDrag = { drag = it },
                            onOpenAccount = onOpenAccount,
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

/** 刚签完的卡在原地留多久（毫秒），够收窄动画播完再收进摘要。 */
private const val JustDoneHoldMs = 1200L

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
    stage: Animatable<Float, AnimationVector1D>,
    drag: DragState?,
    order: List<AccountRef>,
    gapPx: Float,
    haptic: androidx.compose.ui.hapticfeedback.HapticFeedback,
    /** 调用方给的修饰符：animateItem 只能在列表的作用域里拿到。 */
    modifier: Modifier = Modifier,
    onDrag: (DragState?) -> Unit,
    onOpenAccount: (AccountRef) -> Unit,
    onRelogin: (AccountRef) -> Unit,
    onResume: (AccountRef) -> Unit,
    onJustDone: (AccountRef) -> Unit,
    onReorder: (List<AccountRef>) -> Unit,
) {
    val isDragged = drag?.ref == entry.ref
    val info = drag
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
        AccountCard(
            entry = entry,
            state = state,
            runningAny = running,
            dragRing = isDragged,
            onClick = { onOpenAccount(entry.ref) },
            onRelogin = { onRelogin(entry.ref) },
            onResume = { onResume(entry.ref) },
            stage = stage,
            enterIndex = enterIndex,
            onJustDone = { onJustDone(entry.ref) },
        )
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
    // 数字变了弹一下：刚签完一个，一眼看见「多了一个」
    val pop = remember { Animatable(1f) }
    LaunchedEffect(count) {
        if (count > 0 && scale > 0f) {
            pop.snapTo(1.18f)
            pop.animateTo(1f, tween(Motion.scaledMs(260, scale), easing = Motion.EaseOut))
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle, role = Role.Button)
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
                scaleX = pop.value
                scaleY = pop.value
            },
        )
        Text(" 个", style = MaterialTheme.typography.bodyMedium, color = Ink.muted, fontSize = 13.sp)
        Spacer(Modifier.weight(1f))
        Text(
            "›",
            color = Ink.muted,
            fontSize = 16.sp,
            modifier = Modifier.graphicsLayer { rotationZ = if (expanded) 90f else 0f },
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
                .clip(RoundedCornerShape(999.dp))
                .background(Ink.ink)
                .clickable(onClick = onAddPlatform, role = Role.Button)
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
            .clip(RoundedCornerShape(20.dp))
            .border(
                1.dp,
                Ink.muted.copy(alpha = 0.45f),
                RoundedCornerShape(20.dp),
            )
            .clickable(onClick = onClick, role = Role.Button),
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
