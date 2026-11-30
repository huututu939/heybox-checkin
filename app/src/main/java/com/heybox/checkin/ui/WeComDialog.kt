package com.heybox.checkin.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.WeComWebhook
import com.heybox.checkin.ui.theme.Ink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 企业微信推送配置弹窗。
 *
 * 地址里的 key 等同于发送凭证：已保存的地址不在界面回显，只展示尾号；输入框留空表示
 * 「不改地址，只改开关」。保存前先校验域名，发送测试与真实推送走同一套发送层。
 */
@Composable
internal fun WeComDialog(
    store: SessionStore,
    onClose: () -> Unit,
    onChanged: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val saved = remember { store.wecomWebhook() }
    var input by remember { mutableStateOf("") }
    var enabled by remember { mutableStateOf(store.wecomEnabled()) }
    val tail = remember { saved?.let(WeComWebhook::keyTail) }
    var message by remember { mutableStateOf<String?>(null) }
    var messageError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    fun candidate(): String? = input.trim().ifBlank { saved }

    fun save() {
        val url = candidate() ?: run {
            message = "先粘贴 webhook 地址"
            messageError = true
            return
        }
        WeComWebhook.validate(url)?.let {
            message = it
            messageError = true
            return
        }
        store.setWecomWebhook(url)
        store.setWecomEnabled(true)
        enabled = true
        onChanged(true)
        onClose()
    }

    fun test() {
        val url = candidate() ?: run {
            message = "先粘贴 webhook 地址"
            messageError = true
            return
        }
        WeComWebhook.validate(url)?.let {
            message = it
            messageError = true
            return
        }
        busy = true
        message = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                WeComWebhook.send(url, WeComWebhook.testMarkdown())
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

    GlassDialog(onDismissRequest = onClose) {
        DialogTitle("企业微信推送")
        Spacer(Modifier.height(8.dp))
        DialogBody("签到成功或失败都会推到企业微信群里。备用机不在身边时，用主力手机也能看到结果。")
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
                    enabled && tail != null -> "已开启 · 密钥尾号 $tail"
                    tail != null -> "已关闭 · 密钥尾号 $tail"
                    else -> "未配置 webhook 地址"
                },
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 12.5.sp,
            )
        }

        Spacer(Modifier.height(10.dp))
        WebhookField(
            value = input,
            onValueChange = { input = it },
            placeholder = if (saved != null) "粘贴新地址可替换" else "粘贴群机器人 webhook 地址",
            onDone = ::save,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "企业微信 → 群设置 → 群机器人 → 添加机器人，复制 webhook 地址。地址相当于发送凭证，只保存在本机。",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.sp,
            lineHeight = 16.sp,
        )

        message?.let {
            Spacer(Modifier.height(8.dp))
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = if (messageError) Ink.error else Ink.success,
                fontSize = 11.5.sp,
            )
        }

        Row(
            modifier = Modifier.padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Text(
                if (busy) "发送中…" else "发送测试",
                style = MaterialTheme.typography.bodySmall,
                color = if (busy) Ink.muted else Ink.accent,
                modifier = Modifier.clickable(enabled = !busy, onClick = ::test),
            )
            if (enabled) {
                Text(
                    "关闭推送",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    modifier = Modifier.clickable(enabled = !busy) {
                        store.setWecomEnabled(false)
                        enabled = false
                        onChanged(false)
                    },
                )
            }
        }

        DialogActions(
            primary = if (enabled) "保存" else "保存并开启",
            onPrimary = ::save,
            secondary = "取消",
            onSecondary = onClose,
        )
    }
}

/** 弹窗里的 webhook 输入框：比登录页的深色输入框更轻，容器用 raised 色和弹窗表面区分开。 */
@Composable
private fun WebhookField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onDone: () -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        placeholder = {
            Text(placeholder, style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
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
