package com.heybox.checkin.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.glass
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private val BarHeight = 62.dp
private val BarInset = 4.dp
private val FabSize = 62.dp
private val ChromeGap = 10.dp

/**
 * 底栏拖动的手感：位置用硬弹簧追手指，松手吸附到最近页签；
 * 整条底栏还会跟着手指让几个 dp。
 */
internal class DampedTabDrag(
    private val scope: CoroutineScope,
    private val tabsCount: Int,
    initialIndex: Int,
    private val tabWidthPx: () -> Float,
    private val onSettled: (Int) -> Unit,
    private val scale: Float = 1f,
) {
    private val valueSpec = Motion.springSpec<Float>(0.22f, 1f, scale)
    private val shiftSpec = Motion.springSpec<Float>(0.36f, 1f, scale)
    private val pressSpec = Motion.springSpec<Float>(0.20f, 1f, scale)

    val value = Animatable(initialIndex.toFloat(), 0.001f)
    val press = Animatable(0f, 0.001f)
    /** 整条底栏横向让位（px），松手回零。 */
    val shift = Animatable(0f)

    private var dragging = false

    val modifier: Modifier = Modifier.pointerInput(tabsCount) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            pressIn()
            dragging = true
            var pointer = down
            var cancelled = false
            var moved = 0f
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == pointer.id }
                if (change == null) {
                    cancelled = true
                    break
                }
                if (change.changedToUpIgnoreConsumed()) break
                // 子元素的点击（页签 clickable）已经把这次事件吃掉了，别再抢
                if (change.isConsumed) {
                    cancelled = true
                    break
                }
                val dx = change.positionChange().x
                if (dx != 0f) {
                    moved += abs(dx)
                    change.consume()
                    dragBy(dx)
                }
                pointer = change
            }
            release(cancelled, moved > 3f * density)
        }
    }

    private fun dragBy(dx: Float) {
        val width = tabWidthPx()
        if (width <= 0f) return
        scope.launch { shift.snapTo(shift.value + dx) }
        val target = (value.targetValue + dx / width).coerceIn(0f, (tabsCount - 1).toFloat())
        scope.launch { value.animateTo(target, valueSpec) }
    }

    private fun pressIn() {
        scope.launch { press.animateTo(1f, pressSpec) }
    }

    private fun release(cancelled: Boolean, moved: Boolean) {
        dragging = false
        scope.launch { shift.animateTo(0f, shiftSpec) }
        if (!moved) {
            scope.launch { press.animateTo(0f, pressSpec) }
            return
        }
        val target = if (cancelled) {
            value.value.roundToInt().coerceIn(0, tabsCount - 1)
        } else {
            value.targetValue.roundToInt().coerceIn(0, tabsCount - 1)
        }
        val settling = abs(value.value - value.targetValue) > 0.001f
        scope.launch {
            value.animateTo(target.toFloat(), valueSpec)
            onSettled(target)
        }
        scope.launch {
            if (settling) delay(140)
            press.animateTo(0f, pressSpec)
        }
    }
}

/**
 * Native 底部悬浮玻璃胶囊 + 独立玻璃 FAB。
 *
 * 胶囊 62dp 高，左右 / 下各 20dp；三个页签各 54dp，24dp 图标 + 10/600 文字；
 * 选中块是 4dp 内缩的 well 胶囊，图标与文字用琥珀 tint，未选 ink。
 * 右侧独立 62dp 圆形 FAB 打开添加平台。
 */
@Composable
internal fun LiquidBottomBar(
    modifier: Modifier = Modifier,
    tab: HomeTab,
    onTab: (HomeTab) -> Unit,
    onAddPlatform: (() -> Unit)? = null,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val pill = RoundedCornerShape(percent = 50)
    val tabs = HomeTab.entries
    val motionScale = rememberMotionScale()

    val currentTab by rememberUpdatedState(tab)
    val onTabNow by rememberUpdatedState(onTab)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        val hasFab = onAddPlatform != null
        val barWidth = if (hasFab) maxWidth - FabSize - ChromeGap else maxWidth
        val tabWidth = (barWidth - BarInset * 2) / tabs.size
        val tabWidthPx = with(density) { tabWidth.toPx() }
        val widthState = rememberUpdatedState(tabWidthPx)
        val drag = remember(tabs.size) {
            DampedTabDrag(
                scope = scope,
                tabsCount = tabs.size,
                initialIndex = tabs.indexOf(tab).coerceAtLeast(0),
                tabWidthPx = { widthState.value },
                onSettled = { index ->
                    val settled = tabs.getOrNull(index) ?: return@DampedTabDrag
                    if (settled != currentTab) onTabNow(settled)
                },
                scale = motionScale,
            )
        }

        // 选中块滑向新页签时用 Control 弹簧，跟页面转场同一套手感
        LaunchedEffect(tab) {
            drag.value.animateTo(
                targetValue = tabs.indexOf(tab).coerceAtLeast(0).toFloat(),
                animationSpec = MotionToken.Control.spec(motionScale),
            )
        }

        // 选中块此刻盖住的是哪一格：只在跨格时写状态，重组范围就只剩那几个小件。
        val coveredIndex = remember { mutableIntStateOf(tabs.indexOf(tab).coerceAtLeast(0)) }
        LaunchedEffect(drag) {
            snapshotFlow { drag.value.value.roundToInt() }
                .distinctUntilChanged()
                .collect { round -> coveredIndex.value = round.coerceIn(0, tabs.lastIndex) }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(ChromeGap),
        ) {
            Box(
                modifier = Modifier
                    .width(barWidth)
                    .height(BarHeight)
                    .graphicsLayer {
                        // 整条底栏跟着手指让一点点位，松手弹回
                        translationX = 4.dp.toPx() * tanh(drag.shift.value / (size.width / 2f)).toFloat()
                    }
                    .then(drag.modifier),
            ) {
                // 玻璃栏体：圆角胶囊，模糊 + 白 72% + rim 高光 + 单层柔影
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .glass(shape = pill, raised = true, blur = true),
                )

                Box(Modifier.matchParentSize().padding(BarInset)) {
                    // 选中块：well 胶囊，按下去略微收一点
                    Box(
                        modifier = Modifier
                            .width(tabWidth)
                            .fillMaxHeight()
                            .offset { IntOffset((drag.value.value * tabWidthPx).roundToInt(), 0) }
                            .graphicsLayer {
                                val p = drag.press.value
                                val s = 1f - 0.02f * p
                                scaleX = s
                                scaleY = s
                            }
                            .clip(pill)
                            .background(Ink.well),
                    )
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        HomeTab.entries.forEachIndexed { index, item ->
                            TabItem(
                                label = item.label,
                                selected = tab == item,
                                covered = { coveredIndex.value == index },
                                icon = item.icon,
                                width = tabWidth,
                            ) { onTabNow(item) }
                        }
                    }
                }
            }
            if (onAddPlatform != null) {
                val source = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .size(FabSize)
                        .pressScale(source, pressedScale = 0.94f)
                        .glass(shape = CircleShape, raised = true, blur = true)
                        .clickable(
                            interactionSource = source,
                            indication = null,
                            role = Role.Button,
                            onClick = onAddPlatform,
                        )
                        .semantics { contentDescription = "添加平台" },
                    contentAlignment = Alignment.Center,
                ) {
                    PlusGlyph(Modifier.size(24.dp), color = Ink.ink)
                }
            }
        }
    }
}

internal enum class TabIcon { Today, Record, Settings }

@Composable
private fun TabItem(
    label: String,
    selected: Boolean,
    /**
     * 选中胶囊此刻盖住了这一格：图标和文字也要用选中色，才不会在胶囊里看不见。
     * 用函数而不是布尔值：状态在页签项自己身上读，重组范围才只到这里。
     */
    covered: () -> Boolean,
    icon: TabIcon,
    width: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
) {
    val isCovered = covered()
    val active = selected || isCovered
    val color = if (active) Ink.accentText else Ink.ink
    val holeColor = if (active) Ink.well else Ink.canvas
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .width(width)
            .fillMaxHeight()
            .clip(RoundedCornerShape(percent = 50))
            .clickable(interactionSource = null, indication = null, role = Role.Tab, onClick = onClick)
            .semantics {
                stateDescription = if (selected) "已选中" else "未选中"
            },
    ) {
        Canvas(Modifier.size(24.dp)) {
            drawTabIcon(icon, color, holeColor)
        }
        Spacer(Modifier.height(3.dp))
        Text(
            label,
            style = AppType.tabLabel,
            color = color,
            maxLines = 1,
        )
    }
}

/**
 * 页签图标（24dp，线宽 1.6dp）。
 */
private fun DrawScope.drawTabIcon(icon: TabIcon, color: Color, holeColor: Color) {
    val stroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val w = size.width
    when (icon) {
        TabIcon.Today -> {
            drawRoundRect(
                color = color,
                topLeft = Offset(w * 0.14f, w * 0.2f),
                size = Size(w * 0.72f, w * 0.66f),
                cornerRadius = CornerRadius(w * 0.18f),
                style = stroke,
            )
            drawLine(color, Offset(w * 0.33f, w * 0.09f), Offset(w * 0.33f, w * 0.3f), stroke.width, StrokeCap.Round)
            drawLine(color, Offset(w * 0.67f, w * 0.09f), Offset(w * 0.67f, w * 0.3f), stroke.width, StrokeCap.Round)
            val path = Path().apply {
                moveTo(w * 0.33f, w * 0.55f)
                lineTo(w * 0.46f, w * 0.68f)
                lineTo(w * 0.7f, w * 0.42f)
            }
            drawPath(path, color, style = stroke)
        }

        TabIcon.Record -> {
            // 三根高低不同的柱子：记录 / 统计
            listOf(
                0.24f to 0.46f,
                0.46f to 0.26f,
                0.68f to 0.58f,
            ).forEach { (x, top) ->
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * x, w * top),
                    size = Size(w * 0.14f, w * (0.80f - top)),
                    cornerRadius = CornerRadius(w * 0.05f),
                )
            }
        }

        TabIcon.Settings -> {
            drawLine(color, Offset(w * 0.12f, w * 0.34f), Offset(w * 0.88f, w * 0.34f), stroke.width, StrokeCap.Round)
            drawLine(color, Offset(w * 0.12f, w * 0.68f), Offset(w * 0.88f, w * 0.68f), stroke.width, StrokeCap.Round)
            listOf(Offset(w * 0.38f, w * 0.34f), Offset(w * 0.64f, w * 0.68f)).forEach { c ->
                drawCircle(color = holeColor, radius = w * 0.11f, center = c)
                drawCircle(color = color, radius = w * 0.11f, center = c, style = stroke)
            }
        }
    }
}
