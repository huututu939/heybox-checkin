package com.heybox.checkin.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.Platform
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberSmall
import com.heybox.checkin.ui.theme.NumberStyle
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass

/**
 * 统一签到看板里的一个账号卡。
 *
 * 小黑盒和 B 站、贴吧用同一张卡：平台图标 + 名字 + 一行状态 + 右侧结果。
 * 状态用图标和颜色表达，不写「已完成 / 待执行」这类句子——
 * 对勾、时钟、警示三个图形已经说清了，重复一遍只会挤掉信息。
 */
@Composable
internal fun AccountCard(
    entry: AccountEntry,
    state: AccountCardState,
    onClick: () -> Unit,
    onRelogin: () -> Unit,
    onResume: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp)
            .glass(24.dp, raised = false)
            .clickable(onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlatformIcon(platform = entry.platform)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    entry.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = Ink.ink,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    entry.platform.label,
                    style = NumberTiny,
                    color = Ink.muted,
                    fontSize = 11.sp,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                state.subtitle,
                style = NumberSmall,
                color = Ink.muted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        StatusMark(state = state, onRelogin = onRelogin, onResume = onResume)
    }
}

/** 账号卡右侧那块：结果、时刻，或者「重登 / 继续」按钮。 */
@Composable
internal fun StatusMark(
    state: AccountCardState,
    onRelogin: () -> Unit,
    onResume: () -> Unit,
) {
    when (state.kind) {
        AccountState.DONE -> Row(verticalAlignment = Alignment.CenterVertically) {
            MarkCheck()
            Spacer(Modifier.width(6.dp))
            Text(state.time, style = NumberTiny, color = Ink.muted, fontSize = 11.sp)
        }
        AccountState.RUNNING -> MarkSpinner()
        AccountState.PENDING -> Row(verticalAlignment = Alignment.CenterVertically) {
            MarkClock()
            Spacer(Modifier.width(6.dp))
            Text(state.time, style = NumberTiny, color = Ink.muted, fontSize = 11.sp)
        }
        AccountState.EXPIRED -> SmallAction("重登", Ink.error, onRelogin)
        AccountState.PAUSED -> SmallAction("继续", Ink.ink, onResume)
        AccountState.FAILED -> MarkAlert()
        AccountState.NONE -> SmallAction("登录", Ink.accent, onRelogin)
    }
}

/** 账号卡的状态：用来决定右侧画什么、下面那行写什么。 */
internal enum class AccountState { DONE, RUNNING, PENDING, EXPIRED, PAUSED, FAILED, NONE }

/**
 * 账号卡的一份渲染数据。
 *
 * 界面不自己判断「今天跑没跑」——那件事由 [com.heybox.checkin.data.AccountRegistry]
 * 和历史记录算出来，这里只负责显示。
 */
internal data class AccountCardState(
    val kind: AccountState,
    /** 卡片副标题：一句话说明这个账号今天的情况。 */
    val subtitle: String,
    /** 完成 / 待执行时显示的时刻。 */
    val time: String = "",
)

@Composable
internal fun PlatformIcon(platform: Platform, iconSize: Int = 38) {
    val tint = platform.tint()
    Box(
        modifier = Modifier
            .size(iconSize.dp)
            .clip(RoundedCornerShape((iconSize * 0.34f).dp))
            .background(tint.copy(alpha = 0.15f)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size((iconSize * 0.55f).dp)) {
            val stroke = Stroke(
                width = 1.7.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            )
            val w = size.width
            when (platform) {
                // 小黑盒：立方体
                Platform.HEYBOX -> {
                    val path = Path().apply {
                        moveTo(w * 0.08f, w * 0.30f)
                        lineTo(w * 0.50f, w * 0.10f)
                        lineTo(w * 0.92f, w * 0.30f)
                        lineTo(w * 0.92f, w * 0.70f)
                        lineTo(w * 0.50f, w * 0.90f)
                        lineTo(w * 0.08f, w * 0.70f)
                        close()
                    }
                    drawPath(path, tint, style = stroke)
                    drawLine(tint, Offset(w * 0.08f, w * 0.30f), Offset(w * 0.50f, w * 0.50f), stroke.width, StrokeCap.Round)
                    drawLine(tint, Offset(w * 0.92f, w * 0.30f), Offset(w * 0.50f, w * 0.50f), stroke.width, StrokeCap.Round)
                    drawLine(tint, Offset(w * 0.50f, w * 0.50f), Offset(w * 0.50f, w * 0.90f), stroke.width, StrokeCap.Round)
                }
                // B 站：屏幕加播放三角
                Platform.BILIBILI -> {
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(w * 0.08f, w * 0.24f),
                        size = Size(w * 0.84f, w * 0.60f),
                        cornerRadius = CornerRadius(w * 0.18f),
                        style = stroke,
                    )
                    val tri = Path().apply {
                        moveTo(w * 0.42f, w * 0.40f)
                        lineTo(w * 0.66f, w * 0.54f)
                        lineTo(w * 0.42f, w * 0.68f)
                        close()
                    }
                    drawPath(tri, tint)
                    drawLine(tint, Offset(w * 0.26f, w * 0.16f), Offset(w * 0.38f, w * 0.24f), stroke.width, StrokeCap.Round)
                    drawLine(tint, Offset(w * 0.74f, w * 0.16f), Offset(w * 0.62f, w * 0.24f), stroke.width, StrokeCap.Round)
                }
                // 贴吧：气泡加三个点
                Platform.TIEBA -> {
                    val bubble = Path().apply {
                        moveTo(w * 0.10f, w * 0.28f)
                        quadraticBezierTo(w * 0.10f, w * 0.12f, w * 0.50f, w * 0.12f)
                        quadraticBezierTo(w * 0.90f, w * 0.12f, w * 0.90f, w * 0.28f)
                        quadraticBezierTo(w * 0.90f, w * 0.44f, w * 0.90f, w * 0.60f)
                        quadraticBezierTo(w * 0.90f, w * 0.78f, w * 0.50f, w * 0.78f)
                        lineTo(w * 0.30f, w * 0.90f)
                        lineTo(w * 0.32f, w * 0.78f)
                        quadraticBezierTo(w * 0.10f, w * 0.78f, w * 0.10f, w * 0.60f)
                        close()
                    }
                    drawPath(bubble, tint, style = stroke)
                    listOf(0.34f, 0.50f, 0.66f).forEach { x ->
                        drawCircle(tint, radius = w * 0.045f, center = Offset(w * x, w * 0.45f))
                    }
                }
                // 网易云：八分音符
                Platform.NETEASE -> {
                    drawOval(
                        color = tint,
                        topLeft = Offset(w * 0.18f, w * 0.62f),
                        size = Size(w * 0.30f, w * 0.22f),
                    )
                    drawLine(
                        tint,
                        Offset(w * 0.48f, w * 0.70f),
                        Offset(w * 0.48f, w * 0.16f),
                        stroke.width,
                        StrokeCap.Round,
                    )
                    val flag = Path().apply {
                        moveTo(w * 0.48f, w * 0.17f)
                        quadraticBezierTo(w * 0.78f, w * 0.24f, w * 0.66f, w * 0.48f)
                    }
                    drawPath(flag, tint, style = stroke)
                }
                // 米游社：四角星
                Platform.MIHOYO -> {
                    val star = Path().apply {
                        moveTo(w * 0.50f, w * 0.08f)
                        quadraticBezierTo(w * 0.57f, w * 0.43f, w * 0.92f, w * 0.50f)
                        quadraticBezierTo(w * 0.57f, w * 0.57f, w * 0.50f, w * 0.92f)
                        quadraticBezierTo(w * 0.43f, w * 0.57f, w * 0.08f, w * 0.50f)
                        quadraticBezierTo(w * 0.43f, w * 0.43f, w * 0.50f, w * 0.08f)
                        close()
                    }
                    drawPath(star, tint, style = stroke)
                }
                // 森空岛：菱形叶片
                Platform.SKLAND -> {
                    val leaf = Path().apply {
                        moveTo(w * 0.50f, w * 0.10f)
                        quadraticBezierTo(w * 0.88f, w * 0.34f, w * 0.50f, w * 0.90f)
                        quadraticBezierTo(w * 0.12f, w * 0.34f, w * 0.50f, w * 0.10f)
                        close()
                    }
                    drawPath(leaf, tint, style = stroke)
                    drawLine(
                        tint,
                        Offset(w * 0.50f, w * 0.22f),
                        Offset(w * 0.50f, w * 0.76f),
                        stroke.width,
                        StrokeCap.Round,
                    )
                }
                // 库街区：两层水波
                Platform.KURO -> {
                    val wave = Path().apply {
                        moveTo(w * 0.10f, w * 0.48f)
                        quadraticBezierTo(w * 0.30f, w * 0.26f, w * 0.50f, w * 0.48f)
                        quadraticBezierTo(w * 0.70f, w * 0.70f, w * 0.90f, w * 0.48f)
                    }
                    drawPath(wave, tint, style = stroke)
                    val wave2 = Path().apply {
                        moveTo(w * 0.10f, w * 0.68f)
                        quadraticBezierTo(w * 0.30f, w * 0.46f, w * 0.50f, w * 0.68f)
                        quadraticBezierTo(w * 0.70f, w * 0.90f, w * 0.90f, w * 0.68f)
                    }
                    drawPath(wave2, tint, style = stroke)
                }
                // 杉果：一颗松果
                Platform.SONKWO -> {
                    val cone = Path().apply {
                        moveTo(w * 0.50f, w * 0.08f)
                        quadraticBezierTo(w * 0.84f, w * 0.34f, w * 0.70f, w * 0.72f)
                        quadraticBezierTo(w * 0.62f, w * 0.90f, w * 0.50f, w * 0.94f)
                        quadraticBezierTo(w * 0.38f, w * 0.90f, w * 0.30f, w * 0.72f)
                        quadraticBezierTo(w * 0.16f, w * 0.34f, w * 0.50f, w * 0.08f)
                        close()
                    }
                    drawPath(cone, tint, style = stroke)
                    drawLine(
                        tint,
                        Offset(w * 0.50f, w * 0.18f),
                        Offset(w * 0.50f, w * 0.86f),
                        stroke.width,
                        StrokeCap.Round,
                    )
                    listOf(0.34f, 0.54f).forEach { y ->
                        drawLine(
                            tint,
                            Offset(w * 0.30f, w * y),
                            Offset(w * 0.50f, w * (y + 0.12f)),
                            stroke.width,
                            StrokeCap.Round,
                        )
                        drawLine(
                            tint,
                            Offset(w * 0.70f, w * y),
                            Offset(w * 0.50f, w * (y + 0.12f)),
                            stroke.width,
                            StrokeCap.Round,
                        )
                    }
                }
                // 微博：一只眼睛，呼应它家 logo 的轮廓
                Platform.WEIBO -> {
                    val eye = Path().apply {
                        moveTo(w * 0.08f, w * 0.50f)
                        quadraticBezierTo(w * 0.28f, w * 0.20f, w * 0.50f, w * 0.20f)
                        quadraticBezierTo(w * 0.72f, w * 0.20f, w * 0.92f, w * 0.50f)
                        quadraticBezierTo(w * 0.72f, w * 0.80f, w * 0.50f, w * 0.80f)
                        quadraticBezierTo(w * 0.28f, w * 0.80f, w * 0.08f, w * 0.50f)
                        close()
                    }
                    drawPath(eye, tint, style = stroke)
                    drawCircle(
                        color = tint,
                        radius = w * 0.13f,
                        center = Offset(w * 0.50f, w * 0.50f),
                        style = stroke,
                    )
                }
            }
        }
    }
}

/** 平台自己的识别色。小黑盒用强调色，另外两个用能分清又不刺眼的颜色。 */
@Composable
internal fun Platform.tint(): Color = when (this) {
    Platform.HEYBOX -> Ink.accent
    Platform.BILIBILI -> Color(0xFFD98A9B)
    Platform.TIEBA -> Color(0xFF7FA8C9)
    Platform.NETEASE -> Color(0xFFCC7A70)
    Platform.MIHOYO -> Color(0xFFC9A15A)
    Platform.SKLAND -> Color(0xFF7FA88A)
    Platform.KURO -> Color(0xFF6E93B8)
    Platform.SONKWO -> Color(0xFFD08A4E)
    Platform.WEIBO -> Color(0xFFD46F6F)
}

@Composable
internal fun MarkCheck() {
    // Ink 的颜色是 @Composable getter，Canvas 的画布里拿不到，先取出来再画
    val color = Ink.success
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(CircleShape)
            .background(color.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(9.dp)) {
            val path = Path().apply {
                moveTo(size.width * 0.15f, size.height * 0.56f)
                lineTo(size.width * 0.38f, size.height * 0.8f)
                lineTo(size.width * 0.85f, size.height * 0.24f)
            }
            drawPath(
                path,
                color = color,
                style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}

@Composable
internal fun MarkClock() {
    val color = Ink.muted
    Canvas(Modifier.size(18.dp)) {
        val stroke = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        drawCircle(color, radius = w * 0.42f, center = Offset(w / 2, w / 2), style = stroke)
        drawLine(color, Offset(w / 2, w * 0.30f), Offset(w / 2, w * 0.52f), stroke.width, StrokeCap.Round)
        drawLine(color, Offset(w / 2, w * 0.52f), Offset(w * 0.66f, w * 0.60f), stroke.width, StrokeCap.Round)
    }
}

@Composable
internal fun MarkAlert() {
    val color = Ink.error
    Canvas(Modifier.size(18.dp)) {
        val stroke = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round)
        val w = size.width
        drawCircle(color, radius = w * 0.42f, center = Offset(w / 2, w / 2), style = stroke)
        drawLine(color, Offset(w / 2, w * 0.30f), Offset(w / 2, w * 0.55f), 1.8.dp.toPx(), StrokeCap.Round)
        drawCircle(color, radius = w * 0.05f, center = Offset(w / 2, w * 0.70f))
    }
}

@Composable
internal fun MarkSpinner() {
    val color = Ink.accent
    // 静态的弧线看不出「在跑」，让它转起来
    val transition = rememberInfiniteTransition(label = "spinner")
    val angle = transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 900, easing = LinearEasing)),
        label = "spinnerAngle",
    )
    // 角度在绘制期读：以前在组合期读，每一帧都要重组一次这个小件，
    // 连着整张账号卡一起重组。绘制期读只作废绘制，不重组。
    val strokeWidth = with(LocalDensity.current) { 1.7.dp.toPx() }
    val stroke = remember(color, strokeWidth) { Stroke(width = strokeWidth, cap = StrokeCap.Round) }
    Canvas(
        Modifier.size(18.dp).graphicsLayer {
            rotationZ = angle.value
        },
    ) {
        val w = size.width
        drawArc(
            color = color,
            startAngle = 0f,
            sweepAngle = 250f,
            useCenter = false,
            topLeft = Offset(w * 0.08f, w * 0.08f),
            size = Size(w * 0.84f, w * 0.84f),
            style = stroke,
        )
    }
}

/** 小按钮：账号卡上的「重登 / 继续」。 */
@Composable
internal fun SmallAction(text: String, color: Color, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(color.copy(alpha = 0.12f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

/** 看板顶部的总进度：一串等宽数字 + 一条分段条。 */
@Composable
internal fun ProgressHeader(
    done: Int,
    total: Int,
    nextText: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    /** 每个账号一格的状态条：放在卡片里，和上面的数字是一件事。 */
    segments: List<AccountState> = emptyList(),
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(24.dp, raised = false)
            .padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    "$done",
                    style = NumberStyle,
                    color = Ink.ink,
                    fontSize = 34.sp,
                )
                Text(
                    " / $total",
                    style = NumberSmall,
                    color = Ink.muted,
                    fontSize = 18.sp,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("已完成", style = NumberTiny, color = Ink.muted, fontSize = 11.sp)
                Spacer(Modifier.height(2.dp))
                Text(nextText, style = NumberTiny, color = Ink.muted, fontSize = 11.sp)
            }
            if (actionLabel != null && onAction != null) {
                Text(
                    actionLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.onInk,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Ink.ink)
                        .clickable(onClick = onAction)
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                )
            }
        }
        // 分段条放进卡片里：它和上面的数字讲的是同一件事，
        // 放在卡片外面会像一条游离的装饰条
        if (segments.isNotEmpty()) {
            SegmentedBar(segments)
        }
    }
}

/** 看板里的分段条：每个账号一段，颜色跟着状态走。 */
@Composable
internal fun SegmentedBar(states: List<AccountState>) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        states.forEach { kind ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(segmentColor(kind)),
            )
        }
    }
}

@Composable
private fun segmentColor(kind: AccountState): Color = when (kind) {
    AccountState.DONE -> Ink.success
    AccountState.RUNNING -> Ink.accent
    AccountState.EXPIRED, AccountState.FAILED -> Ink.error
    AccountState.PAUSED -> Ink.muted.copy(alpha = 0.4f)
    AccountState.PENDING, AccountState.NONE -> Ink.line
}
