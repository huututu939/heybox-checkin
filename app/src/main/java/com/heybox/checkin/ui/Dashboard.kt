package com.heybox.checkin.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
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
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.requiredHeight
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.graphics.drawscope.clipRect
import kotlinx.coroutines.delay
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
 *
 * 正在跑的那张卡会自己说话：内描边亮起，底部一条亮线一直在走。
 */
@Composable
internal fun AccountCard(
    entry: AccountEntry,
    state: AccountCardState,
    onClick: () -> Unit,
    onRelogin: () -> Unit,
    onResume: () -> Unit,
    /** 进场编排：整页打开时错开上浮；null 表示不参与编排。 */
    reveal: Animatable<Float, AnimationVector1D>? = null,
    /** 编排里的次序：越靠后越晚上浮。 */
    revealIndex: Int = 0,
) {
    val running = state.kind == AccountState.RUNNING
    val accent = Ink.accent
    val scale = rememberMotionScale()
    // 正在跑的那张卡：底部有一条一直在走的亮线
    val flow = rememberShimmerOffset(running, scale)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp)
            .graphicsLayer {
                val r = reveal
                if (r != null) {
                    val step = revealIndex.coerceAtMost(7)
                    val p = ((r.value - step * 0.055f) / 0.58f).coerceIn(0f, 1f)
                    alpha = p
                    translationY = (1f - p) * 16.dp.toPx()
                }
            }
            .glass(24.dp, raised = false)
            .then(
                if (running) {
                    Modifier.drawBehind {
                        // 内描边：正在跑的那张卡自己会说话
                        drawRoundRect(
                            color = accent.copy(alpha = 0.45f),
                            topLeft = Offset(1.2.dp.toPx(), 1.2.dp.toPx()),
                            size = Size(
                                size.width - 2.4.dp.toPx(),
                                size.height - 2.4.dp.toPx(),
                            ),
                            cornerRadius = CornerRadius(22.8.dp.toPx()),
                            style = Stroke(width = 1.dp.toPx()),
                        )
                        // 底部流动线
                        val f = flow?.value ?: return@drawBehind
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    accent,
                                    Color.Transparent,
                                ),
                                startX = (f - 1f) * size.width,
                                endX = (f + 1f) * size.width,
                            ),
                            topLeft = Offset(15.dp.toPx(), size.height - 2.dp.toPx()),
                            size = Size(size.width - 30.dp.toPx(), 2.dp.toPx()),
                        )
                    }
                } else {
                    Modifier
                },
            )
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
/**
 * 看板顶部的总进度：一串等宽数字 + 一条分段条。
 *
 * 卡片不只是「显示当前状态」——它要让人**看见**今天是怎么一步步走完的：
 * 数字从 0 滚到位，进度条一格一格填上，文案与按钮依次浮现。
 *
 * 执行的时候它还要回答两个问题：**现在轮到谁**、**跑到第几步了**——
 * 所以顶部多了一行「执行现场」，按钮也从一个词变成一个转着的环。
 */
@Composable
internal fun ProgressHeader(
    done: Int,
    total: Int,
    nextText: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    /** 每个账号一格的状态条：放在卡片里，和上面的数字是一件事。 */
    segments: List<AccountState> = emptyList(),
    /** 正在执行：按钮换成转动的环，别让用户以为点了没反应。 */
    running: Boolean = false,
    /** 正在跑的是谁：「平台 · 账号」。 */
    runningLabel: String? = null,
    /** 正在跑到哪一步。 */
    runningStage: String = "",
    /** 进场编排：整张卡落下来。 */
    reveal: Animatable<Float, AnimationVector1D>? = null,
) {
    val scale = rememberMotionScale()
    // 文案与按钮依次浮现
    val textIn = remember { Animatable(0f) }
    val buttonIn = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        textIn.animateTo(
            1f,
            tween(
                Motion.scaledMs(300, scale),
                delayMillis = Motion.scaledMs(240, scale),
                easing = Motion.Ease,
            ),
        )
        buttonIn.animateTo(
            1f,
            tween(
                Motion.scaledMs(380, scale),
                delayMillis = Motion.scaledMs(420, scale),
                easing = Motion.Ease,
            ),
        )
    }

    // 全部完成的那一下：整卡扫过一道光
    val allDone = total > 0 && done >= total
    var swept by remember { mutableStateOf(allDone) }
    val sweep = remember { Animatable(1f) }
    LaunchedEffect(allDone) {
        if (!allDone) {
            // 跨天了（或者账号被删了）：下次全部完成时还要再扫一次
            swept = false
            return@LaunchedEffect
        }
        if (swept) return@LaunchedEffect
        swept = true
        sweep.snapTo(0f)
        sweep.animateTo(1f, tween(Motion.scaledMs(900, scale), easing = Motion.Ease))
    }

    // 数字底下垫一层柔光：完成得越多越亮
    val halo = Ink.success
    val haloAlpha = if (total > 0) {
        0.05f + 0.20f * (done.toFloat() / total).coerceIn(0f, 1f)
    } else {
        0.05f
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                val r = reveal
                if (r != null) {
                    alpha = r.value
                    translationY = (1f - r.value) * -18.dp.toPx()
                }
            }
            .glass(24.dp, raised = false)
            .drawBehind {
                // 完成光波：一道光从左扫到右
                val s = sweep.value
                if (s < 1f) {
                    val reach = 150.dp.toPx()
                    val x = s * (size.width + reach * 2) - reach
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color.White.copy(alpha = 0.26f),
                                Color.Transparent,
                            ),
                            startX = x - reach,
                            endX = x + reach,
                        ),
                    )
                    drawRect(Color.White.copy(alpha = (1f - s) * 0.08f))
                }
            }
            .padding(18.dp),
    ) {
        if (running) {
            LiveRow(label = runningLabel, stage = runningStage, scale = scale)
            Spacer(Modifier.height(12.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.Bottom) {
                Box(
                    modifier = Modifier
                        .width(26.dp)
                        .drawBehind {
                            // 光晕垫在数字底下：数字越大越亮
                            val r = size.width * 0.5f
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(halo.copy(alpha = haloAlpha), Color.Transparent),
                                    center = center,
                                    radius = r,
                                ),
                                radius = r,
                                center = center,
                            )
                        },
                ) {
                    // 数字变化时向上滚出、新的滚进来：不是突然换一个
                    AnimatedContent(
                        targetState = done,
                        transitionSpec = {
                            val out = slideOutVertically(tween(280, easing = Motion.Ease)) { -it / 2 } +
                                fadeOut(tween(150))
                            val incoming = slideInVertically(tween(280, easing = Motion.Ease)) { it / 2 } +
                                fadeIn(tween(200))
                            incoming togetherWith out
                        },
                        label = "doneCount",
                    ) { value ->
                        Text(
                            "$value",
                            style = NumberStyle,
                            color = Ink.ink,
                            fontSize = 34.sp,
                        )
                    }
                }
                Text(
                    " / $total",
                    style = NumberSmall,
                    color = Ink.muted,
                    fontSize = 18.sp,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .graphicsLayer {
                        alpha = textIn.value
                        translationY = (1f - textIn.value) * 6.dp.toPx()
                    },
            ) {
                Text("已完成", style = NumberTiny, color = Ink.muted, fontSize = 11.sp)
                Spacer(Modifier.height(2.dp))
                Text(nextText, style = NumberTiny, color = Ink.muted, fontSize = 11.sp)
            }
            if (running) {
                // 执行中：按钮变成进度环，一眼看出跑到哪了
                Box(
                    modifier = Modifier.graphicsLayer {
                        alpha = buttonIn.value
                        scaleX = 0.86f + 0.14f * buttonIn.value
                        scaleY = 0.86f + 0.14f * buttonIn.value
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    RunRing(
                        progress = if (total > 0) done.toFloat() / total else 0f,
                        scale = scale,
                    )
                }
            } else if (actionLabel != null && onAction != null) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.onInk,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Ink.ink)
                        .graphicsLayer {
                            alpha = buttonIn.value
                            scaleX = 0.86f + 0.14f * buttonIn.value
                            scaleY = 0.86f + 0.14f * buttonIn.value
                        }
                        .clickable { onAction() }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                )
            }
        }
        // 分段条放进卡片里：它和上面的数字讲的是同一件事，
        // 放在卡片外面会像一条游离的装饰条
        if (segments.isNotEmpty()) {
            SegmentedBar(segments, allDone = allDone, scale = scale)
        }
    }
}

/**
 * 执行现场：正在跑谁、跑到哪一步。
 *
 * 执行的时候用户最缺的就是「现在轮到谁」——顶上摆一行，
 * 不用去下面的账号卡里找。
 */
@Composable
private fun LiveRow(label: String?, stage: String, scale: Float) {
    val accent = Ink.accent
    // 小圆点一直在呼吸：不动就看不出是活的
    val pulse = rememberInfiniteTransition(label = "livePulse")
    val breathe by pulse.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(Motion.scaledMs(900, scale).coerceAtLeast(1), easing = Motion.Ease),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "liveBreathe",
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = if (scale <= 0f) 0.9f else breathe)),
        )
        Spacer(Modifier.width(7.dp))
        Text("正在执行", style = NumberTiny, color = accent, fontSize = 11.sp)
        if (!label.isNullOrBlank()) {
            Text(
                " · $label",
                style = NumberTiny,
                color = Ink.muted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        Spacer(Modifier.weight(1f))
        if (stage.isNotBlank()) {
            Text(
                stage,
                style = NumberTiny,
                color = accent.copy(alpha = 0.85f),
                fontSize = 11.sp,
                maxLines = 1,
            )
        }
    }
}

/**
 * 执行中的按钮：一个进度环。
 *
 * 文字「执行中」只说明「在跑」，环能说明「跑到哪了」。
 * 进度还不出来（刚开始）就转一小段，让人知道它是活的。
 */
@Composable
private fun RunRing(progress: Float, scale: Float) {
    val track = Ink.line
    val arc = Ink.accent
    val animated by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(Motion.scaledMs(420, scale), easing = Motion.Ease),
        label = "ringProgress",
    )
    val spin = rememberInfiniteTransition(label = "ringSpin").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(Motion.scaledMs(1200, scale).coerceAtLeast(1), easing = LinearEasing),
        ),
        label = "ringSpinAngle",
    )
    Canvas(Modifier.size(26.dp)) {
        val width = 2.6.dp.toPx()
        val stroke = Stroke(width = width, cap = StrokeCap.Round)
        val arcSize = Size(size.width - width, size.height - width)
        val topLeft = Offset(width / 2, width / 2)
        drawArc(
            color = track,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )
        if (animated <= 0.001f) {
            drawArc(
                color = arc,
                startAngle = spin.value,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = stroke,
            )
        } else {
            drawArc(
                color = arc,
                startAngle = -90f,
                sweepAngle = 360f * animated,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = stroke,
            )
        }
    }
}

/**
 * 看板里的分段条：每个账号一段，颜色跟着状态走。
 *
 * 完成的那格是「填」上去的：一格一格错开落，像事情真的一件件做完。
 */
@Composable
internal fun SegmentedBar(
    states: List<AccountState>,
    allDone: Boolean = false,
    scale: Float = 1f,
) {
    // 全部完成的那一下：整条闪一下光
    val flash = remember { Animatable(0f) }
    LaunchedEffect(allDone) {
        if (!allDone) return@LaunchedEffect
        flash.snapTo(0f)
        flash.animateTo(1f, tween(Motion.scaledMs(700, scale), easing = Motion.Ease))
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        states.forEachIndexed { index, kind ->
            SegmentCell(kind = kind, index = index, flash = flash, scale = scale)
        }
    }
}

/** 分段条里的一格：自己的填充进度与状态色。 */
@Composable
private fun RowScope.SegmentCell(
    kind: AccountState,
    index: Int,
    flash: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
    scale: Float,
) {
    val filled = kind == AccountState.DONE || kind == AccountState.RUNNING
    val fill = remember { Animatable(0f) }
    LaunchedEffect(filled) {
        // 错开落：一格一格来，像事情真的一件件做完
        delay(index * 70L)
        fill.animateTo(if (filled) 1f else 0f, tween(Motion.scaledMs(380, scale), easing = Motion.Ease))
    }
    val color = segmentColor(kind)
    val shimmer = rememberShimmerOffset(kind == AccountState.RUNNING, scale)
    Box(
        modifier = Modifier
            .weight(1f)
            .height(7.dp)
            .clip(RoundedCornerShape(3.5.dp))
            .background(Ink.line)
            .drawBehind {
                // 只画左边填到的那一段：写在 drawBehind 里只重绘，不重组
                clipRect(right = size.width * fill.value) {
                    val s = shimmer?.value
                    if (s != null) {
                        // 整格渐变洗过：一条亮带从左走到右，一直在动
                        val w = size.width
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(
                                    color.copy(alpha = 0.25f),
                                    color,
                                    color,
                                    color.copy(alpha = 0.25f),
                                ),
                                startX = (s - 1f) * w,
                                endX = (s + 1f) * w,
                            ),
                        )
                    } else {
                        drawRect(color)
                    }
                    // 全部完成时整条闪一下
                    val f = flash.value
                    if (f > 0f) drawRect(Color.White.copy(alpha = f * 0.55f))
                }
            },
    )
}

/** 正在跑的那格的亮带位置；不跑时返回 null（不闪）。 */
@Composable
private fun rememberShimmerOffset(active: Boolean, scale: Float = 1f): State<Float>? {
    if (!active) return null
    // 系统关了动画：停在中间，不洗
    if (scale <= 0f) return remember { mutableStateOf(0.5f) }
    val transition = rememberInfiniteTransition(label = "shimmer")
    return transition.animateFloat(
        initialValue = -0.5f,
        targetValue = 1.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(Motion.scaledMs(1400, scale), easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmerX",
    )
}

@Composable
private fun segmentColor(kind: AccountState): Color = when (kind) {
    AccountState.DONE -> Ink.success
    AccountState.RUNNING -> Ink.accent
    AccountState.EXPIRED, AccountState.FAILED -> Ink.error
    AccountState.PAUSED -> Ink.muted.copy(alpha = 0.4f)
    AccountState.PENDING, AccountState.NONE -> Ink.line
}
