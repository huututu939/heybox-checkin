package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberSmall
import com.heybox.checkin.ui.theme.glass

/**
 * 今日收益（全部）。
 *
 * 今天页的收益卡只放得下几个平台，剩下的来这里看全的。
 * 仍是按平台一行一行列：不同平台的积分、空间、经验不是同一种东西，
 * 加成一个总数是假的。
 */
@Composable
internal fun TodayGainsScreen(
    gains: List<TodayGain>,
    onBack: () -> Unit,
) {
    BackHandler { onBack() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onBack, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }
        Spacer(Modifier.height(10.dp))
        Text("今日收益", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
        Spacer(Modifier.height(3.dp))
        Text(
            if (gains.isEmpty()) "今天还没有可计入的收益" else "${gains.size} 个平台有收益",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.5.sp,
        )
        Spacer(Modifier.height(16.dp))

        if (gains.isEmpty()) {
            Text(
                "签到成功后这里会列出各平台领到的收益增量；只计签到次数、没有增量的平台不会出现。",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.muted,
                fontSize = 12.5.sp,
            )
            return@Column
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .glass(24.dp, raised = false)
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            gains.forEach { gain ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlatformIcon(platform = gain.platform, iconSize = 30)
                    Spacer(Modifier.width(11.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            gain.platform.label,
                            style = MaterialTheme.typography.titleMedium,
                            color = Ink.ink,
                            fontSize = 14.sp,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            gain.lines.joinToString(" · "),
                            style = NumberSmall,
                            color = Ink.muted,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            "不同平台的积分、空间、经验不是同一种东西，所以按平台分列，不加总成一个数。",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.5.sp,
            lineHeight = 17.sp,
        )
        Spacer(Modifier.height(24.dp))
    }
}
