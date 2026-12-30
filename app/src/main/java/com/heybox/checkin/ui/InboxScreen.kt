package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.InboxLevel
import com.heybox.checkin.data.InboxMessage
import com.heybox.checkin.data.inboxPreview
import com.heybox.checkin.data.inboxTimeLabel
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass

/**
 * 收件箱二级页：整页留给公告，正文可以放心写长，后续加图片也有足够宽度。
 *
 * 列表内展开正文；未读状态只存在本机，点开一条就记为已读。
 */
@Composable
internal fun InboxScreen(
    messages: List<InboxMessage>,
    readIds: Set<String>,
    syncing: Boolean,
    lastCheckedAt: Long,
    lastCheckOk: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onMarkRead: (String) -> Unit,
    onMarkAllRead: () -> Unit,
    onOpenLink: (String) -> Unit,
) {
    BackHandler { onBack() }
    var expandedId by remember { mutableStateOf<String?>(null) }
    // 公告被撤掉后别留下一个展开着的空 id
    LaunchedEffect(messages) {
        if (expandedId != null && messages.none { it.id == expandedId }) expandedId = null
    }
    val unread = messages.count { it.id !in readIds }
    val sync = when {
        lastCheckedAt <= 0L -> "还没同步过"
        lastCheckOk -> "上次同步 ${formatTime(lastCheckedAt)}"
        else -> "上次同步失败 ${formatTime(lastCheckedAt)}"
    }
    val summary = when {
        syncing -> "正在同步…"
        messages.isEmpty() -> sync
        else -> "${if (unread > 0) "$unread 条未读" else "全部读完"} · $sync"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(
            onClick = onBack,
            contentPadding = PaddingValues(0.dp),
        ) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("收件箱", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (unread > 0) {
                    HeaderIcon("全部已读", color = Ink.accent, onClick = onMarkAllRead) { tint ->
                        drawCheckAll(tint)
                    }
                }
                HeaderIcon(
                    label = if (syncing) "正在同步" else "刷新",
                    enabled = !syncing,
                    onClick = onRefresh,
                ) { tint ->
                    drawRefresh(tint)
                }
            }
        }

        Spacer(Modifier.height(3.dp))
        Text(summary, style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 11.5.sp)

        Spacer(Modifier.height(14.dp))
        if (messages.isEmpty()) {
            EmptyInbox(syncing = syncing, lastCheckOk = lastCheckOk)
        } else {
            messages.forEach { message ->
                InboxCard(
                    message = message,
                    read = message.id in readIds,
                    expanded = expandedId == message.id,
                    onToggle = {
                        if (expandedId == message.id) {
                            expandedId = null
                        } else {
                            expandedId = message.id
                            if (message.id !in readIds) onMarkRead(message.id)
                        }
                    },
                    onOpenLink = onOpenLink,
                )
                Spacer(Modifier.height(10.dp))
            }
        }
        Spacer(Modifier.height(18.dp))
    }
}

@Composable
private fun HeaderIcon(
    label: String,
    color: Color = Ink.muted,
    enabled: Boolean = true,
    onClick: () -> Unit,
    draw: DrawScope.(Color) -> Unit,
) {
    val tint = if (enabled) color else color.copy(alpha = 0.35f)
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .size(38.dp)
            .pressScale(source, pressedScale = 0.90f, enabled = enabled)
            .clip(RoundedCornerShape(11.dp))
            .background(Ink.raised.copy(alpha = 0.45f))
            .clickable(
                interactionSource = source,
                enabled = enabled,
                onClickLabel = label,
                onClick = onClick,
            )
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(19.dp)) { draw(tint) }
    }
}

private fun DrawScope.drawRefresh(color: Color) {
    val stroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
    val w = size.width
    val h = size.height
    drawArc(
        color = color,
        startAngle = -50f,
        sweepAngle = 285f,
        useCenter = false,
        topLeft = Offset(w * 0.16f, h * 0.16f),
        size = Size(w * 0.68f, h * 0.68f),
        style = stroke,
    )
    // 起点在右上，两条短线拼出箭头；比整段文字更省空间
    val tip = Offset(w * 0.72f, h * 0.24f)
    drawLine(color, tip, Offset(w * 0.60f, h * 0.23f), stroke.width, StrokeCap.Round)
    drawLine(color, tip, Offset(w * 0.73f, h * 0.11f), stroke.width, StrokeCap.Round)
}

private fun DrawScope.drawCheckAll(color: Color) {
    val stroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val w = size.width
    val h = size.height
    val first = Path().apply {
        moveTo(w * 0.08f, h * 0.54f)
        lineTo(w * 0.26f, h * 0.72f)
        lineTo(w * 0.50f, h * 0.38f)
    }
    val second = Path().apply {
        moveTo(w * 0.42f, h * 0.54f)
        lineTo(w * 0.60f, h * 0.72f)
        lineTo(w * 0.92f, h * 0.24f)
    }
    drawPath(first, color, style = stroke)
    drawPath(second, color, style = stroke)
}

@Composable
private fun InboxCard(
    message: InboxMessage,
    read: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    onOpenLink: (String) -> Unit,
) {
    val scale = rememberMotionScale()
    val source = remember { MutableInteractionSource() }
    val linkSource = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.98f)
            .glass(20.dp, raised = false)
            .clickable(interactionSource = source, role = Role.Button, onClick = onToggle)
            .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (read) Color.Transparent else Ink.error),
            )
            Spacer(Modifier.size(8.dp))
            Text(
                message.title,
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.ink,
                fontWeight = if (read) FontWeight.Medium else FontWeight.SemiBold,
                fontSize = 14.sp,
                lineHeight = 21.sp,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.size(8.dp))
            Text(
                inboxTimeLabel(message.publishedAt),
                style = NumberTiny,
                color = Ink.muted,
                fontSize = 10.sp,
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(animationSpec = MotionToken.Control.spec(scale)) +
                fadeIn(animationSpec = MotionToken.Control.spec(scale)),
            exit = shrinkVertically(animationSpec = MotionToken.Control.spec(scale)) +
                fadeOut(animationSpec = MotionToken.Control.spec(scale)),
        ) {
            Column {
                if (message.body.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    InboxBody(message.body)
                }
                message.image?.let { image ->
                    Spacer(Modifier.height(10.dp))
                    InboxRemoteImage(image)
                }
                message.link?.let { link ->
                    Spacer(Modifier.height(7.dp))
                    Text(
                        "查看详情",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.accent,
                        fontSize = 12.5.sp,
                        modifier = Modifier
                            .padding(start = 14.dp)
                            .pressScale(linkSource, pressedScale = 0.94f)
                            .clip(RoundedCornerShape(7.dp))
                            .clickable(interactionSource = linkSource) { onOpenLink(link) }
                            .padding(vertical = 4.dp),
                    )
                }
            }
        }
        if (!expanded) {
            val preview = inboxPreview(message)
            if (preview.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 14.dp),
                )
            }
        }

        val tags = buildList {
            if (message.pinned) add("置顶")
            when (message.level) {
                InboxLevel.IMPORTANT -> add("重要")
                InboxLevel.WARNING -> add("维护")
                InboxLevel.INFO -> Unit
            }
        }
        if (tags.isNotEmpty()) {
            Spacer(Modifier.height(7.dp))
            Row(
                modifier = Modifier.padding(start = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                tags.forEach { tag -> InboxTag(tag, message.level) }
            }
        }
    }
}

@Composable
private fun InboxTag(text: String, level: InboxLevel) {
    val color = if (level == InboxLevel.WARNING) Ink.error else Ink.accent
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        fontSize = 9.5.sp,
        letterSpacing = 0.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.13f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun EmptyInbox(syncing: Boolean, lastCheckOk: Boolean) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EnvelopeGlyph(modifier = Modifier.size(46.dp), color = Ink.muted.copy(alpha = 0.65f))
        Spacer(Modifier.height(12.dp))
        Text("还没有通知", style = MaterialTheme.typography.headlineSmall, color = Ink.ink)
        // 同步中的提示在标题下面已经有了；拉取失败才需要在空态里多一句指引
        if (!syncing && !lastCheckOk) {
            Spacer(Modifier.height(5.dp))
            Text(
                "拉取失败，检查网络后点右上角刷新",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.5.sp,
            )
        }
    }
}

/**
 * 公告正文：直接贴更新日志那套格式就行。
 *
 * `### 标题` 渲染成小节标题，`- ` 渲染成项目符号，空行分段；其它原样显示。
 * 这样发公告时不用把 release-notes 再改写成「公告体」，复制过来即可。
 */
@Composable
private fun InboxBody(text: String) {
    Column(modifier = Modifier.padding(start = 14.dp)) {
        text.lines().forEach { raw ->
            val line = raw.trimEnd()
            when {
                line.startsWith("### ") -> Text(
                    line.removePrefix("### "),
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.ink,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.5.sp,
                    lineHeight = 20.sp,
                    modifier = Modifier.padding(top = 10.dp, bottom = 3.dp),
                )
                line.startsWith("## ") -> Text(
                    line.removePrefix("## "),
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.ink,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    modifier = Modifier.padding(bottom = 3.dp),
                )
                line.startsWith("- ") -> Text(
                    "· " + line.removePrefix("- "),
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 13.sp,
                    lineHeight = 21.sp,
                    modifier = Modifier.padding(start = 2.dp, bottom = 2.dp),
                )
                line.isBlank() -> Spacer(Modifier.height(6.dp))
                else -> Text(
                    line,
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 13.sp,
                    lineHeight = 21.sp,
                )
            }
        }
    }
}
