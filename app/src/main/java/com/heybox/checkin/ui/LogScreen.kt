package com.heybox.checkin.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.Diagnostics
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.heybox.checkin.ui.theme.AppType

/** 页面上最多显示多少行：复制与分享仍然是完整内容。 */
private const val MAX_LOG_LINES = 2_000

/**
 * 日志页：用户遇到问题时抓一份发出来。
 *
 * 页面里能看到最近发生了什么，也能一键复制或分享成文件。
 * 日志只记 App 自己的事，账号凭据已在写入时脱敏——但它终究要发到外部，
 * 所以复制前再过一遍 [AppLog.redact]。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LogScreen(onBack: () -> Unit) {
    BackHandler { onBack() }
    val context = androidx.compose.ui.platform.LocalContext.current
    var text by remember { mutableStateOf(AppLog.read(context)) }
    var copied by remember { mutableStateOf(false) }
    var shared by remember { mutableStateOf(false) }
    var preparing by remember { mutableStateOf(false) }
    val size = remember(text) { AppLog.sizeBytes(context) }
    val scope = rememberCoroutineScope()

    /**
     * 完整内容（环境报告 + 日志）只在真要复制或分享时才算。
     *
     * 脱敏要跑七十多个正则，百万字日志算一遍得一两秒——放在组合期会先把界面卡住，
     * 复制按钮点了也没反应。挪到后台线程，按钮上给个「处理中」。
     */
    fun withFull(action: (String) -> Unit) {
        if (preparing) return
        preparing = true
        scope.launch {
            val full = withContext(Dispatchers.Default) {
                AppLog.redact(
                    buildString {
                        append(Diagnostics.report(context))
                        appendLine()
                        appendLine("────── 日志 ──────")
                        append(text)
                    },
                )
            }
            action(full)
            preparing = false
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
        BackCircleButton(onBack = onBack)

        Spacer(Modifier.height(12.dp))
        Text(
            "日志",
            style = AppType.pageTitle,
            color = Ink.ink,
            modifier = Modifier.padding(start = 2.dp),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            if (text.isBlank()) {
                "还没有日志。签到或登录跑过一次之后就会有了。"
            } else {
                "最近 7 天 · ${formatSize(size)} · 凭据已脱敏"
            },
            style = AppType.note,
            color = Ink.ink2,
            modifier = Modifier.padding(start = 2.dp),
        )

        Spacer(Modifier.height(14.dp))
        if (text.isNotBlank()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                LogAction(
                    text = when {
                        preparing -> "处理中…"
                        copied -> "已复制"
                        else -> "复制全部"
                    },
                    enabled = !preparing,
                    onClick = {
                        withFull {
                            copyToClipboard(context, it)
                            copied = true
                        }
                    },
                )
                LogAction(
                    text = if (shared) "已分享" else "分享文件",
                    enabled = !preparing,
                    onClick = {
                        withFull {
                            shared = shareLog(context, it)
                        }
                    },
                )
                LogAction(
                    text = "清空",
                    muted = true,
                    enabled = !preparing,
                    onClick = {
                        AppLog.clear(context)
                        text = ""
                        copied = false
                        shared = false
                    },
                )
            }

            Spacer(Modifier.height(8.dp))
            Text(
                "发给维护者定位问题。",
                style = AppType.caption,
                color = Ink.ink2,
            )

            Spacer(Modifier.height(12.dp))
            // 日志正文一行一个，只渲染看得见的那些。
            //
            // 以前是把两千行塞进一个 Text、再套一层 1dp 圆角描边：
            // 圆角描边要按容器高度生成一张位图，几万 dp 高 → 位图几百 MB → 直接崩。
            // 现在容器只画底色，描边自己画（不生成位图），正文用 LazyColumn 一行一个。
            val lines = remember(text) { text.lines() }
            val shown = remember(lines) {
                if (lines.size > MAX_LOG_LINES) lines.takeLast(MAX_LOG_LINES) else lines
            }
            // 颜色要在外面取：drawBehind 的 lambda 不是 composable 作用域
            val lineColor = Ink.hairline
            val surface = Ink.surface
            val scale = rememberMotionScale()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(surface)
                    .drawBehind {
                        // 手画细线：不用 border 修饰符，它会按容器尺寸去生成位图
                        drawRoundRect(
                            color = lineColor,
                            cornerRadius = CornerRadius(20.dp.toPx()),
                            style = Stroke(width = 1.dp.toPx()),
                        )
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                if (lines.size > MAX_LOG_LINES) {
                    Text(
                        "…（前面 ${lines.size - MAX_LOG_LINES} 行已省略，复制与分享仍是完整内容）",
                        style = AppType.caption,
                        color = Ink.ink2,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    state = rememberLazyListState(),
                ) {
                    items(shown) { line ->
                        Text(
                            line,
                            style = AppType.caption.copy(fontFamily = FontFamily.Monospace),
                            color = Ink.ink2,
                            fontSize = 11.sp,
                            lineHeight = 17.sp,
                            // 新追加的行弹进来，其余行跟着让位
                            modifier = Modifier.animateItem(
                                fadeInSpec = MotionToken.Control.spec(scale),
                                placementSpec = MotionToken.Bounce.spec(scale),
                            ),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun LogAction(
    text: String,
    muted: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .pressScale(source, pressedScale = 0.94f, enabled = enabled)
            .clip(RoundedCornerShape(percent = 50))
            .background(Ink.well)
            .clickable(interactionSource = source, enabled = enabled, onClick = onClick, role = Role.Button)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = AppType.rowSub.copy(fontWeight = FontWeight.SemiBold),
            color = (if (muted) Ink.ink2 else Ink.accentText).let { if (enabled) it else Ink.ink2 },
        )
    }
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
    val chooser = Intent.createChooser(intent, "发送日志").apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    // 和分享历史一样走 startActivityKept：不再让「最近任务隐藏」把任务连同分享一起结束
    startActivityKept(context, chooser)
}.getOrDefault(false)
