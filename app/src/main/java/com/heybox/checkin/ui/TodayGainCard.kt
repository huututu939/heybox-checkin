package com.heybox.checkin.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberSmall
import com.heybox.checkin.ui.theme.glass

/**
 * 今天页的「今日收益」卡。
 *
 * 回答的是「今天领到了什么」——进度卡回答的是「签了几个」，两件事。
 *
 * 平台上只放得下几个，其余的收在「还有 N 个」里，点进去看全屏页。
 */
@Composable
internal fun TodayGainCard(
    gains: List<TodayGain>,
    /** 还有几个平台没列出来。 */
    restCount: Int,
    onOpenAll: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "今日收益",
                style = MaterialTheme.typography.titleMedium,
                color = Ink.ink,
                fontSize = 14.sp,
            )
            Spacer(Modifier.width(7.dp))
            Text(
                // 卡上只显示前几个平台，但这里说的是今天有收益的总数
                "${gains.size + restCount} 个平台",
                style = NumberSmall,
                color = Ink.muted,
                fontSize = 11.5.sp,
            )
        }

        Spacer(Modifier.height(10.dp))

        gains.forEach { gain ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlatformIcon(platform = gain.platform, iconSize = 26)
                Spacer(Modifier.width(9.dp))
                Text(
                    gain.platform.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.ink,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    gain.lines.joinToString(" · "),
                    style = NumberSmall,
                    color = Ink.muted,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (restCount > 0) {
            val source = remember { MutableInteractionSource() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                    .clickable(
                        interactionSource = source,
                        role = androidx.compose.ui.semantics.Role.Button,
                        onClick = onOpenAll,
                    )
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "还有 $restCount 个平台有收益",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "查看全部",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    "›",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.accent,
                    fontSize = 15.sp,
                )
            }
        }
    }
}
