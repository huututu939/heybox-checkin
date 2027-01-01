package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.heybox.checkin.core.platform.mihoyo.mihoyoGameNames
import com.heybox.checkin.data.MAX_CUSTOM_SLOTS
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.maxSlots
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink

/**
 * 添加平台（Native）：一整块玻璃列表卡。
 *
 * 每个平台右侧标着已用槽位（1/2、2/2）。满的平台直接不可点、整行退成 ink-3——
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

    val platforms = Platform.entries.filter { it != Platform.CUSTOM }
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
            "添加平台",
            style = AppType.pageTitle,
            color = Ink.ink,
            modifier = Modifier.padding(start = 2.dp),
        )
        Spacer(Modifier.height(14.dp))

        ListPanel {
            platforms.forEachIndexed { index, platform ->
                val count = used[platform] ?: 0
                val full = count >= maxSlots(platform)
                NativeListRow(
                    title = platform.label,
                    subtitle = platformHint(platform).takeIf { it.isNotBlank() },
                    showDivider = index > 0,
                    enabled = !full,
                    leading = {
                        androidx.compose.foundation.layout.Box(
                            Modifier.size(30.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            PlatformIcon(
                                platform = platform,
                                iconSize = 20,
                                description = platform.label,
                                boxed = false,
                                glyphColor = if (full) Ink.ink2 else Ink.ink2,
                            )
                        }
                    },
                    trailing = {
                        RowTrailing(
                            value = "$count/${maxSlots(platform)}",
                            color = if (full) Ink.ink2 else Ink.ink2,
                            chevron = !full,
                        )
                    },
                    onClick = if (full) null else ({ onPick(platform) }),
                )
            }
            RowDivider(inset = 60.dp)
            NativeListRow(
                title = "自定义配方",
                subtitle = null,
                showDivider = false,
                leading = {
                    androidx.compose.foundation.layout.Box(
                        Modifier.size(30.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        PlatformIcon(
                            platform = Platform.CUSTOM,
                            iconSize = 20,
                            description = "自定义配方",
                            boxed = false,
                        )
                    }
                },
                trailing = {
                    RowTrailing(
                        value = "$customUsed/$MAX_CUSTOM_SLOTS",
                        color = Ink.ink2,
                        chevron = true,
                    )
                },
                onClick = onCustom,
            )
        }

        Spacer(Modifier.height(24.dp))
    }
}

/** 只给真正需要说明「怎么登录 / 有什么分支」的 3 个平台留副标题，其余行只留名字。 */
private fun platformHint(platform: Platform): String = when (platform) {
    Platform.KURO -> "网页登录 · 手机验证码"
    Platform.QIDIAN -> "抓包凭据"
    Platform.WORKBUDDY -> "国内版 / 国际版"
    else -> ""
}
