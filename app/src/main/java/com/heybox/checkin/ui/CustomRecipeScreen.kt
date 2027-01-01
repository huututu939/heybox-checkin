package com.heybox.checkin.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.core.platform.Platforms
import com.heybox.checkin.core.recipe.MAX_RECIPE_YAML_BYTES
import com.heybox.checkin.core.recipe.Recipe
import com.heybox.checkin.core.recipe.RecipeEngine
import com.heybox.checkin.core.recipe.RecipeResult
import com.heybox.checkin.core.recipe.RecipeValidationException
import com.heybox.checkin.core.recipe.RecipeYaml
import com.heybox.checkin.core.recipe.initiallyRequiredCredentialKeys
import com.heybox.checkin.core.script.Script
import com.heybox.checkin.core.script.ScriptYaml
import com.heybox.checkin.data.CustomKind
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AgentModeState
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.CustomAccount
import com.heybox.checkin.data.CustomDraft
import com.heybox.checkin.data.CustomStore
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.MAX_CUSTOM_SLOTS
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.PlatformStore
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.AppRadius
import com.heybox.checkin.ui.theme.glass
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.glass
import com.heybox.checkin.work.Scheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ReviewOrigin { List, Import, Detail }

private sealed interface CustomRoute {
    data object List : CustomRoute
    data class Import(val yaml: String = "", val updateSlot: Int? = null) : CustomRoute
    data class Review(
        val yaml: String,
        val updateSlot: Int?,
        val origin: ReviewOrigin = ReviewOrigin.Import,
    ) : CustomRoute
    data class Detail(val slot: Int) : CustomRoute
    data object Agent : CustomRoute
    data class ScriptImport(val yaml: String = "") : CustomRoute
    data class ScriptReview(
        val script: Script,
        val yaml: String,
        val builtin: Boolean,
        /** 来自脚本 Tab 的待确认草稿（Agent 写入）：返回时回列表而不是导入页。 */
        val fromDraft: Boolean = false,
    ) : CustomRoute
    data class ScriptDetail(val slot: Int) : CustomRoute
    data class ScriptLogs(val slot: Int) : CustomRoute
}

internal enum class CustomListTab { RECIPE, SCRIPT }

/**
 * 自定义配方：入口在「添加平台」页末尾。
 *
 * 列表 → 粘贴/导入 YAML → 核对摘要 → 填凭据与试运行 → 确认启用；
 * 已启用的配方有详情页（试运行、更新、导出、停用/开启、删除）。
 * Agent 模式从本页进入，只写草稿，启用必须在这里由用户点。
 */
@Composable
internal fun CustomRecipeScreen(
    onBack: () -> Unit,
    onAccountsChanged: () -> Unit,
    initialSlot: Int? = null,
) {
    val context = LocalContext.current
    val store = remember { CustomStore(context) }
    var listTab by remember { mutableStateOf(CustomListTab.RECIPE) }
    var route by remember {
        mutableStateOf<CustomRoute>(
            when {
                initialSlot == null -> CustomRoute.List
                store.account(AccountRef(Platform.CUSTOM, initialSlot))?.kind == CustomKind.SCRIPT ->
                    CustomRoute.ScriptDetail(initialSlot)
                else -> CustomRoute.Detail(initialSlot)
            },
        )
    }
    var tick by remember { mutableIntStateOf(0) }
    val refresh = { tick++ }

    fun closeDetail() {
        // 从账号详情直接进来的：返回直接回来源页，不用先经过配方列表
        if (initialSlot != null) onBack() else route = CustomRoute.List
    }

    fun closeScriptDetail() {
        if (initialSlot != null) {
            onBack()
        } else {
            listTab = CustomListTab.SCRIPT
            route = CustomRoute.List
        }
    }

    fun goBack() {
        route = when (val current = route) {
            CustomRoute.List -> {
                onBack()
                return
            }
            is CustomRoute.Detail -> {
                closeDetail()
                return
            }
            is CustomRoute.Agent -> CustomRoute.List
            is CustomRoute.Import ->
                if (current.updateSlot != null) CustomRoute.Detail(current.updateSlot) else CustomRoute.List
            is CustomRoute.Review -> when (current.origin) {
                ReviewOrigin.List -> CustomRoute.List
                ReviewOrigin.Detail -> current.updateSlot?.let { CustomRoute.Detail(it) } ?: CustomRoute.List
                ReviewOrigin.Import -> CustomRoute.Import(current.yaml, current.updateSlot)
            }
            is CustomRoute.ScriptImport -> {
                listTab = CustomListTab.SCRIPT
                CustomRoute.List
            }
            is CustomRoute.ScriptReview -> {
                listTab = CustomListTab.SCRIPT
                if (current.builtin || current.fromDraft) CustomRoute.List else CustomRoute.ScriptImport(current.yaml)
            }
            is CustomRoute.ScriptDetail -> {
                closeScriptDetail()
                return
            }
            is CustomRoute.ScriptLogs -> CustomRoute.ScriptDetail(current.slot)
        }
    }

    BackHandler { goBack() }

    when (val current = route) {
        CustomRoute.List -> CustomRecipeListPage(
            context = context,
            store = store,
            tick = tick,
            listTab = listTab,
            onListTabChange = { listTab = it },
            onBack = onBack,
            onImport = { route = CustomRoute.Import(yaml = it ?: "", updateSlot = null) },
            onOpenDraft = { draft ->
                route = CustomRoute.Review(
                    yaml = draft.yaml,
                    updateSlot = if (draft.pendingForEnabled) {
                        store.accounts().firstOrNull { it.recipeId == draft.recipeId }?.slot
                    } else {
                        null
                    },
                    origin = ReviewOrigin.List,
                )
            },
            onOpenAccount = { route = CustomRoute.Detail(it.slot) },
            onAgent = { route = CustomRoute.Agent },
            onScriptImport = { yaml -> route = CustomRoute.ScriptImport(yaml = yaml.orEmpty()) },
            onOpenScriptAccount = { route = CustomRoute.ScriptDetail(it.slot) },
            onOpenBuiltinScript = { script -> route = CustomRoute.ScriptReview(script, "", builtin = true) },
            onOpenScriptDraft = { draft ->
                val script = runCatching { ScriptYaml.parse(draft.yaml, builtIn = false) }.getOrNull()
                if (script != null) {
                    route = CustomRoute.ScriptReview(script, draft.yaml, builtin = false, fromDraft = true)
                }
            },
        )
        is CustomRoute.Import -> RecipeImportPage(
            context = context,
            store = store,
            initialYaml = current.yaml,
            updateSlot = current.updateSlot,
            onBack = { goBack() },
            onReview = { yaml, updateSlot ->
                route = CustomRoute.Review(yaml, updateSlot, origin = ReviewOrigin.Import)
            },
        )
        is CustomRoute.Review -> RecipeReviewPage(
            context = context,
            store = store,
            yaml = current.yaml,
            updateSlot = current.updateSlot,
            onBack = { goBack() },
            onEnabled = { slot ->
                onAccountsChanged()
                refresh()
                route = CustomRoute.Detail(slot)
            },
        )
        is CustomRoute.Detail -> RecipeDetailPage(
            context = context,
            store = store,
            slot = current.slot,
            tick = tick,
            onBack = { closeDetail() },
            onAccountsChanged = onAccountsChanged,
            onRefresh = { refresh() },
            onTest = { route = CustomRoute.Review(it.yaml, current.slot, origin = ReviewOrigin.Detail) },
            onUpdate = { route = CustomRoute.Import(it.yaml, current.slot) },
            onDeleted = {
                onAccountsChanged()
                refresh()
                closeDetail()
            },
        )
        CustomRoute.Agent -> AgentModeScreen(onBack = { route = CustomRoute.List; refresh() })
        is CustomRoute.ScriptImport -> ScriptImportPage(
            context = context,
            initialYaml = current.yaml,
            onBack = { goBack() },
            onParsed = { script, yaml -> route = CustomRoute.ScriptReview(script, yaml, builtin = false) },
        )
        is CustomRoute.ScriptReview -> ScriptReviewPage(
            context = context,
            store = store,
            script = current.script,
            yaml = current.yaml,
            builtin = current.builtin,
            onBack = { goBack() },
            onEnabled = { slot ->
                onAccountsChanged()
                refresh()
                listTab = CustomListTab.SCRIPT
                route = CustomRoute.ScriptDetail(slot)
            },
        )
        is CustomRoute.ScriptDetail -> ScriptDetailPage(
            context = context,
            store = store,
            slot = current.slot,
            tick = tick,
            onBack = { closeScriptDetail() },
            onRefresh = { refresh() },
            onAccountsChanged = onAccountsChanged,
            onOpenLog = { route = CustomRoute.ScriptLogs(current.slot) },
            onDeleted = {
                onAccountsChanged()
                refresh()
                listTab = CustomListTab.SCRIPT
                if (initialSlot != null) onBack() else route = CustomRoute.List
            },
        )
        is CustomRoute.ScriptLogs -> LogScreen(onBack = { route = CustomRoute.ScriptDetail(current.slot) })
    }
}

/* ------------------------------------------------------------------ 列表 */

@Composable
private fun CustomRecipeListPage(
    context: Context,
    store: CustomStore,
    tick: Int,
    listTab: CustomListTab,
    onListTabChange: (CustomListTab) -> Unit,
    onBack: () -> Unit,
    onImport: (String?) -> Unit,
    onOpenDraft: (CustomDraft) -> Unit,
    onOpenAccount: (CustomAccount) -> Unit,
    onAgent: () -> Unit,
    onScriptImport: (String?) -> Unit,
    onOpenScriptAccount: (CustomAccount) -> Unit,
    onOpenBuiltinScript: (Script) -> Unit,
    onOpenScriptDraft: (CustomDraft) -> Unit,
) {
    val accounts = remember(tick) {
        store.accounts().filter { it.kind == CustomKind.RECIPE }
    }
    val accountReady = remember(tick) {
        accounts.associate { it.slot to store.hasCredentials(AccountRef(Platform.CUSTOM, it.slot)) }
    }
    val drafts = remember(tick) {
        store.drafts().filter { it.kind == CustomKind.RECIPE }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        BackRow(onBack)
        Spacer(Modifier.height(10.dp))
        Text("自定义配方", style = AppType.pageTitle, color = Ink.ink)
        Spacer(Modifier.height(12.dp))
        SegmentedControl(
            options = CustomListTab.entries,
            selected = listTab,
            onSelect = onListTabChange,
            label = { if (it == CustomListTab.RECIPE) "配方" else "脚本" },
        )
        Spacer(Modifier.height(14.dp))

        if (listTab == CustomListTab.SCRIPT) {
            ScriptListContent(
                context = context,
                store = store,
                tick = tick,
                onImport = onScriptImport,
                onOpenAccount = onOpenScriptAccount,
                onOpenBuiltin = onOpenBuiltinScript,
                onOpenDraft = onOpenScriptDraft,
            )
            Spacer(Modifier.height(30.dp))
            return@Column
        }

        if (accounts.isEmpty() && drafts.isEmpty()) {
            PanelBlock {
                Text("还没有自定义配方", style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = Ink.ink)
            }
            Spacer(Modifier.height(14.dp))
        }

        if (accounts.isNotEmpty()) {
            GroupLabel("已启用 · ${accounts.size}/$MAX_CUSTOM_SLOTS")
            accounts.forEach { account ->
                CustomAccountRow(
                    account = account,
                    ready = accountReady[account.slot] == true,
                    onClick = { onOpenAccount(account) },
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        if (drafts.isNotEmpty()) {
            GroupLabel("草稿 · ${drafts.size}")
            drafts.forEach { draft ->
                CustomDraftRow(draft = draft, onClick = { onOpenDraft(draft) })
                Spacer(Modifier.height(10.dp))
            }
        }

        Spacer(Modifier.height(6.dp))
        PrimaryButton("粘贴 / 导入 YAML", onClick = { onImport(null) })
        Spacer(Modifier.height(10.dp))
        AgentEntryRow(onClick = onAgent)
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun CustomAccountRow(
    account: CustomAccount,
    ready: Boolean,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.98f)
            .glass(AppRadius.Panel, raised = true)
            .clickable(interactionSource = source, onClick = onClick, role = Role.Button)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlatformIcon(platform = Platform.CUSTOM, iconSize = 32)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                account.alias.ifBlank { account.name },
                style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                color = Ink.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                hostOf(account.baseUrl),
                style = AppType.rowSub,
                color = Ink.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!ready) {
            Spacer(Modifier.width(8.dp))
            Text(
                "待填凭据",
                style = AppType.caption,
                color = Ink.accentText,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Ink.tint.copy(alpha = 0.13f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        Spacer(Modifier.width(6.dp))
        Text("›", style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = Ink.ink2, fontSize = 18.sp)
    }
}

@Composable
private fun CustomDraftRow(
    draft: CustomDraft,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.98f)
            .glass(AppRadius.Panel, raised = true)
            .clickable(interactionSource = source, onClick = onClick, role = Role.Button)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val accent = Ink.tint
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(accent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(16.dp)) {
                val stroke = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                drawLine(accent, androidx.compose.ui.geometry.Offset(size.width * 0.2f, size.height * 0.22f), androidx.compose.ui.geometry.Offset(size.width * 0.8f, size.height * 0.22f), stroke.width, StrokeCap.Round)
                drawLine(accent, androidx.compose.ui.geometry.Offset(size.width * 0.2f, size.height * 0.5f), androidx.compose.ui.geometry.Offset(size.width * 0.8f, size.height * 0.5f), stroke.width, StrokeCap.Round)
                drawLine(accent, androidx.compose.ui.geometry.Offset(size.width * 0.2f, size.height * 0.78f), androidx.compose.ui.geometry.Offset(size.width * 0.55f, size.height * 0.78f), stroke.width, StrokeCap.Round)
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                draft.name.ifBlank { draft.recipeId },
                style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                color = Ink.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                hostOf(draft.baseUrl),
                style = AppType.rowSub,
                color = Ink.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (draft.pendingForEnabled) {
            Spacer(Modifier.width(8.dp))
            Text(
                "待更新",
                style = AppType.caption,
                color = Ink.accentText,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Ink.tint.copy(alpha = 0.13f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun AgentEntryRow(onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val running = AgentModeState.running
    val connected = AgentModeState.connectedHost
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.98f)
            .glass(AppRadius.Panel, raised = true)
            .clickable(interactionSource = source, onClick = onClick, role = Role.Button)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AgentGlyph(iconSize = 32)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("Agent 模式", style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = Ink.ink, fontSize = 14.sp)
            Spacer(Modifier.height(2.dp))
            Text(
                when {
                    running && connected != null -> "运行中 · 已连接 $connected"
                    running -> "运行中 · 等待连接"
                    else -> "未开启 · 让电脑上的 Agent 写配方草稿"
                },
                style = AppType.rowSub,
                color = if (running) Ink.success else Ink.ink2,
            )
        }
        Text("›", style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = Ink.ink2, fontSize = 18.sp)
    }
}

/* ------------------------------------------------------------------ 导入 */

@Composable
private fun RecipeImportPage(
    context: Context,
    store: CustomStore,
    initialYaml: String,
    updateSlot: Int?,
    onBack: () -> Unit,
    onReview: (String, Int?) -> Unit,
) {
    var yaml by remember(initialYaml) { mutableStateOf(initialYaml) }
    var error by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            }.getOrNull()
            when {
                text == null -> error = "读取文件失败"
                text.toByteArray(Charsets.UTF_8).size > MAX_RECIPE_YAML_BYTES -> error = "文件超过 256 KB"
                else -> {
                    yaml = text
                    error = null
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        BackRow(onBack)
        Spacer(Modifier.height(10.dp))
        Text(
            if (updateSlot != null) "更新配方" else "粘贴配方",
            style = AppType.pageTitle,
            color = Ink.ink,
        )
        Spacer(Modifier.height(14.dp))
        OutlinedTextField(
            value = yaml,
            onValueChange = {
                yaml = it
                error = null
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(360.dp),
            textStyle = AppType.rowSub.copy(
                fontFamily = FontFamily.Monospace,
                lineHeight = 17.sp,
                color = Ink.ink,
            ),
            placeholder = {
                Text(
                    "schema: heybox-recipe/1\nid: example-site.daily\nname: 示例站签到\nbaseUrl: https://example-site.invalid\n...",
                    style = AppType.rowSub.copy(
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 17.sp,
                    ),
                    color = Ink.ink2,
                )
            },
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = Ink.well.copy(alpha = 0.55f),
                unfocusedContainerColor = Ink.well.copy(alpha = 0.55f),
                focusedBorderColor = Ink.tint,
                unfocusedBorderColor = Ink.hairline,
                focusedTextColor = Ink.ink,
                unfocusedTextColor = Ink.ink,
                cursorColor = Ink.tint,
            ),
        )
        error?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = AppType.rowSub, color = Ink.error, fontSize = 11.5.sp)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlineButton(
                text = "从文件导入",
                onClick = {
                    // 文件选择器在系统侧：「最近任务隐藏」开启时离开瞬间任务会被结束，
                    // 选完回来的回调就丢了——和其他外部跳转一样先置位
                    MainActivity.skipHideOnLeave = true
                    runCatching { launcher.launch(arrayOf("*/*")) }
                        .onFailure { MainActivity.skipHideOnLeave = false }
                },
                modifier = Modifier.weight(1f),
            )
            PrimaryButton(
                text = "解析并校验",
                onClick = {
                    val text = yaml.trim()
                    if (text.isEmpty()) {
                        error = "请先粘贴配方 YAML"
                        return@PrimaryButton
                    }
                    val recipe = try {
                        RecipeYaml.parse(text)
                    } catch (e: RecipeValidationException) {
                        error = "校验失败：${e.message}"
                        return@PrimaryButton
                    } catch (e: Exception) {
                        error = "校验失败：${e.message?.take(80) ?: e.javaClass.simpleName}"
                        return@PrimaryButton
                    }
                    if (updateSlot != null) {
                        val existing = store.account(AccountRef(Platform.CUSTOM, updateSlot))
                        if (existing == null) {
                            error = "找不到要更新的配方"
                            return@PrimaryButton
                        }
                        if (recipe.id != existing.recipeId) {
                            error = "更新配方时不能改 id（应为 ${existing.recipeId}）"
                            return@PrimaryButton
                        }
                        if (existing.yaml.trim() != text) {
                            runCatching { store.putDraft(text) }.onFailure {
                                error = "保存草稿失败：${it.message?.take(60) ?: it.javaClass.simpleName}"
                                return@PrimaryButton
                            }
                        }
                    } else {
                        runCatching { store.putDraft(text) }.onFailure {
                            error = "保存草稿失败：${it.message?.take(60) ?: it.javaClass.simpleName}"
                            return@PrimaryButton
                        }
                    }
                    onReview(text, updateSlot)
                },
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(30.dp))
    }
}

/* ------------------------------------------------------------------ 核对 / 凭据 / 试跑 / 启用 */

@Composable
private fun RecipeReviewPage(
    context: Context,
    store: CustomStore,
    yaml: String,
    updateSlot: Int?,
    onBack: () -> Unit,
    onEnabled: (Int) -> Unit,
) {
    val recipe = remember(yaml) {
        runCatching { RecipeYaml.parse(yaml) }.getOrNull()
    }
    if (recipe == null) {
        Column(
            Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(8.dp))
            BackRow(onBack)
            Spacer(Modifier.height(18.dp))
            Text("配方校验失败", style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = Ink.error)
            Spacer(Modifier.height(6.dp))
            Text("请返回修改 YAML。", style = AppType.rowSub, color = Ink.ink2)
        }
        return
    }

    val existingAccount = remember(updateSlot) {
        updateSlot?.let { store.account(AccountRef(Platform.CUSTOM, it)) }
    }
    val existingRecipe = remember(existingAccount?.yaml) {
        existingAccount?.let { runCatching { RecipeYaml.parse(it.yaml) }.getOrNull() }
    }
    val initialCredentials = remember(recipe.id, recipe.origin) {
        store.credentialsFor(recipe.id, recipe.origin)
    }
    val requiredKeys = remember(recipe) { recipe.initiallyRequiredCredentialKeys() }
    val credValues = remember(recipe.id, recipe.origin) {
        mutableStateMapOf<String, String>().apply {
            recipe.credential.allKeys.forEach { key -> put(key, initialCredentials[key].orEmpty()) }
        }
    }
    var testing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<RecipeResult?>(null) }
    var showConfirm by remember { mutableStateOf(false) }
    var targetSlot by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()

    val changedOriginOrKeys = existingRecipe != null && (
        existingRecipe.origin != recipe.origin ||
            existingRecipe.credential.allKeys.toSet() != recipe.credential.allKeys.toSet()
        )

    fun runTest() {
        val missing = recipe.credential.allKeys.filter { it in requiredKeys && credValues[it].isNullOrBlank() }
        if (missing.isNotEmpty()) {
            error = "请先填写凭据：${missing.joinToString("、")}"
            return
        }
        val values = LinkedHashMap<String, String>()
        recipe.credential.allKeys.forEach { values[it] = credValues[it].orEmpty() }
        testing = true
        error = null
        result = null
        val slotForEnv = updateSlot ?: AccountRegistry.freeSlot(context, Platform.CUSTOM) ?: 0
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                try {
                    if (values.isNotEmpty()) store.setCredentials(recipe.id, recipe.origin, values)
                    RecipeEngine.run(
                        recipe = recipe,
                        credentials = store.credentialsFor(recipe.id, recipe.origin),
                        transport = Platforms.transport(context),
                        allowHttpDomains = store.allowHttpDomains(),
                        slot = slotForEnv.toLong(),
                        userAgent = Platforms.webViewUserAgent(context),
                        totalTimeoutMs = 30_000L,
                    )
                } catch (e: Exception) {
                    val message = e.message?.lineSequence()?.firstOrNull()?.take(120)
                        ?.takeIf { it.isNotBlank() } ?: "试运行失败"
                    RecipeResult(
                        success = false,
                        summary = message,
                        error = message,
                        errorKind = FailureKind.OTHER,
                    )
                }
            }
            testing = false
            result = outcome
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        BackRow(onBack)
        Spacer(Modifier.height(10.dp))
        Text(
            if (existingAccount != null) "更新配方" else "核对配方",
            style = AppType.pageTitle,
            color = Ink.ink,
        )
        Spacer(Modifier.height(12.dp))

        PanelBlock {
            SummaryLine("名称", recipe.name)
            SummaryLine("目标域名", hostOf(recipe.baseUrl), mono = true)
            SummaryLine(
                "凭据",
                credentialSummary(recipe),
            )
            SummaryLine(
                "步骤",
                recipe.steps.joinToString(" → ") { step ->
                    if (step.condition != null) "${step.name}（有条件）" else step.name
                },
            )
            if (recipe.rewards.isNotEmpty()) {
                SummaryLine("奖励", recipe.rewards.joinToString(" · ") { "${it.label}（${it.unit.ifBlank { "-" }}）" })
            }
            if (recipe.failures.isNotEmpty()) {
                SummaryLine(
                    "失败映射",
                    recipe.failures.joinToString("\n") { rule ->
                        val kindLabel = if (rule.already) "已签过" else rule.kind.label
                        "${rule.kind.key} / $kindLabel → ${rule.message}"
                    },
                )
            }
            if (recipe.summary != null) {
                SummaryLine("摘要", recipe.summary, mono = true)
            }
        }
        Spacer(Modifier.height(12.dp))

        if (recipe.credential.allKeys.isNotEmpty() || changedOriginOrKeys) {
            NoticeBox(
                title = if (changedOriginOrKeys) "目标域名或凭据键已变更" else "凭据只发往同源地址",
                body = buildString {
                    if (changedOriginOrKeys) append("旧凭据已作废，保存后需要重新填写；")
                    append("cred.* 只能代入与 baseUrl 同域的请求，改域名或凭据键后旧凭据作废。凭据用 Keystore 加密保存，Agent、日志与导出都读不到值。")
                },
                color = Ink.accentText,
            )
            Spacer(Modifier.height(14.dp))
        }

        if (recipe.credential.allKeys.isNotEmpty()) {
            GroupLabel("填写凭据", first = false)
            Spacer(Modifier.height(8.dp))
            for (key in recipe.credential.allKeys) {
                val isCookie = recipe.credential.isCookie(key)
                val optional = key !in requiredKeys
                Text(
                    "$key · ${if (isCookie) "Cookie" else "Secret"}${if (optional) " · 可留空" else ""}",
                    style = AppType.caption,
                    color = Ink.ink2,
                )
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = credValues[key] ?: "",
                    onValueChange = {
                        credValues[key] = it
                        result = null
                        error = null
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = AppType.note.copy(
                        fontFamily = FontFamily.Monospace,
                        color = Ink.ink,
                    ),
                    placeholder = {
                        Text(
                            if (isCookie) "Cookie 值" else "Secret 值",
                            style = AppType.rowSub,
                            color = Ink.ink2,
                        )
                    },
                    trailingIcon = {
                        TextButton(onClick = {
                            readClipboard(context)?.let {
                                credValues[key] = it
                                result = null
                                error = null
                            }
                        }) {
                            Text("粘贴", style = AppType.rowSub, color = Ink.accentText, fontSize = 12.sp)
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = Ink.well.copy(alpha = 0.55f),
                        unfocusedContainerColor = Ink.well.copy(alpha = 0.55f),
                        focusedBorderColor = Ink.tint,
                        unfocusedBorderColor = Ink.hairline,
                        focusedTextColor = Ink.ink,
                        unfocusedTextColor = Ink.ink,
                        cursorColor = Ink.tint,
                    ),
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        error?.let {
            Text(it, style = AppType.rowSub, color = Ink.error)
            Spacer(Modifier.height(8.dp))
        }
        result?.let { outcome ->
            TestResultCard(recipe, outcome)
            Spacer(Modifier.height(12.dp))
        }

        if (result?.success == true && !testing) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlineButton(
                    text = "再试一次",
                    onClick = { runTest() },
                    modifier = Modifier.weight(1f),
                )
                PrimaryButton(
                    text = if (existingAccount != null) "更新并启用" else "启用配方",
                    onClick = {
                        val existingSameId = store.accounts().firstOrNull { it.recipeId == recipe.id }
                        val slot = existingSameId?.slot
                            ?: updateSlot
                            ?: AccountRegistry.freeSlot(context, Platform.CUSTOM)
                        if (slot == null) {
                            ToastCenter.show(context, "自定义槽位已满（$MAX_CUSTOM_SLOTS/$MAX_CUSTOM_SLOTS）", ToastKind.Error)
                            return@PrimaryButton
                        }
                        targetSlot = slot
                        showConfirm = true
                    },
                    modifier = Modifier.weight(1.2f),
                )
            }
        } else {
            PrimaryButton(
                text = if (testing) "正在试运行…" else "试运行",
                onClick = { runTest() },
                enabled = !testing,
            )
        }
        Spacer(Modifier.height(30.dp))
    }

    if (showConfirm) {
        val slot = targetSlot ?: 0
        GlassDialog(onDismissRequest = { showConfirm = false }, scrollable = true) {
            DialogTitle(
                if (existingAccount != null) "更新「${recipe.name}」？" else "启用「${recipe.name}」？",
            )
            Spacer(Modifier.height(8.dp))
            DialogBody(
                if (existingAccount != null) {
                    "会更新槽位 ${slot + 1}/$MAX_CUSTOM_SLOTS 的配方并保留账号历史。"
                } else {
                    "会占用自定义槽位 ${slot + 1}/$MAX_CUSTOM_SLOTS，并纳入定时执行与一键执行。"
                },
            )
            DialogActions(
                primary = if (existingAccount != null) "更新并启用" else "启用",
                onPrimary = {
                    val saved = runCatching { store.enable(recipe, yaml, slot) }.getOrNull()
                    if (saved == null) {
                        showConfirm = false
                        ToastCenter.show(context, "启用失败：槽位不合法或凭据保存失败", ToastKind.Error)
                        return@DialogActions
                    }
                    val ref = AccountRef(Platform.CUSTOM, slot)
                    val platformStore = PlatformStore(context)
                    platformStore.clearExpired(ref)
                    platformStore.clearExpiresAt(ref)
                    platformStore.resetRetry(ref)
                    if (SessionStore(context).scheduledEnabled() && !AccountRegistry.ranToday(context, ref)) {
                        Scheduler.scheduleNext(context, ref)
                    }
                    showConfirm = false
                    ToastCenter.show(context, "已启用 · 占用槽位 ${slot + 1}/$MAX_CUSTOM_SLOTS", ToastKind.Ok)
                    onEnabled(slot)
                },
                secondary = "取消",
                onSecondary = { showConfirm = false },
            )
        }
    }
}

/* ------------------------------------------------------------------ 详情 */

@Composable
private fun RecipeDetailPage(
    context: Context,
    store: CustomStore,
    slot: Int,
    tick: Int,
    onBack: () -> Unit,
    onAccountsChanged: () -> Unit,
    onRefresh: () -> Unit,
    onTest: (CustomAccount) -> Unit,
    onUpdate: (CustomAccount) -> Unit,
    onDeleted: () -> Unit,
) {
    val ref = AccountRef(Platform.CUSTOM, slot)
    val account = remember(tick) { store.account(ref) }
    if (account == null) {
        Column(
            Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(8.dp))
            BackRow(onBack)
            Spacer(Modifier.height(18.dp))
            Text("配方不存在或已删除", style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = Ink.ink2)
        }
        return
    }
    val ready = remember(tick, account.yaml) { store.hasCredentials(ref) }
    val paused = remember(tick) { AccountRegistry.paused(context, ref) }
    val recipe = remember(account.yaml) { runCatching { RecipeYaml.parse(account.yaml) }.getOrNull() }
    val lastResult = remember(tick) { AccountRegistry.lastResult(context, ref) }
    val title = account.alias.ifBlank { account.name }
    var showExport by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        BackRow(onBack)
        Spacer(Modifier.height(10.dp))
        Text(title, style = AppType.pageTitle, color = Ink.ink)
        Spacer(Modifier.height(4.dp))
        Text(
            "槽位 ${slot + 1}/$MAX_CUSTOM_SLOTS",
            style = AppType.caption.copy(fontFeatureSettings = "tnum"),
            color = Ink.ink2,
        )
        Spacer(Modifier.height(14.dp))

        PanelBlock {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlatformIcon(platform = Platform.CUSTOM, iconSize = 34)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(hostOf(account.baseUrl), style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = Ink.ink, fontSize = 14.sp)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        when {
                            !ready -> "凭据待填写"
                            paused -> "自动签到已暂停"
                            else -> "凭据已保存"
                        },
                        style = AppType.rowSub,
                        color = when {
                            !ready || paused -> Ink.accentText
                            else -> Ink.success
                        },
                    )
                    if (recipe != null && recipe.credential.allKeys.isNotEmpty()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "凭据键：${recipe.credential.allKeys.joinToString("、")}",
                            style = AppType.rowSub,
                            color = Ink.ink2,
                        )
                    }
                }
            }
            if (!lastResult.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "最近：$lastResult",
                    style = AppType.rowSub,
                    color = Ink.ink2,
                )
            }
        }
        Spacer(Modifier.height(14.dp))

        GroupLabel("操作")
        DetailActionRow(
            text = "试运行 / 填写凭据",
            onClick = { onTest(account) },
        )
        Spacer(Modifier.height(8.dp))
        DetailActionRow(
            text = "更新配方",
            onClick = { onUpdate(account) },
        )
        Spacer(Modifier.height(8.dp))
        DetailActionRow(
            text = "导出 / 分享 YAML",
            onClick = { showExport = true },
        )
        Spacer(Modifier.height(8.dp))
        DetailActionRow(
            text = if (paused) "恢复自动签到" else "暂停自动签到",
            onClick = {
                val newPaused = !paused
                AccountRegistry.setPaused(context, ref, newPaused)
                if (newPaused) {
                    Scheduler.cancel(context, ref)
                } else if (SessionStore(context).scheduledEnabled() && AccountRegistry.hasCredentials(context, ref)) {
                    Scheduler.scheduleNext(context, ref)
                }
                ToastCenter.show(
                    context,
                    if (newPaused) "已暂停「$title」" else "已恢复「$title」",
                    ToastKind.Info,
                )
                onRefresh()
                onAccountsChanged()
            },
        )
        Spacer(Modifier.height(8.dp))
        DetailActionRow(
            text = "删除配方",
            danger = true,
            onClick = { showDelete = true },
        )
        Spacer(Modifier.height(30.dp))
    }

    if (showExport) {
        GlassDialog(onDismissRequest = { showExport = false }, scrollable = true) {
            DialogTitle("导出 YAML")
            Spacer(Modifier.height(8.dp))
            DialogBody("只含配方结构，不含凭据值。")
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = account.yaml,
                onValueChange = {},
                readOnly = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp),
                textStyle = AppType.rowSub.copy(
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 16.sp,
                    color = Ink.ink,
                ),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Ink.well.copy(alpha = 0.55f),
                    unfocusedContainerColor = Ink.well.copy(alpha = 0.55f),
                    focusedBorderColor = Ink.hairline,
                    unfocusedBorderColor = Ink.hairline,
                    focusedTextColor = Ink.ink,
                    unfocusedTextColor = Ink.ink,
                ),
            )
            Spacer(Modifier.height(4.dp))
            TextButton(onClick = {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, account.yaml)
                }
                // 分享面板在系统侧，走 startActivityKept 避免「最近任务隐藏」把任务结束掉
                val ok = startActivityKept(context, Intent.createChooser(intent, "分享配方 YAML"))
                if (!ok) ToastCenter.show(context, "没有可用的分享应用", ToastKind.Error)
            }) {
                Text("分享文本", style = AppType.rowSub, color = Ink.accentText)
            }
            DialogActions(
                primary = "复制 YAML",
                onPrimary = {
                    copyToClipboard(context, account.yaml)
                    showExport = false
                    ToastCenter.show(context, "已复制 YAML（不含凭据）", ToastKind.Ok)
                },
                secondary = "关闭",
                onSecondary = { showExport = false },
            )
        }
    }

    if (showDelete) {
        GlassDialog(onDismissRequest = { showDelete = false }) {
            DialogTitle("删除「$title」？")
            Spacer(Modifier.height(8.dp))
            DialogBody("将清除该账号的凭据、历史与配置。")
            DialogActions(
                primary = "删除",
                onPrimary = {
                    showDelete = false
                    Scheduler.cancel(context, ref)
                    store.remove(ref)
                    PlatformStore(context).remove(ref)
                    ToastCenter.show(context, "已删除「$title」", ToastKind.Info)
                    onDeleted()
                },
                secondary = "取消",
                onSecondary = { showDelete = false },
                danger = true,
            )
        }
    }
}

/* ------------------------------------------------------------------ 组件 */

@Composable
internal fun BackRow(onBack: () -> Unit) {
    BackCircleButton(onBack = onBack)
}

@Composable
internal fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    GlowButton(text = text, onClick = onClick, modifier = modifier, enabled = enabled)
}

@Composable
internal fun OutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    GlassButton(
        text = text,
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
    )
}

private fun Modifier.semanticsRole(): Modifier = this

@Composable
internal fun SummaryLine(label: String, value: String, mono: Boolean = false) {
    Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(vertical = 4.dp)) {
        Text(
            label,
            style = AppType.rowSub,
            color = Ink.ink2,
            modifier = Modifier.width(64.dp),
        )
        Text(
            value,
            style = if (mono) {
                AppType.rowSub.copy(fontFamily = FontFamily.Monospace, fontSize = 11.5.sp, lineHeight = 18.sp)
            } else {
                AppType.note.copy(fontSize = 13.sp, lineHeight = 19.sp)
            },
            color = Ink.ink,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun NoticeBox(title: String, body: String, color: Color) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(color.copy(alpha = 0.10f))
            .padding(horizontal = 13.dp, vertical = 11.dp),
    ) {
        Text(title, style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = color, fontSize = 12.5.sp)
        Spacer(Modifier.height(3.dp))
        Text(body, style = AppType.rowSub, color = Ink.ink2, fontSize = 11.5.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun TestResultCard(recipe: Recipe, result: RecipeResult) {
    val color = if (result.success) Ink.success else Ink.error
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(AppRadius.Panel, raised = true)
            .padding(horizontal = 13.dp, vertical = 12.dp),
    ) {
        Text(
            if (result.success) "试运行通过" else "试运行失败",
            style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold),
            color = color,
        )
        Spacer(Modifier.height(4.dp))
        if (!result.success) {
            Text(
                result.error ?: result.summary,
                style = AppType.rowSub,
                color = Ink.ink2,
            )
            Spacer(Modifier.height(6.dp))
        }
        for (step in result.steps) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "${step.name} · ${step.method}",
                        style = AppType.rowSub,
                        color = Ink.ink,
                    )
                    val detail = buildString {
                        if (step.skipped) append("条件不满足，跳过")
                        else {
                            if (step.httpStatus != null) append("HTTP ${step.httpStatus} · ")
                            append(if (step.ok) "通过" else "失败")
                        }
                        if (step.savedKeys.isNotEmpty()) append(" · 存下 ${step.savedKeys.joinToString(", ")}")
                        if (!step.note.isNullOrBlank()) append(" · ${step.note}")
                    }
                    Text(detail, style = AppType.rowSub, color = Ink.ink2, fontSize = 10.5.sp, lineHeight = 15.sp)
                }
            }
        }
        if (result.success) {
            Spacer(Modifier.height(6.dp))
            val rewardLine = recipe.rewards.mapNotNull { rule ->
                result.rewards[rule.key]?.let { value ->
                    "${rule.label} +$value${rule.unit}"
                }
            }.joinToString(" · ")
            if (rewardLine.isNotBlank()) {
                Text(
                    rewardLine,
                    style = AppType.note,
                    color = Ink.ink,
                )
                Spacer(Modifier.height(2.dp))
            }
            Text(
                "摘要：${result.summary}",
                style = AppType.rowSub,
                color = Ink.ink2,
            )
        }
    }
}

@Composable
internal fun DetailActionRow(
    text: String,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val tint = if (danger) Ink.error else Ink.ink
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.98f)
            .glass(AppRadius.Tile, raised = true)
            .clickable(interactionSource = source, onClick = onClick, role = Role.Button)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(text, style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = tint, fontSize = 13.5.sp)
        }
        Text("›", style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = if (danger) Ink.error else Ink.ink2, fontSize = 18.sp)
    }
}

@Composable
internal fun AgentGlyph(iconSize: Int = 32) {
    Box(
        modifier = Modifier
            .size(iconSize.dp)
            .clip(RoundedCornerShape((iconSize * 0.34f).dp))
            .background(Ink.tint.copy(alpha = 0.15f)),
        contentAlignment = Alignment.Center,
    ) {
        val color = Ink.accentText
        Canvas(Modifier.size((iconSize * 0.55f).dp)) {
            val stroke = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawRoundRect(
                color = color,
                topLeft = androidx.compose.ui.geometry.Offset(size.width * 0.05f, size.height * 0.12f),
                size = androidx.compose.ui.geometry.Size(size.width * 0.9f, size.height * 0.76f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.width * 0.18f),
                style = stroke,
            )
            drawLine(
                color,
                androidx.compose.ui.geometry.Offset(size.width * 0.24f, size.height * 0.38f),
                androidx.compose.ui.geometry.Offset(size.width * 0.42f, size.height * 0.5f),
                stroke.width,
                StrokeCap.Round,
            )
            drawLine(
                color,
                androidx.compose.ui.geometry.Offset(size.width * 0.42f, size.height * 0.5f),
                androidx.compose.ui.geometry.Offset(size.width * 0.24f, size.height * 0.62f),
                stroke.width,
                StrokeCap.Round,
            )
            drawLine(
                color,
                androidx.compose.ui.geometry.Offset(size.width * 0.52f, size.height * 0.64f),
                androidx.compose.ui.geometry.Offset(size.width * 0.76f, size.height * 0.64f),
                stroke.width,
                StrokeCap.Round,
            )
        }
    }
}

internal fun hostOf(url: String): String =
    url.substringAfter("://").substringBefore('/').ifBlank { url }

private fun credentialSummary(recipe: Recipe): String {
    val parts = buildList {
        if (recipe.credential.cookies.isNotEmpty()) {
            add(recipe.credential.cookies.joinToString("、") + "（Cookie）")
        }
        if (recipe.credential.secrets.isNotEmpty()) {
            add(recipe.credential.secrets.joinToString("、") + "（Secret）")
        }
    }
    return parts.joinToString(" · ").ifBlank { "无" }
}

internal fun readClipboard(context: Context): String? = runCatching {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
    manager?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
}.getOrNull()
