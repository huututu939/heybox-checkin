package com.heybox.checkin.ui

import androidx.compose.foundation.interaction.MutableInteractionSource

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.BuildConfig
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberSmall
import com.heybox.checkin.ui.theme.glass
import kotlinx.coroutines.delay

/** 首启提示的版本号：文案或规则变了就 +1，老用户会重新看到一次。 */
const val NOTICE_VERSION = 2

/** 强制阅读的最短秒数。 */
private const val READ_SECONDS = 5

/**
 * 首次启动的风险与数据说明。
 *
 * 原来只有一个「开始使用」按钮，多数人直接划过去。现在要求两件事都做到才放行：
 * 勾选「我已阅读并同意」，并且停留够 [READ_SECONDS] 秒。两条都满足才写入本地标记。
 */
@Composable
fun WelcomeScreen(onAccept: () -> Unit) {
    var agreed by remember { mutableStateOf(false) }
    var remaining by remember { mutableIntStateOf(READ_SECONDS) }
    var visible by remember { mutableStateOf(true) }

    // 倒计时只在页面可见时走，退出再回来重新计时，避免「挂后台就跳过阅读」。
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        visible = true
        onPauseOrDispose {
            visible = false
            remaining = READ_SECONDS
        }
    }
    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        while (remaining > 0) {
            delay(1000)
            remaining -= 1
        }
    }

    val ready = canContinue(agreed, remaining)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp, vertical = 24.dp),
    ) {
        Text("盒签", style = MaterialTheme.typography.labelSmall, color = Ink.muted)
        Spacer(Modifier.height(10.dp))
        Text("开始之前", style = MaterialTheme.typography.displayLarge, color = Ink.ink)

        Spacer(Modifier.height(26.dp))
        NoticeBlock(
            index = "01",
            title = "它替你做什么",
            body = "每天在设定的时段里挑一个随机时间，自动完成已添加平台的签到与日常任务。" +
                "小黑盒的分享任务默认关闭，需要的话在账号详情里单独打开。",
        )
        Spacer(Modifier.height(12.dp))
        NoticeBlock(
            index = "02",
            title = "数据留在哪",
            body = "登录凭据（手机号、Cookie、设备标识）只加密存在这台手机上；请求直接发往各平台官方接口。" +
                "小黑盒登录时会加载官方设备指纹组件（static.portal101.cn，源码带 SHA-256 校验）。" +
                "没有中转服务器、没有统计 SDK，也不读取通讯录、相册与位置。" +
                "如果你主动开启群推送，签到结果会发到你自己配置的群机器人。",
        )
        Spacer(Modifier.height(12.dp))
        NoticeBlock(
            index = "03",
            title = "你要承担的",
            body = "这是非官方工具，与各平台官方无任何关联或授权。账号被风控、奖励异常的风险由使用者自行承担；" +
                "请勿用于代签、售卖。若要发给别人，请自行确认平台协议与当地法规。",
        )

        Spacer(Modifier.height(24.dp))
        Text(
            "登录后会带你检查权限，并试跑一次。",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
        )

        Spacer(Modifier.height(18.dp))
        ConsentRow(agreed = agreed, onToggle = { agreed = !agreed })

        Spacer(Modifier.height(16.dp))
        Button(
            onClick = onAccept,
            enabled = ready,
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Ink.accent,
                contentColor = Ink.onAccent,
                disabledContainerColor = Ink.raised,
                disabledContentColor = Ink.muted,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            Text(
                when {
                    remaining > 0 -> "请先阅读 $remaining 秒"
                    !agreed -> "请先勾选同意"
                    else -> "开始使用"
                },
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            footerText(),
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(24.dp))
    }
}

/** 两道门槛：停留满 [READ_SECONDS] 秒并勾选同意，才能进入。 */
internal fun canContinue(agreed: Boolean, remaining: Int): Boolean = agreed && remaining <= 0

/** 底部只留版本号：阅读倒计时和勾选提示都在主按钮上，不重复写一遍。 */
internal fun footerText(): String = "v${BuildConfig.VERSION_NAME}"

@Composable
private fun ConsentRow(agreed: Boolean, onToggle: () -> Unit) {
    val scale = rememberMotionScale()
    val source = remember { MutableInteractionSource() }
    val boxColor by animateColorAsState(
        targetValue = if (agreed) Ink.ink else Color.Transparent,
        animationSpec = MotionToken.Control.spec(scale),
        label = "consentBox",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.98f)
            .clip(RoundedCornerShape(14.dp))
            .background(Ink.raised)
            .clickable(interactionSource = source, onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(boxColor)
                .border(
                    width = 1.5.dp,
                    color = if (agreed) Ink.ink else Ink.line,
                    shape = RoundedCornerShape(6.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (agreed) {
                val tick = Ink.onInk
                Canvas(Modifier.size(13.dp)) {
                    val stroke = 1.8.dp.toPx()
                    drawLine(
                        color = tick,
                        start = androidx.compose.ui.geometry.Offset(size.width * 0.17f, size.height * 0.52f),
                        end = androidx.compose.ui.geometry.Offset(size.width * 0.39f, size.height * 0.75f),
                        strokeWidth = stroke,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                    )
                    drawLine(
                        color = tick,
                        start = androidx.compose.ui.geometry.Offset(size.width * 0.39f, size.height * 0.75f),
                        end = androidx.compose.ui.geometry.Offset(size.width * 0.83f, size.height * 0.28f),
                        strokeWidth = stroke,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                    )
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                "我已阅读并同意以上说明",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.ink,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun NoticeBlock(index: String, title: String, body: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp)
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row {
            Text(index, style = NumberSmall, color = Ink.accent, fontSize = 11.sp)
            Spacer(Modifier.width(10.dp))
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = Ink.ink,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(body, style = MaterialTheme.typography.bodySmall, color = Ink.muted)
    }
}
