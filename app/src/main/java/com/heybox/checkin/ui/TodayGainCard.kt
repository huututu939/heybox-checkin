package com.heybox.checkin.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink

/**
 * 今日收益：一行入口，不再单独占一张列表卡。
 *
 * 进度回答「签了几个」，这一行把「领到了什么」收成一个可点的目的地；
 * 只在真有收益时出现——今天还没跑的时候没有可说的。
 */
@Composable
internal fun TodayGainCard(
    totalPlatforms: Int,
    onOpenAll: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    ListPanel {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp)
                .pressScale(source, pressedScale = 0.985f)
                .clickable(
                    interactionSource = source,
                    indication = null,
                    role = Role.Button,
                    onClick = onOpenAll,
                )
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(30.dp), contentAlignment = Alignment.CenterStart) {
                GiftGlyph(Modifier.size(18.dp), color = Ink.ink2)
            }
            Spacer(Modifier.width(12.dp))
            Text("今日收益", style = AppType.rowTitle, color = Ink.ink)
            Spacer(Modifier.width(5.dp))
            Text(
                "$totalPlatforms 个平台",
                style = AppType.rowSub,
                color = Ink.ink2,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            Text("查看全部", style = AppType.rowSub, color = Ink.ink2, maxLines = 1)
            Spacer(Modifier.width(4.dp))
            ChevronIcon(Modifier.size(13.dp), color = Ink.ink2, strokeWidth = 1.8.dp)
        }
    }
}
