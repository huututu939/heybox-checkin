package com.heybox.checkin.ui

import androidx.compose.foundation.interaction.MutableInteractionSource

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.PushKind
import com.heybox.checkin.data.PushWebhooks
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.pushReceipt
import com.heybox.checkin.data.testMessage
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.work.CheckInService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 推送渠道配置弹窗。
 *
 * 单窗口两层：先列渠道，点进去是地址与密钥表单，靠 [selected] 切换。
 * 不嵌套 Dialog——GlassDialog 的遮罩点击关闭在嵌套下会打架，而且多一层窗口没有收益。
 *
 * 地址和密钥都等同发送凭证：已保存的值不回显，只展示尾号；输入框留空表示「不改」。
 */
@Composable
internal fun PushDialog(
    store: SessionStore,
    onClose: () -> Unit,
    onChanged: () -> Unit,
) {
    var selected by remember { mutableStateOf<PushKind?>(null) }
    // 表单保存后回到列表，列表状态得重算；用它当 remember 的 key
    var revision by remember { mutableStateOf(0) }

    GlassDialog(
        onDismissRequest = {
            // 表单层按返回/点遮罩先回渠道列表，别把没保存的地址密钥一起关掉
            if (selected != null) {
                selected = null
                revision++
            } else {
                onClose()
            }
        },
        // 表单带两个输入框和说明，键盘弹起或大字体时底部按钮会被挤出屏幕
        scrollable = true,
    ) {
        val kind = selected
        if (kind == null) {
            ChannelList(
                store = store,
                revision = revision,
                onPick = { selected = it },
                onClose = onClose,
            )
        } else {
            ChannelForm(
                store = store,
                kind = kind,
                onBack = { selected = null; revision++ },
                onChanged = onChanged,
            )
        }
    }
}

@Composable
private fun ChannelList(
    store: SessionStore,
    revision: Int,
    onPick: (PushKind) -> Unit,
    onClose: () -> Unit,
) {
    DialogTitle("推送渠道")
    Spacer(Modifier.height(8.dp))
    DialogBody("签到成功或失败都会推到群里。")
    Spacer(Modifier.height(6.dp))
    // 汇总开关跟渠道放一起：它改的是「一天推几条」，不是「推到哪」
    var digest by remember { mutableStateOf(store.pushDigest()) }
    val context = LocalContext.current
    ToggleRow(
        title = "全部跑完再推",
        note = "所有账号合成一条",
        checked = digest,
        onChange = { on ->
            store.setPushDigest(on)
            digest = on
            // 关掉时把已经攒着的先发出去，别让它们干等到兜底时刻
            if (!on && store.pushInbox().isNotEmpty()) CheckInService.startDigest(context)
        },
    )
    Spacer(Modifier.height(10.dp))

    PushKind.entries.forEachIndexed { index, kind ->
        if (index > 0) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
        }
        val status = remember(kind, revision) { statusOf(store, kind) }
        val receipt = remember(kind, revision) { receiptOf(store, kind) }
        val source = remember { MutableInteractionSource() }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pressScale(source, pressedScale = 0.975f)
                .clickable(interactionSource = source) { onPick(kind) }
                .padding(vertical = 13.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(kind.label, style = MaterialTheme.typography.titleMedium, color = Ink.ink)
                Spacer(Modifier.height(2.dp))
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.5.sp,
                )
                receipt?.let {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        it.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (it.failed) Ink.error else Ink.muted,
                        fontSize = 10.8.sp,
                        lineHeight = 15.sp,
                    )
                }
            }
            ChevronGlyph()
        }
    }

    DialogActions(primary = "关闭", onPrimary = onClose, secondary = null)
}

/** 列表里的状态词；开启但没地址要单独说，否则用户以为在推其实一条也发不出去。 */
private fun statusOf(store: SessionStore, kind: PushKind): String {
    val url = store.pushUrl(kind)
    val tail = url?.let { PushWebhooks.byKind(kind).tail(it) }
    return when {
        url.isNullOrBlank() -> "未配置"
        store.pushEnabled(kind) -> "已开启 · 尾号 $tail"
        else -> "未开启 · 尾号 $tail"
    }
}

private data class Receipt(val text: String, val failed: Boolean)

/** 只在开启状态下显示回执；关掉推送后旧的成败已经没有参考意义。 */
private fun receiptOf(store: SessionStore, kind: PushKind): Receipt? {
    if (!store.pushEnabled(kind) || store.pushUrl(kind).isNullOrBlank()) return null
    val error = store.pushLastError(kind)
    val errorAt = store.pushLastErrorAt(kind)
    val text = pushReceipt(store.pushLastSuccessAt(kind), error, errorAt) ?: return null
    return Receipt(text, failed = !error.isNullOrBlank() && errorAt > 0L)
}

@Composable
private fun ChannelForm(
    store: SessionStore,
    kind: PushKind,
    onBack: () -> Unit,
    onChanged: () -> Unit,
) {
    val channel = remember(kind) { PushWebhooks.byKind(kind) }
    val savedUrl = remember(kind) { store.pushUrl(kind) }
    var savedSecret by remember(kind) { mutableStateOf(store.pushSecret(kind)) }
    // 密钥框留空 = 不改；要清掉（比如从「加签」改回「关键词」）得显式要求，
    // 否则每次保存都会把旧密钥写回去，用户永远去不掉
    var clearSecret by remember(kind) { mutableStateOf(false) }
    var urlInput by remember(kind) { mutableStateOf("") }
    var secretInput by remember(kind) { mutableStateOf("") }
    var enabled by remember(kind) { mutableStateOf(store.pushEnabled(kind)) }
    var message by remember(kind) { mutableStateOf<String?>(null) }
    var messageError by remember(kind) { mutableStateOf(false) }
    var busy by remember(kind) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val tail = remember(kind, savedUrl) { savedUrl?.let { channel.tail(it) } }

    fun candidateUrl(): String? = urlInput.trim().ifBlank { savedUrl }

    fun candidateSecret(): String {
        val typed = secretInput.trim()
        if (typed.isNotEmpty()) return typed
        return if (clearSecret) "" else savedSecret.orEmpty()
    }

    fun reject(text: String) {
        message = text
        messageError = true
    }

    fun save() {
        val url = candidateUrl() ?: return reject("先粘贴 ${kind.label} 的 webhook 地址")
        channel.validate(url)?.let { return reject(it) }
        val secret = if (channel.secretLabel != null) candidateSecret() else ""
        // 地址或密钥换了，旧地址的回执不再代表现在的配置
        if (url != savedUrl || (channel.secretLabel != null && secret != savedSecret.orEmpty())) {
            store.clearPushResult(kind)
        }
        store.setPushUrl(kind, url)
        if (channel.secretLabel != null) {
            store.setPushSecret(kind, secret)
            savedSecret = secret.ifBlank { null }
            clearSecret = false
            secretInput = ""
        }
        store.setPushEnabled(kind, true)
        enabled = true
        onChanged()
        onBack()
    }

    fun test() {
        val url = candidateUrl() ?: return reject("先粘贴 ${kind.label} 的 webhook 地址")
        channel.validate(url)?.let { return reject(it) }
        busy = true
        message = null
        val secret = candidateSecret()
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                PushWebhooks.send(channel, url, secret, testMessage())
            }
            busy = false
            result.onSuccess {
                message = "已发送，去群里看看"
                messageError = false
            }.onFailure {
                message = "发送失败：${it.message}"
                messageError = true
            }
        }
    }

    DialogTitle("${kind.label}推送")
    Spacer(Modifier.height(12.dp))

    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(if (enabled) Ink.success else Ink.error),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            when {
                enabled && tail != null -> "已开启 · 尾号 $tail"
                tail != null -> "已关闭 · 尾号 $tail"
                else -> "未配置 webhook 地址"
            },
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 12.5.sp,
        )
    }

    // 列表只给「上次失败」四个字，具体原因在这里展开，方便对照错误码改配置
    val lastError = remember(kind) { store.pushLastError(kind) }
    val lastErrorAt = remember(kind) { store.pushLastErrorAt(kind) }
    if (enabled && !lastError.isNullOrBlank() && lastErrorAt > 0L) {
        Spacer(Modifier.height(6.dp))
        Text(
            "上次推送失败（${formatTime(lastErrorAt)}）：$lastError",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.error,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
        )
    }

    Spacer(Modifier.height(10.dp))
    WebhookField(
        value = urlInput,
        onValueChange = { urlInput = it },
        placeholder = if (savedUrl != null) "粘贴新地址可替换" else "粘贴群机器人 webhook 地址",
        onDone = ::save,
    )
    val secretLabel = channel.secretLabel
    if (secretLabel != null) {
        Spacer(Modifier.height(8.dp))
        WebhookField(
            value = secretInput,
            onValueChange = { secretInput = it; if (it.isNotBlank()) clearSecret = false },
            placeholder = when {
                clearSecret -> "保存后会清掉已保存的密钥"
                savedSecret != null -> "密钥已保存，留空则不修改"
                else -> secretLabel
            },
        )
        if (savedSecret != null && !clearSecret && secretInput.isBlank()) {
            Spacer(Modifier.height(6.dp))
            val clearSource = remember { MutableInteractionSource() }
            Text(
                "清掉密钥",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.sp,
                modifier = Modifier
                    .pressScale(clearSource, pressedScale = 0.94f)
                    .clickable(interactionSource = clearSource) { clearSecret = true; secretInput = "" },
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    Text(
        buildString {
            append(channel.guide)
            // 只有钉钉/飞书有加签这回事；企业微信没有，别让用户白找
            if (secretLabel != null) {
                append("安全设置选「加签」或「签名校验」时填密钥；自定义关键词填「盒签」。")
            }
        },
        style = MaterialTheme.typography.bodySmall,
        color = Ink.muted,
        fontSize = 10.8.sp,
        lineHeight = 16.sp,
    )

    message?.let {
        Spacer(Modifier.height(8.dp))
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = if (messageError) Ink.error else Ink.success,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
        )
    }

    Row(
        modifier = Modifier.padding(top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        val testSource = remember { MutableInteractionSource() }
        Text(
            if (busy) "发送中…" else "发送测试",
            style = MaterialTheme.typography.bodySmall,
            color = if (busy) Ink.muted else Ink.accent,
            modifier = Modifier
                .pressScale(testSource, pressedScale = 0.94f, enabled = !busy)
                .clickable(interactionSource = testSource, enabled = !busy, onClick = ::test),
        )
        if (enabled) {
            val offSource = remember { MutableInteractionSource() }
            Text(
                "关闭推送",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                modifier = Modifier
                    .pressScale(offSource, pressedScale = 0.94f, enabled = !busy)
                    .clickable(interactionSource = offSource, enabled = !busy) {
                        store.setPushEnabled(kind, false)
                        enabled = false
                        onChanged()
                    },
            )
        }
    }

    DialogActions(
        primary = if (enabled) "保存" else "保存并开启",
        onPrimary = ::save,
        secondary = "返回",
        onSecondary = onBack,
    )
}

/** 列表行右侧的箭头，和 SettingsWidgets 里 ChevronRow 画的是同一个形状。 */
@Composable
private fun ChevronGlyph() {
    val muted = Ink.muted
    Canvas(Modifier.size(8.dp, 13.dp)) {
        val path = Path().apply {
            moveTo(size.width * 0.2f, size.height * 0.12f)
            lineTo(size.width * 0.8f, size.height * 0.5f)
            lineTo(size.width * 0.2f, size.height * 0.88f)
        }
        drawPath(
            path,
            color = muted,
            style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/** webhook 输入框：等宽小字，容器用 raised 色和弹窗表面区分开。 */
@Composable
internal fun WebhookField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onDone: (() -> Unit)? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        placeholder = {
            Text(placeholder, style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Ink.raised,
            unfocusedContainerColor = Ink.raised,
            focusedBorderColor = Ink.accent,
            unfocusedBorderColor = Ink.line,
            focusedTextColor = Ink.ink,
            unfocusedTextColor = Ink.ink,
            cursorColor = Ink.accent,
        ),
        textStyle = MaterialTheme.typography.bodySmall.copy(
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            letterSpacing = 0.sp,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}