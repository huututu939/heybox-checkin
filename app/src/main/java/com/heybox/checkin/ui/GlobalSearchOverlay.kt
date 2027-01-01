package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import com.heybox.checkin.ui.theme.AppRadius
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.glass
import com.heybox.checkin.ui.theme.nativeAtmosphere
import kotlinx.coroutines.delay

/** 今天页右上角的搜索入口：44dp 玻璃圆钮，和收件箱同一套工具栏语言。 */
@Composable
internal fun SearchButton(onClick: () -> Unit) {
    ToolbarCircle(onClick = onClick, description = "搜索") {
        SearchGlyph(Modifier.size(19.dp), Ink.ink)
    }
}

/** 线框放大镜：搜索入口和空结果共用，避免两处画法不一样。 */
@Composable
internal fun SearchGlyph(modifier: Modifier = Modifier, color: Color = Ink.ink2) {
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
private fun FilterGlyph(modifier: Modifier = Modifier, color: Color = Ink.ink2) {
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
 * 全局搜索层（Native）。
 *
 * 不是独立页面：它盖在今天页上，打开时从标题附近落下来，关闭后今天页还在原位。
 * 顶部是 44dp 玻璃搜索胶囊 + 玻璃筛选圆钮 + 取消；下面按「快捷入口 / 账号 / 平台 / 功能」
 * 分组，结果都落在 26 圆角玻璃列表卡里。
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
        enter = fadeIn(MotionToken.Control.spec(motion)) +
            scaleIn(
                animationSpec = MotionToken.Page.spec(motion),
                initialScale = 0.97f,
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.82f, 0.03f),
            ) +
            slideInVertically(animationSpec = MotionToken.Page.spec(motion)) { -it / 32 },
        exit = fadeOut(MotionToken.Control.spec(motion)) +
            scaleOut(
                animationSpec = MotionToken.Page.spec(motion),
                targetScale = 0.98f,
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.82f, 0.03f),
            ) +
            slideOutVertically(animationSpec = MotionToken.Page.spec(motion)) { -it / 32 },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .nativeAtmosphere(scenic = false)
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
            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(44.dp)
                .glass(shape = RoundedCornerShape(percent = 50), raised = true)
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchGlyph(Modifier.size(16.dp), Ink.ink2)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        "搜索账号、平台或功能",
                        style = AppType.searchPlaceholder,
                        color = Ink.ink2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = AppType.searchPlaceholder.copy(color = Ink.ink),
                    cursorBrush = SolidColor(Ink.tint),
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
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(Ink.well),
                        contentAlignment = Alignment.Center,
                    ) {
                        val clearColor = Ink.ink2
                        Canvas(Modifier.size(9.dp)) {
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
                    .size(44.dp)
                    .glass(shape = CircleShape, raised = true),
                contentAlignment = Alignment.Center,
            ) {
                FilterGlyph(Modifier.size(19.dp), if (filter.active || filterOpen) Ink.tint else Ink.ink)
                if (filter.badgeCount > 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 3.dp, y = (-3).dp)
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(Ink.tint),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "${filter.badgeCount}",
                            color = Ink.onGlow,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
        Box(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onCancel)
                .padding(start = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "取消",
                style = AppType.button,
                color = Ink.ink2,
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
            .padding(start = 16.dp, end = 16.dp, bottom = 2.dp),
        verticalArrangement = Arrangement.Center,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        listOf("B站", "备份", "成就", "待签到").forEach { hint ->
            FilterChip(
                label = hint,
                selected = false,
                onClick = { onHint(hint) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchFilterPanel(
    accounts: List<AccountEntry>,
    filter: AccountSearchFilter,
    onFilterChange: (AccountSearchFilter) -> Unit,
) {
    val counts = remember(accounts) { accounts.groupingBy { it.platform }.eachCount() }
    val platforms = remember(counts) { Platform.entries.filter { counts[it] != null } }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .heightIn(max = 520.dp)
            .glass(AppRadius.Panel, raised = true)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        if (platforms.isNotEmpty()) {
            FilterLabel("平台")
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
        FilterLabel("今日状态")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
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
        Spacer(Modifier.height(10.dp))
        FilterLabel("登录态")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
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
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "只看今天有收益",
                style = AppType.rowTitle,
                color = Ink.ink,
                modifier = Modifier.weight(1f),
            )
            AppSwitch(
                checked = filter.onlyGain,
                onCheckedChange = { onFilterChange(filter.copy(onlyGain = it)) },
                contentDescription = "只看今天有收益，按账号判断今天真的有增量到账",
            )
        }
    }
}

@Composable
private fun FilterLabel(title: String) {
    Text(
        title,
        style = AppType.sectionLabel,
        color = Ink.ink2,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
private fun PlatformFilterChip(
    platform: Platform,
    count: Int,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(percent = 50)
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics { this.selected = selected }
            .clickable(role = Role.Checkbox, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .then(
                    if (selected) {
                        Modifier.shadow(
                            1.dp,
                            shape,
                            clip = false,
                            ambientColor = Color.Black.copy(alpha = 0.12f),
                            spotColor = Color.Black.copy(alpha = 0.12f),
                        )
                    } else {
                        Modifier
                    },
                )
                .clip(shape)
                .background(
                    if (selected) Ink.selected else Ink.well,
                )
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                platform.label,
                style = AppType.toolbarPill.copy(
                    fontSize = 13.sp,
                    lineHeight = 16.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (selected) Ink.ink else Ink.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                "$count",
                style = AppType.caption.copy(fontFeatureSettings = "tnum"),
                color = Ink.ink2,
            )
        }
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
                ListPanel {
                    GlobalSearchAction.quick.forEachIndexed { index, action ->
                        if (index > 0) RowDivider(inset = 60.dp)
                        SearchActionRow(action) { onOpenAction(action) }
                    }
                }
            }
            if (allPlatforms.isNotEmpty()) {
                item(key = "platform_head") { ResultHead("平台", allPlatforms.size, "") }
                item(key = "platform_grid") {
                    ListPanel {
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
                    ResultHead("账号", filtered.size, if (filter.active) "筛选结果" else "")
                }
                item(key = "account_body") {
                    ListPanel {
                        filtered.forEachIndexed { index, entry ->
                            if (index > 0) RowDivider(inset = 60.dp)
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
                item(key = "plat_head") { ResultHead("平台", platformMatches.size, "") }
                item(key = "plat_body") {
                    ListPanel {
                        platformMatches.forEachIndexed { index, platform ->
                            if (index > 0) RowDivider(inset = 60.dp)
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
                item(key = "action_head") { ResultHead("功能", actionMatches.size, "") }
                item(key = "action_body") {
                    ListPanel {
                        actionMatches.forEachIndexed { index, action ->
                            if (index > 0) RowDivider(inset = 60.dp)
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
            .padding(start = 2.dp, end = 2.dp, top = 14.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = AppType.sectionLabel, color = Ink.ink2)
        Spacer(Modifier.width(6.dp))
        Text(
            "$count",
            style = AppType.caption.copy(fontFeatureSettings = "tnum"),
            color = Ink.ink2,
        )
        if (note.isNotBlank()) {
            Spacer(Modifier.weight(1f))
            Text(note, style = AppType.caption, color = Ink.ink2)
        }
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
            .heightIn(min = 66.dp)
            .pressScale(source, pressedScale = 0.985f)
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(30.dp), contentAlignment = Alignment.CenterStart) {
            PlatformIcon(entry.platform, iconSize = 20, description = null, boxed = false)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.label,
                style = AppType.rowTitle,
                color = Ink.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                buildString {
                    append(entry.platform.label)
                    entry.displayName
                        ?.takeIf { it.isNotBlank() && it != entry.label }
                        ?.let { append(" · ").append(it) }
                },
                style = AppType.rowSub,
                color = Ink.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            stateSearchLabel(state),
            style = AppType.rowSub.copy(fontWeight = FontWeight.SemiBold),
            color = searchStatusColor(state),
            maxLines = 1,
        )
        Spacer(Modifier.width(5.dp))
        ChevronIcon(Modifier.size(13.dp), color = Ink.ink2, strokeWidth = 1.8.dp)
    }
}

private fun stateSearchLabel(state: AccountState?): String =
    (state ?: AccountState.NONE).searchLabel()

@Composable
private fun searchStatusColor(state: AccountState?): Color = when (state) {
    AccountState.DONE -> Ink.success
    AccountState.FAILED, AccountState.EXPIRED, AccountState.NONE -> Ink.error
    AccountState.RUNNING -> Ink.accentText
    else -> Ink.ink2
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
            .heightIn(min = 66.dp)
            .pressScale(source, pressedScale = 0.985f)
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(30.dp), contentAlignment = Alignment.CenterStart) {
            PlatformIcon(platform, iconSize = 20, description = null, boxed = false)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                platform.label,
                style = AppType.rowTitle,
                color = Ink.ink,
                maxLines = 1,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                if (count > 0) "$count 个账号 · $done 个已签" else "还没有账号",
                style = AppType.rowSub,
                color = Ink.ink2,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            if (count > 0) "筛选" else "添加",
            style = AppType.rowSub.copy(fontWeight = FontWeight.SemiBold),
            color = if (count > 0) Ink.ink2 else Ink.accentText,
            maxLines = 1,
        )
        Spacer(Modifier.width(5.dp))
        ChevronIcon(Modifier.size(13.dp), color = Ink.ink2, strokeWidth = 1.8.dp)
    }
}

@Composable
private fun SearchActionRow(action: GlobalSearchAction, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (action.hint.isNotBlank()) 66.dp else 54.dp)
            .pressScale(source, pressedScale = 0.985f)
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(30.dp), contentAlignment = Alignment.CenterStart) {
            RowIcon(action.glyph, iconSize = 18.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                action.title,
                style = AppType.rowTitle,
                color = Ink.ink,
            )
            if (action.hint.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    action.hint,
                    style = AppType.rowSub,
                    color = Ink.ink2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        ChevronIcon(Modifier.size(13.dp), color = Ink.ink2, strokeWidth = 1.8.dp)
    }
}

@Composable
private fun PlatformGrid(
    platforms: List<Platform>,
    counts: Map<Platform, Int>,
    onPlatform: (Platform) -> Unit,
) {
    Column(
        modifier = Modifier.padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        platforms.chunked(2).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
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
            .clip(RoundedCornerShape(AppRadius.Tile))
            .background(Ink.well)
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlatformIcon(platform, iconSize = 20, description = null, boxed = false)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                platform.label,
                style = AppType.rowSub.copy(fontWeight = FontWeight.Medium),
                color = Ink.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(1.dp))
            Text(
                if (count > 0) "$count 个账号" else "添加账号",
                style = AppType.caption,
                color = Ink.ink2,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
            .padding(start = 2.dp, top = 6.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            labels.take(3).forEach { label ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .background(Ink.glow.copy(alpha = 0.28f))
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                ) {
                    Text(
                        label,
                        style = AppType.caption.copy(fontWeight = FontWeight.Medium),
                        color = Ink.ink,
                    )
                }
            }
            if (labels.size > 3) {
                Text(
                    "+${labels.size - 3}",
                    style = AppType.caption,
                    color = Ink.ink2,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }
        }
        TextAction(
            text = "清空",
            onClick = onClear,
            color = Ink.accentText,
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
                .glass(shape = CircleShape, raised = true),
            contentAlignment = Alignment.Center,
        ) {
            SearchGlyph(Modifier.size(22.dp), Ink.ink2)
        }
        Text(
            if (query.isBlank()) "没有匹配的账号" else "没有找到「$query」",
            style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold),
            color = Ink.ink,
            modifier = Modifier.padding(top = 14.dp),
        )
        if (hasFilter) {
            Box(
                modifier = Modifier
                    .padding(top = 14.dp)
                    .width(150.dp),
            ) {
                GlowButton(text = "清空筛选", onClick = onClear)
            }
        }
    }
}
