package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink

/**
 * 今日收益（全部，Native）。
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
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        BackCircleButton(onBack = onBack)
        Spacer(Modifier.height(12.dp))
        Text(
            "今日收益",
            style = AppType.pageTitle,
            color = Ink.ink,
            modifier = Modifier.padding(start = 2.dp),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            if (gains.isEmpty()) "今天还没有可计入的收益" else "${gains.size} 个平台有收益",
            style = AppType.note,
            color = Ink.ink2,
            modifier = Modifier.padding(start = 2.dp),
        )
        Spacer(Modifier.height(14.dp))

        if (gains.isEmpty()) {
            Spacer(Modifier.height(14.dp))
            Text(
                "今天还没有可计入的收益",
                style = AppType.note,
                color = Ink.ink2,
            )
            return@Column
        }

        ListPanel {
            gains.forEachIndexed { index, gain ->
                NativeListRow(
                    title = gain.platform.label,
                    subtitle = gain.lines.joinToString(" · "),
                    showDivider = index > 0,
                    leading = {
                        Box(Modifier.size(30.dp), contentAlignment = Alignment.CenterStart) {
                            PlatformIcon(
                                platform = gain.platform,
                                iconSize = 20,
                                description = null,
                                boxed = false,
                            )
                        }
                    },
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
