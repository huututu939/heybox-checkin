package com.heybox.checkin.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.Diagnostics
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass

/**
 * 日志页：用户遇到问题时抓一份发出来。
 *
 * 页面里能看到最近发生了什么，也能一键复制或分享成文件。
 * 日志只记 App 自己的事，账号凭据已在写入时脱敏——但它终究要发到外部，
 * 所以复制前再过一遍 [AppLog.redact]。
 */
@Composable
internal fun LogScreen(onBack: () -> Unit) {
    BackHandler { onBack() }
    val context = androidx.compose.ui.platform.LocalContext.current
    var text by remember { mutableStateOf(AppLog.read(context)) }
    var copied by remember { mutableStateOf(false) }
    var shared by remember { mutableStateOf(false) }
    val size = remember(text) { AppLog.sizeBytes(context) }

    val full = remember(text) {
        AppLog.redact(
            buildString {
                append(Diagnostics.report(context))
                appendLine()
                appendLine("────── 日志 ──────")
                append(text)
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }

        Spacer(Modifier.height(10.dp))
        Text("日志", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
        Spacer(Modifier.height(3.dp))
        Text(
            if (text.isBlank()) {
                "还没有日志。签到或登录跑过一次之后就会有了。"
            } else {
                "最近 7 天 · ${formatSize(size)} · 凭据已脱敏"
            },
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.5.sp,
        )

        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LogAction(
                text = if (copied) "已复制" else "复制全部",
                onClick = {
                    copyToClipboard(context, full)
                    copied = true
                },
            )
            LogAction(
                text = if (shared) "已分享" else "分享文件",
                onClick = {
                    shared = shareLog(context, full)
                },
            )
            LogAction(
                text = "清空",
                muted = true,
                onClick = {
                    AppLog.clear(context)
                    text = ""
                    copied = false
                    shared = false
                },
            )
        }

        Spacer(Modifier.height(6.dp))
        Text(
            "把这份日志发给我就能定位问题。它包含请求路径、返回内容和错误堆栈，不含账号密码。",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.sp,
        )

        Spacer(Modifier.height(14.dp))
        if (text.isBlank()) {
            Boxed(text = "暂无日志")
        } else {
            // 一次最多显示 2000 行：再多界面会卡，而排查近几天的行为已经够用
            val lines = text.lines()
            val shown = if (lines.size > 2_000) lines.takeLast(2_000) else lines
            Boxed(
                text = if (lines.size > 2_000) {
                    "…（前面 ${lines.size - 2_000} 行已省略，复制与分享仍是完整内容）\n" +
                        shown.joinToString("\n")
                } else {
                    shown.joinToString("\n")
                },
            )
        }

        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun Boxed(text: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .glass(RoundedCornerShape(16.dp), raised = false)
            .padding(14.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.5.sp,
            lineHeight = 16.sp,
        )
    }
}

@Composable
private fun LogAction(text: String, muted: Boolean = false, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (muted) Ink.muted else Ink.accent,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Ink.raised.copy(alpha = 0.5f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

private fun formatSize(bytes: Long): String = when {
    bytes <= 0 -> "0 KB"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "${bytes / 1024 / 1024} MB"
}

/** 分享成一个文本文件：比复制到剪贴板更适合长日志，也方便直接发到微信。 */
private fun shareLog(context: Context, text: String): Boolean = runCatching {
    val file = java.io.File(java.io.File(context.cacheDir, "exports").apply { mkdirs() }, "盒签日志.txt")
    file.writeText(text, Charsets.UTF_8)
    val uri = androidx.core.content.FileProvider.getUriForFile(
        context,
        "${context.packageName}.files",
        file,
    )
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "盒签日志")
        clipData = ClipData.newRawUri("盒签日志", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "发送日志").apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    })
    true
}.getOrDefault(false)

private fun copyToClipboard(context: Context, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    manager.setPrimaryClip(ClipData.newPlainText("盒签日志", text))
}
