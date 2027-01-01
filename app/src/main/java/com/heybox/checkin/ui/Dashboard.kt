package com.heybox.checkin.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.Platform
import com.heybox.checkin.ui.theme.AppRadius
import com.heybox.checkin.ui.theme.AppType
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
    /** 进场编排里的次序：越靠后越晚落下。 */
    enterIndex: Int = 0,
    /** 刚签完的那一刻：外层靠它把卡片留住 1 秒多，收窄动画播完再收进摘要。 */
    onJustDone: () -> Unit = {},
    /** 这一行是列表卡的第一行 / 最后一行：决定 26 圆角与 rim 画在哪。 */
    first: Boolean = true,
    last: Boolean = false,
) {
    val running = state.kind == AccountState.RUNNING
    val done = state.kind == AccountState.DONE
    val accent = Ink.accentText
    val canvasTone = Ink.canvas
    val separator = Ink.hairline
    val shape = insetRowShape(first, last)
    val scale = rememberMotionScale()
    val haptic = LocalHapticFeedback.current
    val pressSource = remember { MutableInteractionSource() }
    // 进场：从下方落位；闸门决定这一张要不要播、延迟多久
    val enter = rememberEnter(
        key = "card_${entry.ref.id}",
        startMs = TodayMotion.CardStartMs,
        stepMs = TodayMotion.CardStepMs,
        index = enterIndex,
    )

    // 「正在跑」的姿态：抬起来一点；其余卡退后，一列卡里有一张离你更近
    val lifted = remember { Animatable(0f) }
    LaunchedEffect(running) {
        lifted.animateTo(
            if (running) 1f else 0f,
            MotionToken.Control.spec(scale),
        )
    }
    val recede by animateFloatAsState(
        if (runningAny && !running && !done) 1f else 0f,
        MotionToken.Control.spec(scale),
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
        timeline.animateTo(1f, tween(Motion.scaledMs(CompleteMs, scale), easing = LinearEasing))
    }

    // 完成后收矮：已完成的账号不该和待执行的占一样大的地方。
    // 收矮比顶起晚 160ms，让「顶起 → 落下」先走完。
    // 一条进度映射所有尺寸（高度、内边距、字号、图标），落地压一下自然由 Control 的回弹给出。
    val collapse = remember { Animatable(if (done) 1f else 0f) }
    LaunchedEffect(done) {
        if (done && scale > 0f) delay(Motion.scaledMs(160, scale).toLong())
        collapse.animateTo(if (done) 1f else 0f, MotionToken.Control.spec(scale))
    }
    val c = collapse.value
    val minHeight = (66f + (54f - 66f) * c).dp
    val verticalPad = (9f + (5f - 9f) * c).dp
    val subGap = (2f + (1f - 2f) * c).dp
    val nameSize = 17f + (15f - 17f) * c
    val subSize = 15f + (13f - 15f) * c
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .pressScale(pressSource, pressedScale = 0.985f)
            .graphicsLayer {
                // 进场：从下方落位、轻微缩放回弹
                val ep = enter.value
                val enterAlpha = (ep * 2.2f).coerceIn(0f, 1f)
                val enterShift = (1f - ep) * TodayMotion.CardDistanceDp.dp.toPx()
                val enterScale = 1f - (1f - ep) * (1f - 0.96f)
                // 完成时间线一旦接管，姿态就只认它——两套叠加会打架
                val t = timeline.value
                val rec = recede
                if (t > 0f) {
                    val frame = cardFrameAt(t)
                    translationY = enterShift + frame.lift.dp.toPx()
                    scaleX = frame.scaleX
                    scaleY = frame.scaleY
                } else {
                    val l = lifted.value
                    val shrink = 1f - 0.035f * rec
                    translationY = enterShift - 7.dp.toPx() * l
                    scaleX = enterScale * (1f + 0.045f * l) * shrink
                    scaleY = enterScale * (1f + 0.045f * l) * shrink
                }
                alpha = enterAlpha * (1f - 0.28f * rec)
            }
            .glassListRow(first = first, last = last)
            .then(
                if (dragRing) {
                    Modifier.border(1.5.dp, accent.copy(alpha = 0.55f), shape)
                } else {
                    Modifier
                },
            )
            .drawBehind {
                if (!first) {
                    val inset = 60.dp.toPx()
                    drawRect(
                        color = separator,
                        topLeft = Offset(inset, 0f),
                        size = Size((size.width - inset).coerceAtLeast(0f), 1.dp.toPx()),
                    )
                }
                // 完成时光点从对勾那儿散开（琥珀色，守住单色预算）。等卡片顶到最高才开始，收矮前散完。
                val sp = sparkProgressAt(timeline.value)
                if (sp > 0f && sp < 1f) {
                    val cx = size.width - 40.dp.toPx()
                    val cy = size.height / 2f
                    SparkOffsets.forEach { (dx, dy) ->
                        drawCircle(
                            color = accent.copy(alpha = (1f - sp) * 0.9f),
                            radius = 2.5.dp.toPx() * (1f - 0.75f * sp),
                            center = Offset(cx + dx.dp.toPx() * sp, cy + dy.dp.toPx() * sp),
                        )
                    }
                }
            }
            .clickable(interactionSource = pressSource, onClick = onClick, role = Role.Button)
            // 整张卡是一个语义节点：屏幕阅读器读出账号名 + 状态，而不是一堆碎片
            .semantics(mergeDescendants = true) {
                stateDescription = state.kind.semanticsLabel()
            }
            .testTag("account_card_${entry.ref.id}")
            .padding(horizontal = 18.dp, vertical = verticalPad),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(30.dp), contentAlignment = Alignment.CenterStart) {
            PlatformIcon(
                platform = entry.platform,
                iconSize = 20,
                boxed = false,
                glyphColor = when {
                    running -> accent
                    done -> Ink.ink2
                    else -> Ink.ink2
                },
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    entry.label,
                    style = AppType.rowTitle.copy(
                        fontSize = nameSize.sp,
                        lineHeight = (nameSize * 1.3f).sp,
                        fontWeight = if (running) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = if (done) Ink.ink2 else Ink.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    "· ${entry.platform.label}",
                    style = AppType.rowSub.copy(
                        fontSize = subSize.sp,
                        lineHeight = (subSize * 1.3f).sp,
                    ),
                    color = Ink.ink2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    // 平台名先收窄，把空间留给账号名：大字号下不能把账号名挤成 0 宽
                    modifier = Modifier.widthIn(max = 96.dp),
                )
            }
            if (state.subtitle.isNotBlank()) {
                Spacer(Modifier.height(subGap))
                Text(
                    state.subtitle,
                    style = AppType.rowSub.copy(
                        fontSize = subSize.sp,
                        lineHeight = (subSize * 1.35f).sp,
                    ),
                    color = if (running) accent else Ink.ink2,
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
            Text(state.time, style = AppType.rowValue, color = Ink.ink2)
        }
        AccountState.RUNNING -> MarkSpinner()
        AccountState.PENDING -> Row(verticalAlignment = Alignment.CenterVertically) {
            MarkClock()
            Spacer(Modifier.width(6.dp))
            Text(state.time, style = AppType.rowValue, color = Ink.ink2)
        }
        AccountState.EXPIRED -> SmallAction("重新登录", Ink.accentText, onRelogin)
        AccountState.PAUSED -> SmallAction("继续", Ink.ink, onResume)
        AccountState.FAILED -> SmallAction("去修复", Ink.error, onOpen)
        AccountState.NONE -> SmallAction("登录", Ink.accentText, onRelogin)
    }
}

/** 账号卡的状态：用来决定右侧画什么、下面那行写什么。 */
internal enum class AccountState { DONE, RUNNING, PENDING, EXPIRED, PAUSED, FAILED, NONE }

/** 状态念给人听的样子：屏幕阅读器只认文字，不认图标。 */
internal fun AccountState.semanticsLabel(): String = when (this) {
    AccountState.DONE -> "已完成"
    AccountState.RUNNING -> "执行中"
    AccountState.PENDING -> "待签到"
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
    modifier: Modifier = Modifier,
    /** 是否带 well 底块；Native 列表行只用裸线稿，传 false。 */
    boxed: Boolean = true,
    /** 指定线稿颜色（当前行用琥珀色）；不传按默认中性色。 */
    glyphColor: Color? = null,
) {
    val tint = glyphColor ?: Ink.ink2
    Box(
        modifier = modifier
            .size(iconSize.dp)
            .then(
                if (boxed) {
                    Modifier
                        .clip(RoundedCornerShape((iconSize * 0.34f).dp))
                        .background(Ink.well)
                } else {
                    Modifier
                },
            )
            .then(
                if (description != null) {
                    Modifier.semantics { this.contentDescription = description }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size((if (boxed) iconSize * 0.55f else iconSize * 0.9f).dp)) {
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
                // 夸克：圆环加右下角一条尾巴
                Platform.QUARK -> {
                    drawCircle(
                        color = tint,
                        radius = w * 0.30f,
                        center = Offset(w * 0.45f, w * 0.45f),
                        style = stroke,
                    )
                    drawLine(
                        tint,
                        Offset(w * 0.64f, w * 0.66f),
                        Offset(w * 0.90f, w * 0.92f),
                        stroke.width,
                        StrokeCap.Round,
                    )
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
                // vivo 社区：对话气泡里一个 V
                Platform.VIVO -> {
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(w * 0.08f, w * 0.10f),
                        size = Size(w * 0.84f, w * 0.66f),
                        cornerRadius = CornerRadius(w * 0.22f),
                        style = stroke,
                    )
                    drawLine(
                        tint,
                        Offset(w * 0.28f, w * 0.74f),
                        Offset(w * 0.22f, w * 0.92f),
                        stroke.width,
                        StrokeCap.Round,
                    )
                    val v = Path().apply {
                        moveTo(w * 0.30f, w * 0.28f)
                        lineTo(w * 0.50f, w * 0.58f)
                        lineTo(w * 0.70f, w * 0.28f)
                    }
                    drawPath(v, tint, style = stroke)
                }
                // 再漫画：一本摊开的书
                Platform.ZAIMANHUA -> {
                    val left = Path().apply {
                        moveTo(w * 0.08f, w * 0.22f)
                        lineTo(w * 0.48f, w * 0.30f)
                        lineTo(w * 0.48f, w * 0.86f)
                        lineTo(w * 0.08f, w * 0.78f)
                        close()
                    }
                    val right = Path().apply {
                        moveTo(w * 0.92f, w * 0.22f)
                        lineTo(w * 0.52f, w * 0.30f)
                        lineTo(w * 0.52f, w * 0.86f)
                        lineTo(w * 0.92f, w * 0.78f)
                        close()
                    }
                    drawPath(left, tint, style = stroke)
                    drawPath(right, tint, style = stroke)
                }
                // 起点读书：一支钢笔尖
                Platform.QIDIAN -> {
                    val nib = Path().apply {
                        moveTo(w * 0.50f, w * 0.08f)
                        lineTo(w * 0.84f, w * 0.54f)
                        lineTo(w * 0.62f, w * 0.88f)
                        lineTo(w * 0.50f, w * 0.70f)
                        lineTo(w * 0.38f, w * 0.88f)
                        lineTo(w * 0.16f, w * 0.54f)
                        close()
                    }
                    drawPath(nib, tint, style = stroke)
                    drawLine(
                        tint,
                        Offset(w * 0.50f, w * 0.26f),
                        Offset(w * 0.50f, w * 0.60f),
                        stroke.width,
                        StrokeCap.Round,
                    )
                    drawCircle(tint, radius = w * 0.045f, center = Offset(w * 0.50f, w * 0.52f))
                }
                // 百度网盘：一朵云加向下的箭头（下载/网盘）
                Platform.BAIDUPAN -> {
                    val cloud = Path().apply {
                        moveTo(w * 0.24f, w * 0.64f)
                        quadraticBezierTo(w * 0.06f, w * 0.64f, w * 0.08f, w * 0.48f)
                        quadraticBezierTo(w * 0.10f, w * 0.32f, w * 0.26f, w * 0.32f)
                        quadraticBezierTo(w * 0.30f, w * 0.10f, w * 0.54f, w * 0.10f)
                        quadraticBezierTo(w * 0.76f, w * 0.10f, w * 0.80f, w * 0.32f)
                        quadraticBezierTo(w * 0.96f, w * 0.34f, w * 0.94f, w * 0.50f)
                        quadraticBezierTo(w * 0.92f, w * 0.64f, w * 0.78f, w * 0.64f)
                    }
                    drawPath(cloud, tint, style = stroke)
                    drawLine(
                        tint,
                        Offset(w * 0.50f, w * 0.44f),
                        Offset(w * 0.50f, w * 0.80f),
                        stroke.width,
                        StrokeCap.Round,
                    )
                    drawLine(
                        tint,
                        Offset(w * 0.38f, w * 0.68f),
                        Offset(w * 0.50f, w * 0.80f),
                        stroke.width,
                        StrokeCap.Round,
                    )
                    drawLine(
                        tint,
                        Offset(w * 0.62f, w * 0.68f),
                        Offset(w * 0.50f, w * 0.80f),
                        stroke.width,
                        StrokeCap.Round,
                    )
                }
                // WorkBuddy：带天线的机器人头（对齐官方 WorkBuddy 机器人形象）
                Platform.WORKBUDDY -> {
                    drawLine(
                        tint,
                        Offset(w * 0.50f, w * 0.10f),
                        Offset(w * 0.50f, w * 0.22f),
                        stroke.width,
                        StrokeCap.Round,
                    )
                    drawCircle(tint, radius = w * 0.05f, center = Offset(w * 0.50f, w * 0.09f))
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(w * 0.16f, w * 0.24f),
                        size = Size(w * 0.68f, w * 0.56f),
                        cornerRadius = CornerRadius(w * 0.20f),
                        style = stroke,
                    )
                    drawCircle(
                        color = tint,
                        radius = w * 0.055f,
                        center = Offset(w * 0.36f, w * 0.50f),
                    )
                    drawCircle(
                        color = tint,
                        radius = w * 0.055f,
                        center = Offset(w * 0.64f, w * 0.50f),
                    )
                    drawLine(
                        tint,
                        Offset(w * 0.38f, w * 0.88f),
                        Offset(w * 0.62f, w * 0.88f),
                        stroke.width,
                        StrokeCap.Round,
                    )
                }
                // OPPO商城：购物袋（袋身 + 提手）
                Platform.OPPO -> {
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(w * 0.14f, w * 0.32f),
                        size = Size(w * 0.72f, w * 0.56f),
                        cornerRadius = CornerRadius(w * 0.10f),
                        style = stroke,
                    )
                    val handle = Path().apply {
                        moveTo(w * 0.34f, w * 0.32f)
                        quadraticBezierTo(w * 0.34f, w * 0.12f, w * 0.50f, w * 0.12f)
                        quadraticBezierTo(w * 0.66f, w * 0.12f, w * 0.66f, w * 0.32f)
                    }
                    drawPath(handle, tint, style = stroke)
                    drawLine(
                        tint,
                        Offset(w * 0.38f, w * 0.46f),
                        Offset(w * 0.38f, w * 0.78f),
                        stroke.width,
                        StrokeCap.Round,
                    )
                    drawLine(
                        tint,
                        Offset(w * 0.62f, w * 0.46f),
                        Offset(w * 0.62f, w * 0.78f),
                        stroke.width,
                        StrokeCap.Round,
                    )
                }
                // 自定义配方：两条滑杆
                Platform.CUSTOM -> {
                    drawLine(tint, Offset(w * 0.12f, w * 0.34f), Offset(w * 0.88f, w * 0.34f), stroke.width, StrokeCap.Round)
                    drawLine(tint, Offset(w * 0.12f, w * 0.66f), Offset(w * 0.88f, w * 0.66f), stroke.width, StrokeCap.Round)
                    drawCircle(tint, radius = w * 0.10f, center = Offset(w * 0.36f, w * 0.34f), style = stroke)
                    drawCircle(tint, radius = w * 0.10f, center = Offset(w * 0.64f, w * 0.66f), style = stroke)
                }
            }
        }
    }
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
        if (!play || scale <= 0f) {
            draw.snapTo(1f)
            return@LaunchedEffect
        }
        draw.snapTo(0f)
        delay(Motion.scaledMs(100, scale).toLong())
        draw.animateTo(1f, MotionToken.Control.spec(scale))
    }
    Box(
        modifier = Modifier
            .size(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(12.dp)) {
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
    val color = Ink.ink2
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
    val color = Ink.accentText
    val scale = rememberMotionScale()
    // 静态的弧线看不出「在跑」，让它转起来；系统关了动画就停在原位
    val angle: State<Float>? = if (scale <= 0f) {
        null
    } else {
        val transition = rememberInfiniteTransition(label = "spinner")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                tween(durationMillis = Motion.scaledMs(900, scale).coerceAtLeast(1), easing = LinearEasing),
            ),
            label = "spinnerAngle",
        )
    }
    // 角度在绘制期读：以前在组合期读，每一帧都要重组一次这个小件，
    // 连着整张账号卡一起重组。绘制期读只作废绘制，不重组。
    val strokeWidth = with(LocalDensity.current) { 1.7.dp.toPx() }
    val stroke = remember(color, strokeWidth) { Stroke(width = strokeWidth, cap = StrokeCap.Round) }
    Canvas(
        Modifier.size(18.dp).graphicsLayer {
            rotationZ = angle?.value ?: 0f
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

/** 小按钮：账号卡上的「重登 / 继续」。文字操作，不加底色。 */
@Composable
internal fun SmallAction(text: String, color: Color, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Text(
        text,
        style = com.heybox.checkin.ui.theme.AppType.button.copy(
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
            lineHeight = 20.sp,
        ),
        color = color,
        maxLines = 1,
        modifier = Modifier
            .pressScale(source, pressedScale = 0.92f)
            .minimumInteractiveComponentSize()
            .clickable(interactionSource = source, onClick = onClick, role = Role.Button)
            .padding(horizontal = 2.dp, vertical = 8.dp),
    )
}

/**
 * 今天页的 Hero 块 + 清透玻璃进度面板（Native）。
 *
 * 背景上直接摆 eyebrow / 96 大数字 + 38 单位 / statement / note；
 * 下面一块 28 圆角 clear-glass 面板装今日进度：标题 + 百分比、8dp 进度带、
 * 三列 stamps（已完成 / 待签到 / 要处理）。主动作在下面的快捷行动行里。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProgressHeader(
    done: Int,
    total: Int,
    /** 待签到数（含正在跑）。 */
    pending: Int,
    /** 要处理数（失败 / 过期 / 未登录）。 */
    problem: Int,
    nextText: String,
    /** 正在执行：状态行换成正在跑的账号。 */
    running: Boolean = false,
    /** 正在跑的是谁：「平台 · 账号」。 */
    runningLabel: String? = null,
    /** 点「要处理」跳到问题分组。 */
    onProblemClick: (() -> Unit)? = null,
) {
    val headerEnter = rememberEnter(key = "progress", startMs = TodayMotion.ProgressStartMs)
    val gate = LocalEnterGate.current
    val numStartDelay = remember {
        gate?.consume("progress_done", TodayMotion.NumberStartMs)
    }
    val allDone = total > 0 && done >= total
    val progress = if (total > 0) done.toFloat() / total else 0f
    val ink = Ink.ink
    val ink2 = Ink.ink2
    val problemSource = remember { MutableInteractionSource() }
    val noteText = if (running) "正在执行 · ${runningLabel ?: "…"}" else nextText
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .enterReveal(headerEnter, distance = 18.dp, fromScale = 0.98f),
    ) {
        // Hero 块：直接落在氛围背景上，不套面板
        Text("今天", style = AppType.eyebrow, color = ink2)
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            OdometerNumber(
                value = done,
                style = AppType.heroNumber,
                color = ink,
                fontSize = 96.sp,
                startDelayMs = numStartDelay,
            )
            Text(
                "/ $total",
                style = AppType.heroUnit,
                color = ink2,
                modifier = Modifier.padding(start = 4.dp, bottom = 14.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            var hasBefore = false
            if (pending > 0) {
                Text("待签到 $pending", style = AppType.note, color = ink2)
                hasBefore = true
            }
            if (problem > 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (hasBefore) {
                        Text("·", style = AppType.note, color = ink2)
                        Spacer(Modifier.width(8.dp))
                    }
                    Row(
                        modifier = Modifier
                            .pressScale(problemSource, pressedScale = 0.94f, enabled = onProblemClick != null)
                            .then(
                                if (onProblemClick != null) {
                                    Modifier
                                        .clickable(
                                            interactionSource = problemSource,
                                            indication = null,
                                            role = Role.Button,
                                            onClick = onProblemClick,
                                        )
                                        .heightIn(min = 28.dp)
                                } else {
                                    Modifier
                                },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "要处理 $problem",
                            style = AppType.note.copy(fontWeight = FontWeight.SemiBold),
                            color = Ink.error,
                        )
                        if (onProblemClick != null) {
                            ChevronIcon(Modifier.size(12.dp), color = Ink.error, strokeWidth = 1.8.dp)
                        }
                    }
                }
                hasBefore = true
            }
            if (noteText.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (hasBefore) {
                        Text("·", style = AppType.note, color = ink2)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        noteText,
                        style = AppType.note,
                        color = if (running) Ink.accentText else ink2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (total > 0) {
            RibbonProgress(
                progress = progress,
                showNow = !allDone && progress > 0f,
                modifier = Modifier
                    .padding(top = 14.dp)
                    .semantics {
                        progressBarRangeInfo = ProgressBarRangeInfo(
                            current = done.toFloat(),
                            range = 0f..total.toFloat().coerceAtLeast(1f),
                        )
                    },
            )
        }
    }
}

