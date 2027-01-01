package com.heybox.checkin.ui

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.core.platform.Platforms
import com.heybox.checkin.core.script.BuiltinScripts
import com.heybox.checkin.core.script.MAX_SCRIPT_YAML_BYTES
import com.heybox.checkin.core.script.Script
import com.heybox.checkin.core.script.ScriptRunner
import com.heybox.checkin.core.script.ScriptValidationException
import com.heybox.checkin.core.script.ScriptYaml
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.CustomAccount
import com.heybox.checkin.data.CustomDraft
import com.heybox.checkin.data.CustomKind
import com.heybox.checkin.data.CustomStore
import com.heybox.checkin.data.MAX_CUSTOM_SLOTS
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.PlatformStore
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.ui.theme.AppRadius
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.glass
import com.heybox.checkin.work.Scheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/* ------------------------------------------------------------------ 列表 */

@Composable
internal fun ScriptListContent(
    context: Context,
    store: CustomStore,
    tick: Int,
    onImport: (String?) -> Unit,
    onOpenAccount: (CustomAccount) -> Unit,
    onOpenBuiltin: (Script) -> Unit,
    onOpenDraft: (CustomDraft) -> Unit,
) {
    val accounts = remember(tick) {
        store.accounts().filter { it.kind == CustomKind.SCRIPT }
    }
    val drafts = remember(tick) {
        store.drafts().filter { it.kind == CustomKind.SCRIPT }
    }
    val builtins = remember(tick) { BuiltinScripts.loadAll(context) }
    val ready = remember(tick) {
        accounts.associate { it.slot to store.hasCredentials(AccountRef(Platform.CUSTOM, it.slot)) }
    }

    if (accounts.isEmpty() && drafts.isEmpty() && builtins.isEmpty()) {
        PanelBlock {
            Text(
                "还没有自定义脚本",
                style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                color = Ink.ink,
            )
        }
        Spacer(Modifier.height(14.dp))
    }

    if (drafts.isNotEmpty()) {
        GroupLabel("待确认草稿 · ${drafts.size}")
        drafts.forEach { draft ->
            ScriptDraftRow(draft = draft, onClick = { onOpenDraft(draft) })
            Spacer(Modifier.height(10.dp))
        }
    }

    if (accounts.isNotEmpty()) {
        GroupLabel("已启用 · ${accounts.size}/$MAX_CUSTOM_SLOTS")
        accounts.forEach { account ->
            val script = remember(account.slot, tick) { store.scriptFor(account) }
            ScriptAccountRow(
                account = account,
                script = script,
                ready = ready[account.slot] == true,
                onClick = { onOpenAccount(account) },
            )
            Spacer(Modifier.height(10.dp))
        }
    }

    if (builtins.isNotEmpty()) {
        GroupLabel("内置脚本")
        builtins.forEach { script ->
            ScriptBuiltinRow(script = script, onClick = { onOpenBuiltin(script) })
            Spacer(Modifier.height(10.dp))
        }
    }

    Spacer(Modifier.height(6.dp))
    PrimaryButton("粘贴 / 导入脚本 YAML", onClick = { onImport(null) })
    Spacer(Modifier.height(10.dp))
    NoticeBox(
        title = "脚本权限",
        body = "导入前先核对域名白名单与凭据字段；用户脚本只能读取声明的凭据，不能写回，也不能访问文件、模块或白名单之外的网络。",
        color = Ink.accentText,
    )
}

@Composable
private fun ScriptAccountRow(
    account: CustomAccount,
    script: Script?,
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
        ScriptGlyph(iconSize = 32)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                account.alias.ifBlank { script?.name ?: account.name },
                style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                color = Ink.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                when {
                    script == null -> "脚本不存在或校验失败"
                    account.builtin -> "内置脚本 v${account.scriptVersion} · ${script.domains.joinToString("、")}"
                    else -> "用户脚本 v${account.scriptVersion} · ${script.domains.joinToString("、")}"
                },
                style = AppType.rowSub,
                color = if (script == null) Ink.error else Ink.ink2,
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
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        Spacer(Modifier.width(6.dp))
        Text("›", style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = Ink.ink2, fontSize = 18.sp)
    }
}

@Composable
private fun ScriptDraftRow(draft: CustomDraft, onClick: () -> Unit) {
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
        ScriptGlyph(iconSize = 32)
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
                if (draft.pendingForEnabled) "更新待确认 · 点开核对" else "草稿 · 点开核对后启用",
                style = AppType.rowSub,
                color = Ink.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            "待确认",
            style = AppType.caption,
            color = Ink.accentText,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text("›", style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = Ink.ink2, fontSize = 18.sp)
    }
}

@Composable
private fun ScriptBuiltinRow(script: Script, onClick: () -> Unit) {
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
        ScriptGlyph(iconSize = 32)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                script.name,
                style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                color = Ink.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "内置 v${script.version} · ${script.domains.joinToString("、")}",
                style = AppType.rowSub,
                color = Ink.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text("启用", style = AppType.rowSub.copy(fontWeight = FontWeight.SemiBold), color = Ink.accentText)
    }
}

@Composable
private fun ScriptGlyph(iconSize: Int) {
    Box(
        modifier = Modifier
            .size(iconSize.dp)
            .clip(RoundedCornerShape((iconSize * 0.34f).dp))
            .glass(AppRadius.Tile, raised = false, clear = true),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "</>",
            style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
            color = Ink.accentText,
            fontSize = (iconSize * 0.32f).sp,
        )
    }
}

/* ------------------------------------------------------------------ 导入 */

@Composable
internal fun ScriptImportPage(
    context: Context,
    initialYaml: String,
    onBack: () -> Unit,
    onParsed: (Script, String) -> Unit,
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
                text.toByteArray(Charsets.UTF_8).size > MAX_SCRIPT_YAML_BYTES -> error = "文件超过 256 KB"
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
        Text("粘贴脚本", style = AppType.pageTitle, color = Ink.ink)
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
                    "schema: heybox-script/1\nid: demo-script\nname: 示例脚本\ndomains:\n  - api.example.com\nscript: |\n  return { summary: \"完成\" };",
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
            Text(it, style = AppType.rowSub, color = Ink.error)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlineButton(
                text = "从文件导入",
                onClick = {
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
                        error = "请先粘贴脚本 YAML"
                        return@PrimaryButton
                    }
                    val script = try {
                        ScriptYaml.parse(text, builtIn = false)
                    } catch (e: ScriptValidationException) {
                        error = "校验失败：${e.message}"
                        return@PrimaryButton
                    } catch (e: Exception) {
                        error = "校验失败：${e.message?.take(80) ?: e.javaClass.simpleName}"
                        return@PrimaryButton
                    }
                    val store = CustomStore(context)
                    if (store.accounts().any { it.kind == CustomKind.RECIPE && it.recipeId == script.id }) {
                        error = "配方已使用这个 id：${script.id}"
                        return@PrimaryButton
                    }
                    onParsed(script, text)
                },
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(30.dp))
    }
}

/* ------------------------------------------------------------------ 核对 / 凭据 / 试运行 / 启用 */

@Composable
internal fun ScriptReviewPage(
    context: Context,
    store: CustomStore,
    script: Script,
    yaml: String,
    builtin: Boolean,
    onBack: () -> Unit,
    onEnabled: (Int) -> Unit,
) {
    val existingAccount = remember(script.id, builtin) {
        store.accounts().firstOrNull { it.kind == CustomKind.SCRIPT && it.recipeId == script.id }
    }
    val initialCredentials = remember(script.id, script.origin) {
        store.credentialsFor(script.id, script.origin)
    }
    val credValues = remember(script.id, script.origin) {
        mutableStateMapOf<String, String>().apply {
            script.credential.allKeys.forEach { key -> put(key, initialCredentials[key].orEmpty()) }
        }
    }
    var confirmed by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<PlatformRunResult?>(null) }
    var showConfirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun values(): Map<String, String> = LinkedHashMap<String, String>().apply {
        script.credential.allKeys.forEach { key -> put(key, credValues[key].orEmpty()) }
    }

    fun runTest() {
        if (!confirmed) {
            error = "请先确认域名白名单与凭据用途"
            return
        }
        val missing = script.credential.allKeys.filter { credValues[it].isNullOrBlank() }
        if (missing.isNotEmpty()) {
            error = "请先填写凭据：${missing.joinToString("、")}"
            return
        }
        testing = true
        error = null
        result = null
        val creds = values()
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                ScriptRunner.runDaily(
                    context = context,
                    script = script,
                    credentials = creds,
                    transport = Platforms.transport(context),
                )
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
            if (existingAccount != null) "更新脚本" else if (builtin) "核对内置脚本" else "核对脚本",
            style = AppType.pageTitle,
            color = Ink.ink,
        )
        Spacer(Modifier.height(12.dp))

        PanelBlock {
            SummaryLine("名称", script.name)
            SummaryLine("标识", script.id, mono = true)
            SummaryLine("版本", script.version.toString())
            SummaryLine("超时", "${script.timeoutMs} ms")
            script.note?.let { SummaryLine("说明", it) }
        }
        Spacer(Modifier.height(12.dp))

        NoticeBox(
            title = "脚本权限",
            body = buildString {
                append("允许访问域名：${script.domains.joinToString("、")}；")
                append("凭据：${scriptCredentialSummary(script)}（${if (builtin && script.writableCredentials) "内置脚本可在声明范围内写回" else "只读"}）。")
                append(if (builtin) "内置脚本随 App 分发。" else "脚本不能访问文件、模块或白名单之外的网络。")
            },
            color = Ink.accentText,
        )
        Spacer(Modifier.height(12.dp))

        PanelBlock {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "我已确认以上权限",
                        style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                        color = Ink.ink,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text("确认后才能试运行与启用", style = AppType.rowSub, color = Ink.ink2)
                }
                AppSwitch(checked = confirmed, onCheckedChange = {
                    confirmed = it
                    error = null
                })
            }
        }
        Spacer(Modifier.height(14.dp))

        if (script.credential.allKeys.isNotEmpty()) {
            GroupLabel("填写凭据")
            Spacer(Modifier.height(8.dp))
            ScriptCredentialFields(
                context = context,
                script = script,
                credValues = credValues,
                onChange = {
                    result = null
                    error = null
                },
            )
        }

        error?.let {
            Text(it, style = AppType.rowSub, color = Ink.error)
            Spacer(Modifier.height(8.dp))
        }
        result?.let {
            ScriptTestResultCard(it)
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
                    text = if (existingAccount != null) "更新并启用" else "启用脚本",
                    onClick = {
                        val slot = existingAccount?.slot ?: AccountRegistry.freeSlot(context, Platform.CUSTOM)
                        if (slot == null) {
                            ToastCenter.show(context, "自定义槽位已满（$MAX_CUSTOM_SLOTS/$MAX_CUSTOM_SLOTS）", ToastKind.Error)
                            return@PrimaryButton
                        }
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
        val slot = existingAccount?.slot ?: AccountRegistry.freeSlot(context, Platform.CUSTOM)
        GlassDialog(onDismissRequest = { showConfirm = false }, scrollable = true) {
            DialogTitle(
                if (existingAccount != null) "更新「${script.name}」？" else "启用「${script.name}」？",
            )
            Spacer(Modifier.height(8.dp))
            DialogBody(
                if (slot != null) {
                    if (existingAccount != null) {
                        "会更新槽位 ${slot + 1}/$MAX_CUSTOM_SLOTS 的脚本并保留账号历史。"
                    } else {
                        "会占用自定义槽位 ${slot + 1}/$MAX_CUSTOM_SLOTS，并纳入定时执行与一键执行。"
                    }
                } else {
                    "自定义槽位已满。"
                },
            )
            DialogActions(
                primary = if (existingAccount != null) "更新并启用" else "启用",
                onPrimary = {
                    showConfirm = false
                    if (slot == null) {
                        ToastCenter.show(context, "自定义槽位已满（$MAX_CUSTOM_SLOTS/$MAX_CUSTOM_SLOTS）", ToastKind.Error)
                        return@DialogActions
                    }
                    val creds = values()
                    val saved = runCatching {
                        if (creds.isNotEmpty()) store.setCredentials(script.id, script.origin, creds)
                        store.enableScript(script, yaml, slot, builtin = builtin)
                            ?: error("槽位不合法或脚本校验失败")
                    }.getOrNull()
                    if (saved == null) {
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
internal fun ScriptDetailPage(
    context: Context,
    store: CustomStore,
    slot: Int,
    tick: Int,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onAccountsChanged: () -> Unit,
    onOpenLog: () -> Unit,
    onDeleted: () -> Unit,
) {
    val ref = remember(slot) { AccountRef(Platform.CUSTOM, slot) }
    val account = remember(slot, tick) { store.account(ref) }
    val script = remember(slot, tick) { account?.let { store.scriptFor(it) } }
    val paused = remember(slot, tick) { PlatformStore(context).paused(ref) }
    val lastResult = remember(slot, tick) { PlatformStore(context).lastResult(ref) }
    val initialCredentials = remember(slot, tick, script?.id) {
        if (script != null) store.credentialsFor(script.id, script.origin) else emptyMap()
    }
    val credValues = remember(slot, tick, script?.id) {
        mutableStateMapOf<String, String>().apply {
            script?.credential?.allKeys?.forEach { key -> put(key, initialCredentials[key].orEmpty()) }
        }
    }
    var testing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<PlatformRunResult?>(null) }
    var showDelete by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun values(): Map<String, String> = LinkedHashMap<String, String>().apply {
        script?.credential?.allKeys?.forEach { key -> put(key, credValues[key].orEmpty()) }
    }

    fun saveCredentials(): Boolean {
        val current = script ?: return false
        return runCatching {
            store.setCredentials(current.id, current.origin, values())
        }.isSuccess
    }

    fun runTest() {
        val current = script ?: return
        val missing = current.credential.allKeys.filter { credValues[it].isNullOrBlank() }
        if (missing.isNotEmpty()) {
            error = "请先填写凭据：${missing.joinToString("、")}"
            return
        }
        testing = true
        error = null
        result = null
        val creds = values()
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                ScriptRunner.runDaily(
                    context = context,
                    script = current,
                    credentials = creds,
                    transport = Platforms.transport(context),
                )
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
            account?.alias?.ifBlank { account.name } ?: "脚本",
            style = AppType.pageTitle,
            color = Ink.ink,
        )
        Spacer(Modifier.height(12.dp))

        if (account == null || account.kind != CustomKind.SCRIPT) {
            PanelBlock {
                Text("脚本不存在或已删除", style = AppType.rowTitle, color = Ink.error)
            }
            Spacer(Modifier.height(30.dp))
            return@Column
        }

        if (script == null) {
            NoticeBox(
                title = "脚本不可用",
                body = if (account.builtin) "内置脚本缺失或版本不匹配（需要 v${account.scriptVersion}）。" else "脚本校验失败，请删除后重新导入。",
                color = Ink.error,
            )
            Spacer(Modifier.height(14.dp))
        } else {
            PanelBlock {
                SummaryLine("脚本", script.name)
                SummaryLine("标识", script.id, mono = true)
                SummaryLine("版本", script.version.toString())
                SummaryLine("域名", script.domains.joinToString("\n"), mono = true)
                SummaryLine("凭据", scriptCredentialSummary(script))
                if (!lastResult.isNullOrBlank()) {
                    SummaryLine("最近", lastResult)
                }
            }
            Spacer(Modifier.height(14.dp))

            if (script.credential.allKeys.isNotEmpty()) {
                GroupLabel("凭据")
                Spacer(Modifier.height(8.dp))
                ScriptCredentialFields(
                    context = context,
                    script = script,
                    credValues = credValues,
                    onChange = {
                        result = null
                        error = null
                    },
                )
                Spacer(Modifier.height(8.dp))
                OutlineButton(
                    text = "保存凭据",
                    onClick = {
                        if (saveCredentials()) {
                            ToastCenter.show(context, "凭据已保存", ToastKind.Ok)
                            error = null
                            onRefresh()
                        } else {
                            error = "凭据保存失败"
                        }
                    },
                )
                Spacer(Modifier.height(14.dp))
            }

            error?.let {
                Text(it, style = AppType.rowSub, color = Ink.error)
                Spacer(Modifier.height(8.dp))
            }
            result?.let {
                ScriptTestResultCard(it)
                Spacer(Modifier.height(12.dp))
            }
            PrimaryButton(
                text = if (testing) "正在试运行…" else "试运行",
                onClick = { runTest() },
                enabled = !testing,
            )
            Spacer(Modifier.height(14.dp))

            GroupLabel("操作")
            DetailActionRow(text = "查看运行日志", onClick = onOpenLog)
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
                        if (newPaused) "已暂停「${account.alias.ifBlank { account.name }}」" else "已恢复「${account.alias.ifBlank { account.name }}」",
                        ToastKind.Info,
                    )
                    onRefresh()
                    onAccountsChanged()
                },
            )
            if (!account.builtin) {
                Spacer(Modifier.height(8.dp))
                DetailActionRow(text = "导出脚本 YAML", onClick = { showExport = true })
            }
            Spacer(Modifier.height(8.dp))
            DetailActionRow(text = "删除脚本", danger = true, onClick = { showDelete = true })
        }
        Spacer(Modifier.height(30.dp))
    }

    val exportYaml = account?.takeIf { it.kind == CustomKind.SCRIPT }?.yaml
    if (showExport && !exportYaml.isNullOrBlank()) {
        GlassDialog(onDismissRequest = { showExport = false }, scrollable = true) {
            DialogTitle("导出脚本 YAML")
            Spacer(Modifier.height(8.dp))
            DialogBody("只含脚本定义，不含凭据值。")
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = exportYaml,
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
            DialogActions(
                primary = "复制 YAML",
                onPrimary = {
                    copyToClipboard(context, exportYaml)
                    showExport = false
                    ToastCenter.show(context, "已复制 YAML（不含凭据）", ToastKind.Ok)
                },
                secondary = "关闭",
                onSecondary = { showExport = false },
            )
        }
    }

    if (showDelete) {
        val title = account?.alias?.ifBlank { account.name } ?: "脚本"
        GlassDialog(onDismissRequest = { showDelete = false }) {
            DialogTitle("删除「$title」？")
            Spacer(Modifier.height(8.dp))
            DialogBody("将清除该脚本的凭据、KV、历史与配置。")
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
private fun ScriptCredentialFields(
    context: Context,
    script: Script,
    credValues: MutableMap<String, String>,
    onChange: () -> Unit,
) {
    for (key in script.credential.allKeys) {
        val isCookie = script.credential.isCookie(key)
        Text(
            "$key · ${if (isCookie) "Cookie" else "Secret"}",
            style = AppType.caption,
            color = Ink.ink2,
        )
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = credValues[key] ?: "",
            onValueChange = {
                credValues[key] = it
                onChange()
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
                        onChange()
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

@Composable
private fun ScriptTestResultCard(result: PlatformRunResult) {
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
        Text(
            result.error ?: result.summary,
            style = AppType.rowSub,
            color = Ink.ink2,
        )
        if (result.tasks.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                result.tasks.entries.joinToString(" · ") { "${it.key}:${it.value}" },
                style = AppType.rowSub,
                color = Ink.ink,
            )
        }
        if (result.rewards.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                result.rewards.entries.joinToString(" · ") { "${it.key} +${it.value}" },
                style = AppType.rowSub,
                color = Ink.ink,
            )
        }
        result.balance?.let {
            Spacer(Modifier.height(4.dp))
            Text("余额 $it", style = AppType.rowSub, color = Ink.ink2)
        }
    }
}

private fun scriptCredentialSummary(script: Script): String = buildList {
    if (script.credential.cookies.isNotEmpty()) {
        add(script.credential.cookies.joinToString("、") + "（Cookie）")
    }
    if (script.credential.secrets.isNotEmpty()) {
        add(script.credential.secrets.joinToString("、") + "（Secret）")
    }
}.joinToString(" · ").ifBlank { "无" }
