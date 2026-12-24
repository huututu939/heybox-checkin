package com.heybox.checkin.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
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
import androidx.compose.foundation.border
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
import kotlin.math.roundToInt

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
    /** 有账号在跑（包括别人）：其余卡要退后，让正在跑的那张凸显出来。 */
    runningAny: Boolean = false,
    /** 被长按拿起来正在拖：描一圈强调色，说明「这张现在听你的」。 */
    dragRing: Boolean = false,
    /** 进场编排：整页打开时错开落下；null 表示不参与编排。 */
    stage: Animatable<Float, AnimationVector1D>? = null,
    /** 编排里的次序：越靠后越晚落下。 */
    enterIndex: Int = 0,
    /** 刚签完的那一刻：外层靠它把卡片留住 1 秒多，收窄动画播完再收进摘要。 */
    onJustDone: () -> Unit = {},
) {
    val running = state.kind == AccountState.RUNNING
    val done = state.kind == AccountState.DONE
    val accent = Ink.accent
    val success = Ink.success
    val canvasTone = Ink.canvas
    val scale = rememberMotionScale()
    val haptic = LocalHapticFeedback.current
    // 正在跑的那张卡：底部有一条一直在走的亮线
    val flow = rememberShimmerOffset(running, scale)

    // 「正在跑」的姿态：抬起来一点；其余卡退后，一列卡里有一张离你更近
    val lifted = remember { Animatable(0f) }
    LaunchedEffect(running) {
        lifted.animateTo(
            if (running && scale > 0f) 1f else 0f,
            tween(Motion.scaledMs(420, scale), easing = Motion.EaseOut),
        )
    }
    val recede = animateFloatAsState(
        if (runningAny && !running && !done && scale > 0f) 1f else 0f,
        tween(Motion.scaledMs(420, scale), easing = Motion.EaseOut),
        label = "cardRecede",
    )

    // 完成的时间线：一条 0→1，姿态在 graphicsLayer 里按关键帧取。
    // 不拆成几个 Animatable 串行——那样每段都要单独收尾，改一处就得重排后面。
    val timeline = remember { Animatable(0f) }
    // 刚完成那一下：对勾要「画」出来
    var justDone by remember { mutableStateOf(false) }
    var lastKind by remember { mutableStateOf(state.kind) }
    val currentOnJustDone by rememberUpdatedState(onJustDone)
    LaunchedEffect(state.kind) {
        val was = lastKind
        lastKind = state.kind
        if (state.kind != AccountState.DONE || was == AccountState.DONE) {
            // 回到没完成（跨天重置）：时间线归位，姿态交还「浮起」
            if (state.kind != AccountState.DONE) timeline.snapTo(0f)
            justDone = false
            return@LaunchedEffect
        }
        justDone = true
        // 外层要靠这个把卡片留在原位一会儿，收窄动画播完再挪走
        currentOnJustDone()
        // 手比眼睛快：震动先到
        launch {
            delay(Motion.scaledMs(60, scale).toLong())
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        if (scale <= 0f) {
            // 系统关了动画：直接到终态
            timeline.snapTo(1f)
            return@LaunchedEffect
        }
        // 从「正在跑」的姿态起步：同一帧接管，视觉上不跳
        timeline.snapTo(0f)
        timeline.animateTo(1f, tween(CompleteMs, easing = LinearEasing))
    }

    // 完成后收矮：已完成的账号不该和待执行的占一样大的地方。
    // 收矮比顶起晚 160ms，让「顶起 → 落下」先走完。
    val collapseMs = Motion.scaledMs(440, scale)
    val collapseDelay = Motion.scaledMs(160, scale)
    val collapseSpec: FiniteAnimationSpec<Dp> =
        tween(collapseMs, delayMillis = collapseDelay, easing = Motion.Ease)
    val minHeight by animateDpAsState(if (done) 48.dp else 76.dp, collapseSpec, label = "cardHeight")
    val verticalPad by animateDpAsState(if (done) 7.dp else 13.dp, collapseSpec, label = "cardPad")
    val subGap by animateDpAsState(if (done) 1.dp else 4.dp, collapseSpec, label = "cardGap")
    val nameSize by animateFloatAsState(
        if (done) 13.5f else 15f,
        tween(collapseMs, delayMillis = collapseDelay, easing = Motion.Ease),
        label = "cardNameSize",
    )
    val subSize by animateFloatAsState(
        if (done) 11f else 13f,
        tween(collapseMs, delayMillis = collapseDelay, easing = Motion.Ease),
        label = "cardSubSize",
    )
    val iconSize by animateFloatAsState(
        if (done) 26f else 38f,
        tween(collapseMs, delayMillis = collapseDelay, easing = Motion.Ease),
        label = "cardIconSize",
    )
    // 归档竖线：比收矮再晚一点长出来
    val barGrow = animateFloatAsState(
        if (done) 1f else 0f,
        tween(
            Motion.scaledMs(340, scale),
            delayMillis = Motion.scaledMs(260, scale),
            easing = Motion.Ease,
        ),
        label = "cardDoneBar",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .graphicsLayer {
                // 进场编排：从下方落下来，落地压一下再弹回
                var enterAlpha = 1f
                var enterShift = 0f
                var enterScaleX = 1f
                var enterScaleY = 1f
                val st = stage
                if (st != null) {
                    val p = stageAt(
                        st.value,
                        EnterTimeline.CardStartMs.toFloat(),
                        enterIndex,
                        EnterTimeline.CardStepMs.toFloat(),
                        DropMs.toFloat(),
                    )
                    val frame = dropFrameAt(p)
                    // 落到一半就该完全显形，别等落地才亮出来
                    enterAlpha = (p / 0.42f).coerceAtMost(1f)
                    enterShift = frame.lift.dp.toPx()
                    enterScaleX = frame.scaleX
                    enterScaleY = frame.scaleY
                }
                // 完成时间线一旦接管，姿态就只认它——两套叠加会打架
                val t = timeline.value
                val rec = recede.value
                if (t > 0f) {
                    val frame = cardFrameAt(t)
                    translationY = enterShift + frame.lift.dp.toPx()
                    scaleX = frame.scaleX
                    scaleY = frame.scaleY
                } else {
                    val l = lifted.value
                    val shrink = 1f - 0.035f * rec
                    translationY = enterShift - 7.dp.toPx() * l
                    scaleX = enterScaleX * (1f + 0.045f * l) * shrink
                    scaleY = enterScaleY * (1f + 0.045f * l) * shrink
                }
                alpha = enterAlpha * (1f - 0.28f * rec)
            }
            .glass(24.dp, raised = false)
            .then(
                if (dragRing) {
                    Modifier.border(1.5.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(24.dp))
                } else {
                    Modifier
                },
            )
            .drawBehind {
                // 归档竖线：左侧一条 success 色的短线，从顶端长下来
                val grow = barGrow.value
                if (grow > 0f) {
                    // 收起后整张卡退后一点：完成的不该和待执行的抢注意力
                    drawRect(canvasTone.copy(alpha = 0.42f * grow))
                    // 竖线按高度取比例：卡片收矮的过程中不会顶到圆角的弧上
                    val barW = 2.5.dp.toPx()
                    val insetY = size.height * 0.22f
                    drawRoundRect(
                        color = success.copy(alpha = 0.85f),
                        topLeft = Offset(5.dp.toPx(), insetY),
                        size = Size(barW, size.height * 0.56f * grow),
                        cornerRadius = CornerRadius(barW / 2),
                    )
                }
                if (running) {
                    // 内描边：正在跑的那张卡自己会说话
                    drawRoundRect(
                        color = accent.copy(alpha = 0.45f),
                        topLeft = Offset(1.2.dp.toPx(), 1.2.dp.toPx()),
                        size = Size(size.width - 2.4.dp.toPx(), size.height - 2.4.dp.toPx()),
                        cornerRadius = CornerRadius(22.8.dp.toPx()),
                        style = Stroke(width = 1.dp.toPx()),
                    )
                    // 底部流动线
                    val f = flow?.value
                    if (f != null) {
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(Color.Transparent, accent, Color.Transparent),
                                startX = (f - 1f) * size.width,
                                endX = (f + 1f) * size.width,
                            ),
                            topLeft = Offset(15.dp.toPx(), size.height - 2.dp.toPx()),
                            size = Size(size.width - 30.dp.toPx(), 2.dp.toPx()),
                        )
                    }
                }
                // 完成时光点从对勾那儿散开。等卡片顶到最高才开始，收矮前散完。
                val sp = sparkProgressAt(timeline.value)
                if (sp > 0f && sp < 1f) {
                    val cx = size.width - 40.dp.toPx()
                    val cy = size.height / 2f
                    SparkOffsets.forEach { (dx, dy) ->
                        drawCircle(
                            color = success.copy(alpha = (1f - sp) * 0.9f),
                            radius = 2.5.dp.toPx() * (1f - 0.75f * sp),
                            center = Offset(cx + dx.dp.toPx() * sp, cy + dy.dp.toPx() * sp),
                        )
                    }
                }
            }
            .clickable(onClick = onClick, role = Role.Button)
            // 整张卡是一个语义节点：屏幕阅读器读出账号名 + 状态，而不是一堆碎片
            .semantics(mergeDescendants = true) {
                stateDescription = state.kind.semanticsLabel()
            }
            .testTag("account_card_${entry.ref.id}")
            .padding(horizontal = 15.dp, vertical = verticalPad),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlatformIcon(platform = entry.platform, iconSize = iconSize.roundToInt())
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    entry.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = Ink.ink,
                    fontSize = nameSize.sp,
                    lineHeight = (nameSize * 1.4f).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    entry.platform.label,
                    style = NumberTiny,
                    color = Ink.muted,
                    fontSize = (subSize * 0.85f).sp,
                )
            }
            if (state.subtitle.isNotBlank()) {
                Spacer(Modifier.height(subGap))
                Text(
                    state.subtitle,
                    style = NumberSmall,
                    color = Ink.muted,
                    fontSize = subSize.sp,
                    lineHeight = (subSize * 1.5f).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        StatusMark(
            state = state,
            justDone = justDone,
            onRelogin = onRelogin,
            onResume = onResume,
            onOpen = onClick,
        )
    }
}

/** 账号卡右侧那块：结果、时刻，或者「重登 / 继续」按钮。 */
@Composable
internal fun StatusMark(
    state: AccountCardState,
    justDone: Boolean,
    onRelogin: () -> Unit,
    onResume: () -> Unit,
    onOpen: () -> Unit,
) {
    when (state.kind) {
        AccountState.DONE -> Row(verticalAlignment = Alignment.CenterVertically) {
            MarkCheck(play = justDone)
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
        AccountState.FAILED -> SmallAction("去修复", Ink.error, onOpen)
        AccountState.NONE -> SmallAction("登录", Ink.accent, onRelogin)
    }
}

/** 账号卡的状态：用来决定右侧画什么、下面那行写什么。 */
internal enum class AccountState { DONE, RUNNING, PENDING, EXPIRED, PAUSED, FAILED, NONE }

/** 状态念给人听的样子：屏幕阅读器只认文字，不认图标。 */
internal fun AccountState.semanticsLabel(): String = when (this) {
    AccountState.DONE -> "已完成"
    AccountState.RUNNING -> "执行中"
    AccountState.PENDING -> "待执行"
    AccountState.EXPIRED -> "登录已过期"
    AccountState.PAUSED -> "已暂停"
    AccountState.FAILED -> "失败"
    AccountState.NONE -> "未登录"
}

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
internal fun PlatformIcon(
    platform: Platform,
    iconSize: Int = 38,
    /** 单独出现时给屏幕阅读器念一句；旁边已有文字就传 null，避免重复朗读。 */
    description: String? = null,
) {
    val tint = platform.tint()
    Box(
        modifier = Modifier
            .size(iconSize.dp)
            .clip(RoundedCornerShape((iconSize * 0.34f).dp))
            .background(tint.copy(alpha = 0.15f))
            .then(
                if (description != null) {
                    Modifier.semantics { this.contentDescription = description }
                } else {
                    Modifier
                },
            ),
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
                // 天翼云盘：一朵云
                Platform.CLOUD189 -> {
                    val cloud = Path().apply {
                        moveTo(w * 0.24f, w * 0.72f)
                        quadraticBezierTo(w * 0.04f, w * 0.72f, w * 0.06f, w * 0.56f)
                        quadraticBezierTo(w * 0.08f, w * 0.40f, w * 0.24f, w * 0.40f)
                        quadraticBezierTo(w * 0.28f, w * 0.16f, w * 0.52f, w * 0.16f)
                        quadraticBezierTo(w * 0.74f, w * 0.16f, w * 0.78f, w * 0.38f)
                        quadraticBezierTo(w * 0.96f, w * 0.40f, w * 0.94f, w * 0.56f)
                        quadraticBezierTo(w * 0.92f, w * 0.72f, w * 0.78f, w * 0.72f)
                        close()
                    }
                    drawPath(cloud, tint, style = stroke)
                }
                // 什么值得买：一张价签，扣眼在左上
                Platform.SMZDM -> {
                    val tag = Path().apply {
                        moveTo(w * 0.18f, w * 0.12f)
                        lineTo(w * 0.72f, w * 0.12f)
                        lineTo(w * 0.92f, w * 0.50f)
                        lineTo(w * 0.72f, w * 0.88f)
                        lineTo(w * 0.18f, w * 0.88f)
                        close()
                    }
                    drawPath(tag, tint, style = stroke)
                    drawCircle(
                        color = tint,
                        radius = w * 0.055f,
                        center = Offset(w * 0.32f, w * 0.30f),
                    )
                    drawLine(
                        tint,
                        Offset(w * 0.44f, w * 0.36f),
                        Offset(w * 0.68f, w * 0.64f),
                        stroke.width,
                        StrokeCap.Round,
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
    Platform.CLOUD189 -> Color(0xFF5C9FD6)
    Platform.SMZDM -> Color(0xFFC96F5E)
}

/**
 * 对勾。
 *
 * 刚签完的那一下是「画」出来的，不是凭空出现：两段线段按比例推进。
 * 这里不用 `PathMeasure` —— 对勾就是两笔直线，分开推进比裁路径简单也更稳。
 */
@Composable
internal fun MarkCheck(play: Boolean = false) {
    // Ink 的颜色是 @Composable getter，Canvas 的画布里拿不到，先取出来再画
    val color = Ink.success
    val scale = rememberMotionScale()
    val draw = remember { Animatable(if (play) 0f else 1f) }
    LaunchedEffect(play) {
        if (!play) {
            draw.snapTo(1f)
            return@LaunchedEffect
        }
        draw.snapTo(0f)
        draw.animateTo(
            1f,
            tween(
                Motion.scaledMs(420, scale),
                delayMillis = Motion.scaledMs(100, scale),
                easing = Motion.Ease,
            ),
        )
    }
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(CircleShape)
            .background(color.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(9.dp)) {
            val p = draw.value
            if (p <= 0f) return@Canvas
            val w = size.width
            val h = size.height
            // 先短的一撇（42%），再长的一捺
            val first = (p / 0.42f).coerceIn(0f, 1f)
            val second = ((p - 0.42f) / 0.58f).coerceIn(0f, 1f)
            val a = Offset(w * 0.15f, h * 0.56f)
            val b = Offset(w * 0.38f, h * 0.8f)
            val c = Offset(w * 0.85f, h * 0.24f)
            val stroke = 1.6.dp.toPx()
            if (first > 0f) {
                drawLine(color, a, a + (b - a) * first, stroke, StrokeCap.Round)
            }
            if (second > 0f) {
                drawLine(color, b, b + (c - b) * second, stroke, StrokeCap.Round)
            }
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
            // 触控目标至少 48dp：字只有 12sp，按钮本身也得够大才按得准
            .minimumInteractiveComponentSize()
            .clickable(onClick = onClick, role = Role.Button)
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
 * 执行的时候它还要回答一个问题：**现在轮到谁**——顶部显示正在执行的「平台 · 账号」，
 * 具体跑到哪一步由那张跑着的卡片自己显示；按钮也从一个词变成一个转着的环。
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
    /** 进场编排：整张卡落下来。 */
    stage: Animatable<Float, AnimationVector1D>? = null,
) {
    val scale = rememberMotionScale()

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

    // 收尾：数字从墨色变绿，斜杠退到后面去——「今天做完了」不该只是多一个勾
    val success = Ink.success
    val inkColor = Ink.ink
    val numColor by animateColorAsState(
        if (allDone) success else inkColor,
        tween(Motion.scaledMs(500, scale), easing = Motion.Ease),
        label = "numColor",
    )
    val slashAlpha by animateFloatAsState(
        if (allDone) 0.45f else 1f,
        tween(Motion.scaledMs(500, scale), easing = Motion.Ease),
        label = "slashAlpha",
    )

    // 起手：点「执行」的那一刻，一圈光从按钮那儿扩散出去
    val accent = Ink.accent
    var lastRunning by remember { mutableStateOf(running) }
    val ripple = remember { Animatable(1f) }
    LaunchedEffect(running) {
        val was = lastRunning
        lastRunning = running
        if (!running || was || scale <= 0f) return@LaunchedEffect
        ripple.snapTo(0f)
        ripple.animateTo(1f, tween(Motion.scaledMs(780, scale), easing = Motion.EaseOut))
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
                val st = stage
                if (st != null) {
                    // 整张卡从上方落下来，跟标题一起到
                    val p = stageAt(st.value, 0f, 0, 0f, EnterTimeline.TitleMs.toFloat())
                    alpha = p
                    translationY = (1f - p) * -18.dp.toPx()
                }
            }
            .glass(24.dp, raised = false)
            // 屏幕阅读器要知道进度到哪了：分段条是画出来的，读不出来
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = done.toFloat(),
                    range = 0f..total.toFloat().coerceAtLeast(1f),
                )
            }
            .drawBehind {
                // 起手：一圈光从按钮那儿扩散出去，扫过整张卡
                val rp = ripple.value
                if (rp > 0f && rp < 1f) {
                    val center = Offset(size.width - 60.dp.toPx(), 35.dp.toPx())
                    val radius = size.maxDimension * 0.95f * rp
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                accent.copy(alpha = 0.20f * (1f - rp)),
                                accent.copy(alpha = 0.05f * (1f - rp)),
                                Color.Transparent,
                            ),
                            center = center,
                            radius = radius,
                        ),
                        radius = radius,
                        center = center,
                    )
                }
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
            LiveRow(label = runningLabel, scale = scale)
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
                    // 数字自己数上去：进场时从 0 数到位，之后跟着完成数变
                    RollingNumber(
                        value = done,
                        delayMs = EnterTimeline.NumberStartMs,
                        durationMs = EnterTimeline.NumberMs,
                        style = NumberStyle,
                        color = numColor,
                        fontSize = 34.sp,
                    )
                }
                Text(
                    " / $total",
                    style = NumberSmall,
                    color = Ink.muted,
                    fontSize = 18.sp,
                    modifier = Modifier.graphicsLayer {
                        val st = stage
                        val p = st?.let {
                            stageAt(
                                it.value,
                                EnterTimeline.NumberStartMs.toFloat(),
                                0,
                                0f,
                                EnterTimeline.NumberMs.toFloat(),
                            )
                        } ?: 1f
                        alpha = slashAlpha * p
                    },
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .graphicsLayer {
                        // 数字数上去的同时，这两行跟着亮起来
                        val st = stage
                        val p = st?.let {
                            stageAt(
                                it.value,
                                EnterTimeline.NumberStartMs.toFloat(),
                                0,
                                0f,
                                EnterTimeline.NumberMs.toFloat(),
                            )
                        } ?: 1f
                        alpha = p
                        translationY = (1f - p) * 6.dp.toPx()
                    },
            ) {
                Text("已完成", style = NumberTiny, color = Ink.muted, fontSize = 11.sp)
                if (nextText.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(nextText, style = NumberTiny, color = Ink.muted, fontSize = 11.sp)
                }
            }
            if (running) {
                // 执行中：按钮变成进度环，一眼看出跑到哪了
                Box(
                    modifier = Modifier.graphicsLayer {
                        val st = stage
                        val p = st?.let {
                            stageAt(
                                it.value,
                                EnterTimeline.ButtonStartMs.toFloat(),
                                0,
                                0f,
                                EnterTimeline.ButtonMs.toFloat(),
                            )
                        } ?: 1f
                        val frame = dropFrameAt(p, distance = 10f)
                        alpha = p
                        translationY = frame.lift.dp.toPx()
                        scaleX = frame.scaleX
                        scaleY = frame.scaleY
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
                            // 按钮落下 → 压扁 → 弹回，不再是孤零零一个淡入
                            val st = stage
                            val p = st?.let {
                                stageAt(
                                    it.value,
                                    EnterTimeline.ButtonStartMs.toFloat(),
                                    0,
                                    0f,
                                    EnterTimeline.ButtonMs.toFloat(),
                                )
                            } ?: 1f
                            val frame = dropFrameAt(p, distance = 10f)
                            alpha = p
                            translationY = frame.lift.dp.toPx()
                            scaleX = frame.scaleX
                            scaleY = frame.scaleY
                        }
                        .clickable { onAction() }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                )
            }
        }
        // 分段条放进卡片里：它和上面的数字讲的是同一件事，
        // 放在卡片外面会像一条游离的装饰条
        if (segments.isNotEmpty()) {
            SegmentedBar(
                segments,
                allDone = allDone,
                scale = scale,
                enterDelayMs = EnterTimeline.SegmentStartMs,
            )
        }
    }
}

/**
 * 执行现场：正在跑谁。
 *
 * 执行的时候用户最缺的就是「现在轮到谁」——顶上摆一行，
 * 跑到哪一步交给下面那张正在跑的卡片。
 */
@Composable
private fun LiveRow(label: String?, scale: Float) {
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
                modifier = Modifier.weight(1f),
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
    /** 进场时整条等多久才开始一格一格填。 */
    enterDelayMs: Int = 0,
) {
    // 全部完成的那一下：整条闪一下光，并且整体呼吸一次
    val flash = remember { Animatable(0f) }
    val breathe = remember { Animatable(1f) }
    LaunchedEffect(allDone) {
        if (!allDone) return@LaunchedEffect
        val dur = Motion.scaledMs(700, scale)
        flash.snapTo(0f)
        breathe.snapTo(1f)
        // 闪光要「闪一下就回去」：停在 1 的话那层白会一直盖着，格子看起来永远发浅
        launch {
            flash.animateTo(
                0f,
                keyframes {
                    durationMillis = dur
                    1f at (dur / 2)
                    0f at dur
                },
            )
        }
        breathe.animateTo(
            1f,
            keyframes {
                durationMillis = dur
                1.55f at (dur * 0.38f).toInt()
                1f at dur
            },
        )
    }
    // 进场时每格错开多少：账号一多要收一收，22 格按 70ms 排开能排到一秒半以后
    val enterStepMs = (240 / states.size.coerceAtLeast(1)).coerceIn(12, 40)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { scaleY = breathe.value }
            .padding(top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        states.forEachIndexed { index, kind ->
            SegmentCell(
                kind = kind,
                index = index,
                flash = flash,
                scale = scale,
                enterDelayMs = enterDelayMs + index * enterStepMs,
            )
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
    /** 进场时这一格等多久才填。跑起来之后填的不用等。 */
    enterDelayMs: Int,
) {
    val filled = kind == AccountState.DONE || kind == AccountState.RUNNING
    val fill = remember { Animatable(0f) }
    // 第一次填是「进场」：整条要等编排走到进度层再开始。
    // 后面填的是「跑完了」：照旧错开落，一格一格来，像事情真的一件件做完。
    var entering by remember { mutableStateOf(true) }
    LaunchedEffect(filled) {
        val wait = if (entering) {
            entering = false
            enterDelayMs.toLong()
        } else {
            index * 70L
        }
        delay(wait)
        fill.animateTo(if (filled) 1f else 0f, tween(Motion.scaledMs(380, scale), easing = Motion.Ease))
    }
    // 完成那一下：这一格纵向弹起来再收住。
    // 和账号卡各自监听同一个 kind，同一次重组里触发——不用事件冒泡就是同帧的。
    val pop = remember { Animatable(1f) }
    var lastKind by remember { mutableStateOf(kind) }
    LaunchedEffect(kind) {
        val was = lastKind
        lastKind = kind
        if (kind != AccountState.DONE || was == AccountState.DONE || scale <= 0f) {
            return@LaunchedEffect
        }
        val popMs = Motion.scaledMs(500, scale)
        pop.snapTo(1f)
        pop.animateTo(
            1f,
            keyframes {
                durationMillis = popMs
                2.2f at Motion.scaledMs(140, scale)
                0.92f at Motion.scaledMs(275, scale)
                1.06f at Motion.scaledMs(375, scale)
                1f at popMs
            },
        )
    }
    val color = segmentColor(kind)
    val shimmer = rememberShimmerOffset(kind == AccountState.RUNNING, scale)
    Box(
        modifier = Modifier
            .weight(1f)
            .height(7.dp)
            .graphicsLayer { scaleY = pop.value }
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
