package com.heybox.checkin.ui

import androidx.compose.runtime.remember

import androidx.compose.foundation.interaction.MutableInteractionSource

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.core.platform.mihoyo.mihoyoGameNames
import com.heybox.checkin.data.MAX_CUSTOM_SLOTS
import com.heybox.checkin.data.maxSlots
import com.heybox.checkin.data.Platform
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass

/**
 * 添加平台：先选平台，再进对应的登录页。
 *
 * 每个平台右上角标着已用槽位（1/2、2/2）。满的平台直接不可点——
 * 上限要看得见，而不是点进去才被告知。
 */
@Composable
internal fun PlatformPickerScreen(
    used: Map<Platform, Int>,
    onBack: () -> Unit,
    onPick: (Platform) -> Unit,
    customUsed: Int = 0,
    onCustom: () -> Unit = {},
) {
    // 这是首页里的条件分支，不拦系统返回会直接 finish 掉 Activity
    BackHandler { onBack() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(6.dp))
        TextButton(onClick = onBack, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }

        Spacer(Modifier.height(10.dp))
        Text("添加平台", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
        Spacer(Modifier.height(16.dp))

        Platform.entries.filter { it != Platform.CUSTOM }.forEach { platform ->
            val count = used[platform] ?: 0
            val full = count >= maxSlots(platform)
            val source = remember { MutableInteractionSource() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .pressScale(source, pressedScale = 0.97f, enabled = !full)
                    .clip(RoundedCornerShape(20.dp))
                    .background(if (full) Ink.raised.copy(alpha = 0.35f) else Ink.raised.copy(alpha = 0.55f))
                    .clickable(interactionSource = source, enabled = !full) { onPick(platform) }
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlatformIcon(platform = platform, iconSize = 34, description = platform.label)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        platform.label,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (full) Ink.muted else Ink.ink,
                        fontSize = 15.sp,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        when (platform) {
                            Platform.HEYBOX -> "手机号登录"
                            Platform.BILIBILI -> "扫码或手机号"
                            Platform.TIEBA -> "手机号登录"
                            Platform.NETEASE -> "扫码或手机号"
                            Platform.MIHOYO -> "网页登录 · ${mihoyoGameNames()}"
                            Platform.SKLAND -> "扫码或网页 · 明日方舟/终末地"
                            Platform.KURO -> "网页登录 · 鸣潮/战双"
                            Platform.SONKWO -> "网页登录"
                            Platform.WEIBO -> "网页登录 · 超话签到"
                            Platform.CLOUD189 -> "扫码登录"
                            Platform.SMZDM -> "网页登录"
                            Platform.QUARK -> "扫码登录 · 领空间"
                            Platform.VIVO -> "网页登录"
                            Platform.ZAIMANHUA -> "网页登录"
                            Platform.QIDIAN -> "抓包凭据"
                            Platform.BAIDUPAN -> "网页登录 · 签到答题"
                            Platform.WORKBUDDY -> "网页登录 · 国内版/国际版"
                            Platform.OPPO -> "网页登录"
                            Platform.CUSTOM -> "YAML 配方"
                        },
                        style = NumberTiny,
                        color = Ink.muted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    "$count/${maxSlots(platform)}",
                    style = NumberTiny,
                    color = if (full) Ink.muted else Ink.ink,
                    fontSize = 12.sp,
                )
                if (!full) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "›",
                        style = MaterialTheme.typography.titleMedium,
                        color = Ink.muted,
                        fontSize = 18.sp,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        Spacer(Modifier.height(10.dp))
        val customSource = remember { MutableInteractionSource() }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .pressScale(customSource, pressedScale = 0.97f)
                .clip(RoundedCornerShape(20.dp))
                .background(Ink.raised.copy(alpha = 0.55f))
                .clickable(interactionSource = customSource, onClick = onCustom, role = Role.Button)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlatformIcon(platform = Platform.CUSTOM, iconSize = 34)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "自定义配方",
                    style = MaterialTheme.typography.titleMedium,
                    color = Ink.ink,
                    fontSize = 15.sp,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "YAML 配方",
                    style = NumberTiny,
                    color = Ink.muted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                "$customUsed/$MAX_CUSTOM_SLOTS",
                style = NumberTiny,
                color = Ink.ink,
                fontSize = 12.sp,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "›",
                style = MaterialTheme.typography.titleMedium,
                color = Ink.muted,
                fontSize = 18.sp,
            )
        }

        Spacer(Modifier.height(24.dp))
    }
}
