package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.Platform
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.LiquidGlassSpecs
import com.heybox.checkin.ui.theme.glass
import com.heybox.checkin.ui.theme.liquidGlass
import kotlinx.coroutines.delay

/** 今天页右上角的搜索入口；和收件箱同一套玻璃方块语言。 */
@Composable
internal fun SearchButton(onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .size(48.dp)
            .pressScale(source, pressedScale = 0.90f)
            .liquidGlass(
                spec = LiquidGlassSpecs.Regular,
                shape = RoundedCornerShape(15.dp),
                radius = 15.dp,
            )
            .semantics { contentDescription = "搜索" }
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        SearchGlyph(Modifier.size(20.dp), Ink.accent)
    }
}

/** 线框放大镜：搜索入口和空结果共用，避免两处画法不一样。 */
@Composable
internal fun SearchGlyph(modifier: Modifier = Modifier, color: Color = Ink.muted) {
    Canvas(modifier) {
        val stroke = Stroke(
            width = 1.7.dp.toPx(),
            cap = StrokeCap.Round,
        )
        val w = size.width
        drawCircle(color, radius = w * 0.27f, center = Offset(w * 0.45f, w * 0.45f), style = stroke)
        drawLine(color, Offset(w * 0.66f, w * 0.66f), Offset(w * 0.86f, w * 0.86f), stroke.width, StrokeCap.Round)
    }
}

/** 筛选按钮上的三条滑杆。 */
@Composable
private fun FilterGlyph(modifier: Modifier = Modifier, color: Color = Ink.muted) {
    Canvas(modifier) {
        val stroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
        val w = size.width
        val h = size.height
        drawLine(color, Offset(w * 0.16f, h * 0.3f), Offset(w * 0.62f, h * 0.3f), stroke.width, StrokeCap.Round)
        drawCircle(color, radius = w * 0.08f, center = Offset(w * 0.72f, h * 0.3f), style = stroke)
        drawLine(color, Offset(w * 0.38f, h * 0.7f), Offset(w * 0.84f, h * 0.7f), stroke.width, StrokeCap.Round)
        drawCircle(color, radius = w * 0.08f, center = Offset(w * 0.28f, h * 0.7f), style = stroke)
    }
}

/**
 * 全局搜索层。
 *
 * 不是独立页面：它盖在今天页上，打开时从标题附近落下来，关闭后今天页还在原位。
 * 查询、筛选都只在搜索结果里生效，不改变今天页和顶部执行按钮的范围。
 */
@Composable
internal fun GlobalSearchOverlay(
    visible: Boolean,
    accounts: List<AccountEntry>,
    states: Map<AccountRef, AccountCardState>,
    gainRefs: Set<AccountRef>,
    initialQuery: String = "",
    onDismiss: () -> Unit,
    onOpenAccount: (AccountRef) -> Unit,
    onOpenAction: (GlobalSearchAction) -> Unit,
) {
    val motion = rememberMotionScale()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by remember { mutableStateOf(AccountSearchFilter()) }
    var filterOpen by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(visible) {
        if (visible) {
            query = initialQuery
            filter = AccountSearchFilter()
            filterOpen = false
            delay(160)
            focusRequester.requestFocus()
            keyboard?.show()
        } else {
            keyboard?.hide()
        }
    }
    BackHandler(enabled = visible) {
        if (filterOpen) filterOpen = false else onDismiss()
    }

    AnimatedVisibility(
        visible = visible,
        // 01：从标题右侧放大镜的位置展开——整层轻微放大 + 下落，保留页面在背后的感觉。
        enter = fadeIn(tween(150)) +
            scaleIn(
                animationSpec = MotionToken.Page.spec(motion),
                initialScale = 0.97f,
                transformOrigin = TransformOrigin(0.82f, 0.03f),
            ) +
            slideInVertically(animationSpec = MotionToken.Page.spec(motion)) { -it / 32 },
        exit = fadeOut(tween(130)) +
            scaleOut(
                animationSpec = MotionToken.Page.spec(motion),
                targetScale = 0.98f,
                transformOrigin = TransformOrigin(0.82f, 0.03f),
            ) +
            slideOutVertically(animationSpec = MotionToken.Page.spec(motion)) { -it / 32 },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Ink.canvas)
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Column(Modifier.fillMaxSize()) {
                SearchHead(
                    query = query,
                    onQueryChange = { query = it },
                    filter = filter,
                    filterOpen = filterOpen,
                    onToggleFilter = {
                        filterOpen = !filterOpen
                        if (filterOpen) keyboard?.hide()
                    },
                    onCancel = onDismiss,
                    focusRequester = focusRequester,
                )

                if (query.isBlank() && !filter.active && !filterOpen) {
                    SearchHints(
                        onHint = { hint ->
                            if (hint == "待签到") {
                                filter = filter.copy(group = BoardGroup.PENDING)
                            } else {
                                query = hint
                            }
                        },
                    )
                }

                AnimatedVisibility(
                    visible = filterOpen,
                    enter = expandVertically(
                        expandFrom = Alignment.Top,
                        animationSpec = MotionToken.Control.spec(motion),
                    ) + fadeIn(animationSpec = MotionToken.Control.spec(motion)),
                    exit = shrinkVertically(
                        shrinkTowards = Alignment.Top,
                        animationSpec = MotionToken.Control.spec(motion),
                    ) + fadeOut(animationSpec = MotionToken.Control.spec(motion)),
                ) {
                    SearchFilterPanel(
                        accounts = accounts,
                        filter = filter,
                        onFilterChange = { filter = it },
                        resultCount = filterSearchAccounts(accounts, states, query, filter, gainRefs).size,
                    )
                }

                SearchResults(
                    modifier = Modifier.weight(1f),
                    accounts = accounts,
                    states = states,
                    gainRefs = gainRefs,
                    query = query,
                    filter = filter,
                    onFilterChange = { filter = it },
                    onOpenAccount = onOpenAccount,
                    onOpenAction = onOpenAction,
                )
            }
        }
    }
}

@Composable
private fun SearchHead(
    query: String,
    onQueryChange: (String) -> Unit,
    filter: AccountSearchFilter,
    filterOpen: Boolean,
    onToggleFilter: () -> Unit,
    onCancel: () -> Unit,
    focusRequester: FocusRequester,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 9.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(Ink.surface)
                .border(1.dp, Ink.line, RoundedCornerShape(15.dp))
                .padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchGlyph(Modifier.size(17.dp), Ink.accent)
            Spacer(Modifier.width(7.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        "搜索账号、平台或功能",
                        color = Ink.muted,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = Ink.ink,
                        fontSize = 13.sp,
                    ),
                    cursorBrush = SolidColor(Ink.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .semantics { contentDescription = "搜索账号、平台或功能" }
                        .testTag("global_search_field"),
                )
            }
            if (query.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .semantics { contentDescription = "清空搜索" }
                        .clickable(role = Role.Button) { onQueryChange("") }
                        .testTag("global_search_clear"),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(21.dp)
                            .clip(CircleShape)
                            .background(Ink.raised),
                        contentAlignment = Alignment.Center,
                    ) {
                        val clearColor = Ink.muted
                        Canvas(Modifier.size(10.dp)) {
                            val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
                            drawLine(clearColor, Offset(0f, 0f), Offset(size.width, size.height), stroke.width, StrokeCap.Round)
                            drawLine(clearColor, Offset(size.width, 0f), Offset(0f, size.height), stroke.width, StrokeCap.Round)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(48.dp)
                .semantics { contentDescription = if (filter.active) "筛选，${filter.badgeCount} 项" else "筛选" }
                .clickable(role = Role.Button) { onToggleFilter() }
                .testTag("global_search_filter"),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (filter.active) Ink.accent.copy(alpha = 0.10f) else Ink.surface)
                    .border(
                        1.dp,
                        if (filter.active) Ink.accent.copy(alpha = 0.32f) else Ink.line,
                        RoundedCornerShape(14.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                FilterGlyph(Modifier.size(18.dp), if (filter.active || filterOpen) Ink.accent else Ink.muted)
                if (filter.badgeCount > 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 4.dp, y = (-4).dp)
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(Ink.accent)
                            .border(1.5.dp, Ink.canvas, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "${filter.badgeCount}",
                            color = Ink.onAccent,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
        Box(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onCancel)
                .padding(start = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "取消",
                color = Ink.muted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchHints(onHint: (String) -> Unit) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.Center,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            Text("试试", color = Ink.muted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
        listOf("B站", "备份", "成就", "待签到").forEach { hint ->
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Button) { onHint(hint) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .border(1.dp, Ink.line, RoundedCornerShape(999.dp))
                        .background(Ink.surface)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text(hint, color = Ink.muted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchFilterPanel(
    accounts: List<AccountEntry>,
    filter: AccountSearchFilter,
    onFilterChange: (AccountSearchFilter) -> Unit,
    resultCount: Int,
) {
    val counts = remember(accounts) { accounts.groupingBy { it.platform }.eachCount() }
    val platforms = remember(counts) { Platform.entries.filter { counts[it] != null } }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .heightIn(max = 520.dp)
            .glass(20.dp, raised = false)
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
    ) {
        if (platforms.isNotEmpty()) {
            FilterLabel("平台", "可多选")
            platforms.chunked(3).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    row.forEach { platform ->
                        PlatformFilterChip(
                            platform = platform,
                            count = counts[platform] ?: 0,
                            selected = platform in filter.platforms,
                            modifier = Modifier.weight(1f),
                            onClick = { onFilterChange(filter.withPlatform(platform)) },
                        )
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
                Spacer(Modifier.height(6.dp))
            }
        }
        FilterLabel("今日状态", null)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            FilterChip("全部", filter.group == null, { onFilterChange(filter.copy(group = null)) })
            BoardGroup.order.forEach { group ->
                FilterChip(
                    group.label,
                    filter.group == group,
                    { onFilterChange(filter.copy(group = group)) },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        FilterLabel("登录态", null)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            LoginFilter.entries.forEach { login ->
                FilterChip(
                    login.label,
                    filter.login == login,
                    { onFilterChange(filter.copy(login = login)) },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("只看今天有收益", color = Ink.ink, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "按账号判断，今天真的有增量到账",
                    color = Ink.muted,
                    fontSize = 9.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Switch(
                checked = filter.onlyGain,
                onCheckedChange = { onFilterChange(filter.copy(onlyGain = it)) },
                colors = switchColors(),
                modifier = Modifier.semantics { contentDescription = "只看今天有收益" },
            )
        }
        Spacer(Modifier.height(8.dp))
        HorizontalDivider(color = Ink.line, thickness = 1.dp)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "重置筛选",
                color = Ink.muted,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clickable { onFilterChange(AccountSearchFilter()) }
                    .padding(vertical = 6.dp),
            )
            Spacer(Modifier.weight(1f))
            Text(
                "找到 $resultCount 个账号",
                color = Ink.muted,
                fontSize = 9.5.sp,
            )
        }
    }
}

@Composable
private fun FilterLabel(title: String, note: String?) {
    Row(
        modifier = Modifier.padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            color = Ink.muted,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
        )
        if (note != null) {
            Text(
                note,
                color = Ink.muted.copy(alpha = 0.75f),
                fontSize = 8.5.sp,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}

@Composable
private fun PlatformFilterChip(
    platform: Platform,
    count: Int,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Ink.accent.copy(alpha = 0.10f) else Color.Transparent)
            .border(
                1.dp,
                if (selected) Ink.accent.copy(alpha = 0.34f) else Ink.line,
                RoundedCornerShape(10.dp),
            )
            .semantics { this.selected = selected }
            .clickable(role = Role.Checkbox, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(platform.tint()))
        Spacer(Modifier.width(5.dp))
        Text(
            platform.label,
            color = if (selected) Ink.accent else Ink.muted,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            "$count",
            color = if (selected) Ink.accent else Ink.muted.copy(alpha = 0.65f),
            fontSize = 8.sp,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
        )
    }
}

@Composable
private fun SearchResults(
    modifier: Modifier = Modifier,
    accounts: List<AccountEntry>,
    states: Map<AccountRef, AccountCardState>,
    gainRefs: Set<AccountRef>,
    query: String,
    filter: AccountSearchFilter,
    onFilterChange: (AccountSearchFilter) -> Unit,
    onOpenAccount: (AccountRef) -> Unit,
    onOpenAction: (GlobalSearchAction) -> Unit,
) {
    val filtered = remember(accounts, states, gainRefs, query, filter) {
        filterSearchAccounts(accounts, states, query, filter, gainRefs)
    }
    val platformMatches = remember(query, filter) {
        if (filter.active) emptyList() else searchPlatforms(query)
    }
    val actionMatches = remember(query, filter) {
        if (filter.active) emptyList() else searchActions(query)
    }
    val counts = remember(accounts) { accounts.groupingBy { it.platform }.eachCount() }
    val allPlatforms = remember(counts) { Platform.entries.filter { counts[it] != null } }
    val showQuick = query.isBlank() && !filter.active
    val nothing = !showQuick && filtered.isEmpty() && platformMatches.isEmpty() && actionMatches.isEmpty()

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
    ) {
        if (showQuick) {
            item(key = "quick_head") { ResultHead("快捷入口", GlobalSearchAction.quick.size, "") }
            item(key = "quick_body") {
                SearchGroupCard {
                    GlobalSearchAction.quick.forEachIndexed { index, action ->
                        if (index > 0) HorizontalDivider(color = Ink.line, thickness = 1.dp)
                        SearchActionRow(action) { onOpenAction(action) }
                    }
                }
            }
            if (allPlatforms.isNotEmpty()) {
                item(key = "platform_head") {
                    Spacer(Modifier.height(11.dp))
                    ResultHead("平台", allPlatforms.size, "点平台直接筛选")
                }
                item(key = "platform_grid") {
                    SearchGroupCard {
                        PlatformGrid(
                            platforms = allPlatforms,
                            counts = counts,
                            onPlatform = { platform ->
                                if ((counts[platform] ?: 0) > 0) {
                                    onFilterChange(filter.withPlatform(platform))
                                } else {
                                    onOpenAction(GlobalSearchAction.PICKER)
                                }
                            },
                        )
                    }
                }
            }
        } else {
            if (filter.active) {
                item(key = "active_filters") {
                    ActiveFilterBar(filter = filter, onClear = { onFilterChange(AccountSearchFilter()) })
                }
            }
            if (filtered.isNotEmpty()) {
                item(key = "account_head") {
                    Spacer(Modifier.height(11.dp))
                    ResultHead("账号", filtered.size, if (filter.active) "筛选结果" else "")
                }
                item(key = "account_body") {
                    SearchGroupCard {
                        filtered.forEachIndexed { index, entry ->
                            if (index > 0) HorizontalDivider(color = Ink.line, thickness = 1.dp)
                            AccountSearchRow(
                                entry = entry,
                                state = states[entry.ref]?.kind,
                                onClick = { onOpenAccount(entry.ref) },
                            )
                        }
                    }
                }
            }
            if (platformMatches.isNotEmpty()) {
                item(key = "plat_head") {
                    Spacer(Modifier.height(11.dp))
                    ResultHead("平台", platformMatches.size, "点平台直接筛选")
                }
                item(key = "plat_body") {
                    SearchGroupCard {
                        platformMatches.forEachIndexed { index, platform ->
                            if (index > 0) HorizontalDivider(color = Ink.line, thickness = 1.dp)
                            PlatformSearchRow(
                                platform = platform,
                                count = counts[platform] ?: 0,
                                done = accounts.count { it.platform == platform && states[it.ref]?.kind == AccountState.DONE },
                                onClick = {
                                    if ((counts[platform] ?: 0) > 0) {
                                        onFilterChange(filter.withPlatform(platform))
                                    } else {
                                        onOpenAction(GlobalSearchAction.PICKER)
                                    }
                                },
                            )
                        }
                    }
                }
            }
            if (actionMatches.isNotEmpty()) {
                item(key = "action_head") {
                    Spacer(Modifier.height(11.dp))
                    ResultHead("功能", actionMatches.size, "")
                }
                item(key = "action_body") {
                    SearchGroupCard {
                        actionMatches.forEachIndexed { index, action ->
                            if (index > 0) HorizontalDivider(color = Ink.line, thickness = 1.dp)
                            SearchActionRow(action) { onOpenAction(action) }
                        }
                    }
                }
            }
            if (nothing) {
                item(key = "empty") {
                    SearchEmptyState(
                        query = query,
                        hasFilter = filter.active,
                        onClear = { onFilterChange(AccountSearchFilter()) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ResultHead(title: String, count: Int, note: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 3.dp, end = 3.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(
            title,
            color = Ink.muted,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
        )
        Text(
            "$count",
            color = Ink.accent,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 7.dp),
        )
        if (note.isNotBlank()) {
            Spacer(Modifier.weight(1f))
            Text(note, color = Ink.muted, fontSize = 9.sp)
        }
    }
}

@Composable
private fun SearchGroupCard(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .glass(18.dp, raised = false),
    ) {
        content()
    }
}

@Composable
private fun AccountSearchRow(
    entry: AccountEntry,
    state: AccountState?,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.98f)
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlatformIcon(entry.platform, iconSize = 34)
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.label,
                color = Ink.ink,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                buildString {
                    append(entry.platform.label)
                    entry.displayName
                        ?.takeIf { it.isNotBlank() && it != entry.label }
                        ?.let { append(" · ").append(it) }
                },
                color = Ink.muted,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        Text(
            stateSearchLabel(state),
            color = searchStatusColor(state),
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "›",
            color = Ink.muted.copy(alpha = 0.55f),
            fontSize = 16.sp,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

private fun stateSearchLabel(state: AccountState?): String =
    (state ?: AccountState.NONE).searchLabel()

@Composable
private fun searchStatusColor(state: AccountState?): Color = when (state) {
    AccountState.DONE -> Ink.success
    AccountState.FAILED, AccountState.EXPIRED, AccountState.NONE -> Ink.error
    AccountState.RUNNING -> Ink.accent
    else -> Ink.muted
}

@Composable
private fun PlatformSearchRow(
    platform: Platform,
    count: Int,
    done: Int,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.98f)
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlatformIcon(platform, iconSize = 34)
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(
                platform.label,
                color = Ink.ink,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            Text(
                if (count > 0) "$count 个账号 · $done 个已签" else "还没有账号",
                color = Ink.muted,
                fontSize = 10.sp,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        Text(
            if (count > 0) "筛选" else "添加",
            color = if (count > 0) Ink.muted else Ink.accent,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "›",
            color = Ink.muted.copy(alpha = 0.55f),
            fontSize = 16.sp,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

@Composable
private fun SearchActionRow(action: GlobalSearchAction, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.98f)
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(35.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Ink.raised),
            contentAlignment = Alignment.Center,
        ) {
            RowIcon(action.glyph, iconSize = 17.dp)
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(
                action.title,
                color = Ink.ink,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                action.hint,
                color = Ink.muted,
                fontSize = 10.sp,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        Text(
            "›",
            color = Ink.muted.copy(alpha = 0.55f),
            fontSize = 16.sp,
        )
    }
}

@Composable
private fun PlatformGrid(
    platforms: List<Platform>,
    counts: Map<Platform, Int>,
    onPlatform: (Platform) -> Unit,
) {
    Column(
        modifier = Modifier.padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        platforms.chunked(2).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                row.forEach { platform ->
                    PlatformCell(
                        platform = platform,
                        count = counts[platform] ?: 0,
                        modifier = Modifier.weight(1f),
                        onClick = { onPlatform(platform) },
                    )
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun PlatformCell(
    platform: Platform,
    count: Int,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .pressScale(source, pressedScale = 0.96f)
            .clip(RoundedCornerShape(13.dp))
            .background(Ink.raised.copy(alpha = 0.48f))
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlatformIcon(platform, iconSize = 27)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                platform.label,
                color = Ink.ink,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (count > 0) "$count 个账号" else "添加账号",
                color = Ink.muted,
                fontSize = 8.5.sp,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
    }
}

@Composable
private fun ActiveFilterBar(filter: AccountSearchFilter, onClear: () -> Unit) {
    val labels = buildList {
        filter.platforms.forEach { add(it.label) }
        filter.group?.let { add(it.label) }
        if (filter.login != LoginFilter.ALL) add(filter.login.label)
        if (filter.onlyGain) add("有收益")
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 2.dp, top = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            labels.take(3).forEach { label ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Ink.accent.copy(alpha = 0.10f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(label, color = Ink.accent, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            if (labels.size > 3) {
                Text("+${labels.size - 3}", color = Ink.muted, fontSize = 9.sp, modifier = Modifier.align(Alignment.CenterVertically))
            }
        }
        Text(
            "清空",
            color = Ink.muted,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clickable(onClick = onClear)
                .padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
        )
    }
}

@Composable
private fun SearchEmptyState(query: String, hasFilter: Boolean, onClear: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 55.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .glass(18.dp, raised = false),
            contentAlignment = Alignment.Center,
        ) {
            SearchGlyph(Modifier.size(23.dp), Ink.muted.copy(alpha = 0.68f))
        }
        Text(
            if (query.isBlank()) "没有匹配的账号" else "没有找到「$query」",
            color = Ink.ink,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 14.dp),
        )
        Text(
            "换个关键词，或清空筛选再试",
            color = Ink.muted,
            fontSize = 10.5.sp,
            modifier = Modifier.padding(top = 5.dp),
        )
        if (hasFilter) {
            Box(
                modifier = Modifier
                    .padding(top = 14.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Ink.ink)
                    .clickable(onClick = onClear)
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            ) {
                Text("清空筛选", color = Ink.canvas, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
