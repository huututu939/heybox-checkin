package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.Color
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
    val summary = if (messages.isEmpty()) sync else {
        "${if (unread > 0) "$unread 条未读" else "全部读完"} · $sync"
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
            verticalAlignment = Alignment.Bottom,
        ) {
            Text("收件箱", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
            Text(
                if (syncing) "同步中…" else "刷新",
                style = MaterialTheme.typography.bodySmall,
                color = if (syncing) Ink.muted else Ink.accent,
                fontSize = 12.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = !syncing, onClick = onRefresh)
                    .padding(horizontal = 6.dp, vertical = 5.dp),
            )
        }

        Spacer(Modifier.height(3.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(summary, style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 11.5.sp)
            if (unread > 0) {
                Text(
                    "全部已读",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.accent,
                    fontSize = 11.5.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onMarkAllRead)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }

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
private fun InboxCard(
    message: InboxMessage,
    read: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    onOpenLink: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(RoundedCornerShape(20.dp), raised = false)
            .clickable(onClick = onToggle)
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

        if (expanded) {
            if (message.body.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    message.body,
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 13.sp,
                    lineHeight = 21.sp,
                    modifier = Modifier.padding(start = 14.dp),
                )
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
                        .clip(RoundedCornerShape(7.dp))
                        .clickable { onOpenLink(link) }
                        .padding(vertical = 4.dp),
                )
            }
        } else {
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
        Text("暂时没有通知", style = MaterialTheme.typography.headlineSmall, color = Ink.ink)
        Spacer(Modifier.height(5.dp))
        Text(
            when {
                syncing -> "正在同步…"
                !lastCheckOk -> "拉取失败，检查网络后点右上角刷新"
                else -> "有新的公告会出现在这里"
            },
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.5.sp,
        )
    }
}