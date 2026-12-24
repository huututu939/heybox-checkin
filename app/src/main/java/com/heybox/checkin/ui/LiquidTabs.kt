package com.heybox.checkin.ui

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.ui.theme.Glass
import com.heybox.checkin.ui.theme.GlassQuality
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.LiquidGlassSpecs
import com.heybox.checkin.ui.theme.LocalGlassQuality
import com.heybox.checkin.ui.theme.lite
import com.heybox.checkin.ui.theme.liquidGlass
import com.heybox.checkin.ui.theme.staticGlassFallback
import com.heybox.checkin.ui.theme.withTheme
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.roundToInt
import kotlin.math.tanh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private val BarHeight = 64.dp
private val TabWidth = 92.dp
private val BarInset = 4.dp

/** 按下时选中块胀大一点。上游用 78/56（1.39），我们底栏窄，胀太多会盖住隔壁页签。 */
private const val PressedScale = 1.08f

/**
 * 底栏拖动的手感，照搬上游 `DampedDragAnimation`：
 *
 * - 位置不是 1:1 跟手，而是用一根很硬的 spring 追手指，所以松手时还会自己收一下；
 * - 拖动速度单独记一份，用来把选中块横着拉开、竖着压扁（速度越快越明显）；
 * - 按下 + 松手各有自己的进度，选中块是「按下才变成玻璃」而不是一直玻璃。
 */
internal class DampedTabDrag(
    private val scope: CoroutineScope,
    private val tabsCount: Int,
    initialIndex: Int,
    private val tabWidthPx: () -> Float,
    private val onSettled: (Int) -> Unit,
    private val scale: Float = 1f,
) {
    // 特例弹簧：拖拽跟手要「硬且不回弹」（token 里没有对应的一档），同样吃系统动画倍率
    private val valueSpec = Motion.springSpec<Float>(0.20f, 1f, scale)
    private val velocitySpec = Motion.springSpec<Float>(0.36f, 0.5f, scale)
    private val pressSpec = Motion.springSpec<Float>(0.20f, 1f, scale)
    private val scaleXSpec = Motion.springSpec<Float>(0.40f, 0.60f, scale)
    private val scaleYSpec = Motion.springSpec<Float>(0.40f, 0.70f, scale)
    private val shiftSpec = Motion.springSpec<Float>(0.36f, 1f, scale)

    val value = Animatable(initialIndex.toFloat(), 0.001f)
    val velocity = Animatable(0f, 5f)
    val press = Animatable(0f, 0.001f)
    val scaleX = Animatable(1f, 0.001f)
    val scaleY = Animatable(1f, 0.001f)
    /** 整条底栏横向让位（px），松手回零。 */
    val shift = Animatable(0f)

    var touch by mutableStateOf(Offset.Unspecified)
        private set

    private val tracker = VelocityTracker()
    private var dragging = false

    val modifier: Modifier = Modifier.pointerInput(tabsCount) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            touch = down.position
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
                    touch = change.position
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
        shiftBy(dx)
        // 追的是「目标位置」而不是当前位置，手指停下时选中块才不会被越推越远
        updateValue(value.targetValue + dx / width)
    }

    private fun shiftBy(dx: Float) {
        scope.launch { shift.snapTo(shift.value + dx) }
    }

    private fun updateValue(target: Float) {
        val clamped = target.coerceIn(0f, (tabsCount - 1).toFloat())
        scope.launch {
            value.animateTo(clamped, valueSpec) { updateVelocity() }
        }
    }

    private fun updateVelocity() {
        // 只有手指还在的时候才更新速度：松手后的吸附动画也会走这里，
        // 那时再记速度，拉伸就会一直留在选中块上
        if (!dragging) return
        tracker.addPosition(SystemClock.uptimeMillis(), Offset(value.value, 0f))
        val target = tracker.calculateVelocity().x / (tabsCount - 1)
        scope.launch { velocity.animateTo(target, velocitySpec) }
    }

    private fun pressIn() {
        tracker.resetTracking()
        scope.launch {
            launch { press.animateTo(1f, pressSpec) }
            launch { scaleX.animateTo(PressedScale, scaleXSpec) }
            launch { scaleY.animateTo(PressedScale, scaleYSpec) }
        }
    }

    private fun release(cancelled: Boolean, moved: Boolean) {
        dragging = false
        scope.launch {
            tracker.resetTracking()
            velocity.animateTo(0f, velocitySpec)
        }
        scope.launch { shift.animateTo(0f, shiftSpec) }
        // 没拖动就是一次点按：位置和页签交给页签自己的 clickable，这里只负责把手感收回去。
        // 否则点「设置」会被这次抬手按旧位置吸附回「今天」。
        if (!moved) {
            scope.launch { fadeOutPress() }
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
            // 给吸附动画一点时间再缩回去，不然会「先缩、再滑」。
            // 用固定延时而不是等 snapshotFlow：选中块停住后不再变化，flow 不会再有发射。
            if (settling) delay(140)
            fadeOutPress()
        }
    }

    private suspend fun fadeOutPress() {
        kotlinx.coroutines.coroutineScope {
            launch { press.animateTo(0f, pressSpec) }
            launch { scaleX.animateTo(1f, scaleXSpec) }
            launch { scaleY.animateTo(1f, scaleYSpec) }
        }
    }
}

/**
 * 底部两页签的玻璃栏。按下时选中块变成会折射的玻璃珠，横拖跟手、松手带速度吸附，
 * 整条底栏还会跟着手指让几个 dp——这些细节都对齐上游 LiquidBottomTabs。
 */
@Composable
internal fun LiquidBottomBar(
    modifier: Modifier = Modifier,
    /** 静态背景层（光斑）。一直都在。 */
    backdrop: Backdrop,
    /** 页面内容层。可能为空——为空时底栏只折射背景。 */
    pageBackdrop: Backdrop? = null,
    tab: HomeTab,
    darkTheme: Boolean,
    onTab: (HomeTab) -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val pill = RoundedCornerShape(percent = 50)
    val tabs = HomeTab.entries
    val barWidth = TabWidth * tabs.size + BarInset * 2
    val tabWidthPx = with(density) { TabWidth.toPx() }

    /**
     * 底栏平时只折射静态背景层。
     *
     * 页面层每帧要把整页重录一遍（等于整页画两遍），滚动时那一半的开销全在它身上。
     * 只有弹窗打开时才用页面层——那时弹窗的玻璃要折射背后的内容，页面反正也不动。
     */
    val dialogOpen = LocalDialogOverlay.current?.hasDialogs == true
    val combined = rememberCombinedBackdrop(backdrop, pageBackdrop ?: backdrop)
    val barBackdrop = if (dialogOpen && pageBackdrop != null) combined else backdrop

    val currentTab by rememberUpdatedState(tab)
    val onTabNow by rememberUpdatedState(onTab)
    val motionScale = rememberMotionScale()

    val drag = remember(tabs.size) {
        DampedTabDrag(
            scope = scope,
            tabsCount = tabs.size,
            initialIndex = tabs.indexOf(tab).coerceAtLeast(0),
            tabWidthPx = { tabWidthPx },
            onSettled = { index ->
                val settled = tabs.getOrNull(index) ?: return@DampedTabDrag
                if (settled != currentTab) onTabNow(settled)
            },
            scale = motionScale,
        )
    }

    // 选中块滑向新页签时用 Control 弹簧（带一点轻过冲），跟页面转场同一套手感
    LaunchedEffect(tab) {
        drag.value.animateTo(
            targetValue = tabs.indexOf(tab).coerceAtLeast(0).toFloat(),
            animationSpec = MotionToken.Control.spec(motionScale),
        )
    }

    // 切到新页签：玻璃珠和里面的图标一起弹一下
    val selectionPop = remember { Animatable(0f) }
    var lastSelectedTab by remember { mutableStateOf(tab) }
    LaunchedEffect(tab) {
        if (tab != lastSelectedTab) {
            lastSelectedTab = tab
            if (motionScale > 0f) {
                selectionPop.snapTo(0f)
                selectionPop.animateTo(1f, MotionToken.Bounce.spec(motionScale))
            }
        }
    }

    // 页签图标单独录一层：选中玻璃珠要把「页面内容」和「页签图标」合起来折射，
    // 珠子里才看得到被放大、被强调色染过的图标。上游 AndroidLiquidGlass 就是这么做的。
    val tabsBackdrop = rememberLayerBackdrop()
    // 底栏玻璃再单独录一层：栏体顶边那道亮线只有进了 backdrop，
    // 玻璃珠的色散才能把它分成红绿蓝三份，在珠子顶角画出一道彩虹弧
    val barGlassBackdrop = rememberLayerBackdrop()
    // 三层一起折射：页面 → 底栏玻璃（磨砂底）→ 页签图标（最上，保持清晰）
    val beadBackdrop = rememberCombinedBackdrop(barBackdrop, barGlassBackdrop, tabsBackdrop)

    val press = drag.press.value
    // 珠子此刻盖住的是哪一格：盖住的那份可见副本要隐去（珠子是透明的，两份会叠成重影）。
    // 必须按「珠子盖住谁」算，不能按「谁被选中」——长按拖动时珠子已经挪到别的页签上，
    // 还按选中项藏的话，起始的那个页签会凭空消失。
    //
    // 不能在组合期直接读 drag.value：拖动时它每帧都在变，一变就重组整条底栏，
    // 两套玻璃效果链都要重建。改成只在「跨格」时才写状态，
    // 而且这个状态只被页签项读——重组范围就只剩那几个小件。
    val beadIndex = remember { mutableIntStateOf(tabs.indexOf(tab).coerceAtLeast(0)) }
    LaunchedEffect(drag) {
        snapshotFlow { drag.value.value.roundToInt() }
            .distinctUntilChanged()
            .collect { round -> beadIndex.value = round.coerceIn(0, tabs.lastIndex) }
    }
    // 静止时保留一层浅玻璃（比上游的 10% 黑更贴合这套配色），按下再淡出
    val surface = Ink.surface.copy(alpha = 0.42f)
    val pressedShade = (if (darkTheme) Color.White else Color.Black).copy(alpha = 0.03f * press)
    val accent = Ink.accent
    // 机器扛不住的时候自动换便宜的玻璃（见 ProvideGlassQuality）
    val lite = LocalGlassQuality.current == GlassQuality.Lite
    // 内联调用不过 Modifier 那层，直通色要自己按明暗取
    val barGlass = (if (lite) LiquidGlassSpecs.Pill.lite() else LiquidGlassSpecs.Pill).withTheme()
    val shaderActive = com.kyant.backdrop.isRuntimeShaderSupported()
    // Android 13 以下没有 RuntimeShader：Pill 的直通色在 shader 里，不会自己出现；
    // 这里补一层底色，API 30 及以下连模糊都没有时再压实一点。
    val barSurface = when {
        !com.kyant.backdrop.isRenderEffectSupported() -> Ink.surface.copy(alpha = 0.35f)
        !shaderActive -> barGlass.tint.copy(alpha = barGlass.tint.alpha.coerceAtMost(0.8f))
        else -> Color.Transparent
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(bottom = 16.dp),
        contentAlignment = Alignment.Center,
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
            // 玻璃本体只负责折射，不能把选中块包在里面：
            // drawBackdrop 会按胶囊裁剪内容，选中块放大时就被裁在栏里了（上游也是把两者拆开的）
            //
            // 整层录进 barGlassBackdrop，玻璃珠折射时才能采到它顶边那道亮线
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .layerBackdrop(barGlassBackdrop)
                    .drawBackdrop(
                        backdrop = barBackdrop,
                        shape = { pill },
                        effects = {
                            // 栏体：上游的 pill 预设（只有暗线没有高光）；
                            // 直通色按明暗取，深色主题不能是白底
                            liquidGlass(barGlass, 32.dp.toPx())
                        },
                        // rim 暗线在 shader 里做；上沿那道亮线改由隐形图标层提供，
                        // 珠子折射它才分得出彩虹
                        highlight = { Highlight(alpha = 0f) },
                        shadow = { Shadow.Default },
                        onDrawSurface = { drawRect(barSurface) },
                    )
                    .then(
                        if (!shaderActive) {
                            Modifier.staticGlassFallback(pill, barGlass)
                        } else {
                            Modifier
                        },
                    ),
            )

            // 跟手高光单独一层，夹在玻璃和图标之间：
            // 光贴在玻璃面上，图标和文字仍然压在最上层。
            // 要先 clip 成胶囊形，否则里面那块矩形底子会露出来。
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(pill)
                    .interactiveHighlight(
                        progress = { drag.press.value },
                        touch = { drag.touch },
                    ),
            )

            // 隐形图标层：这份是 alpha=0 的，屏幕上看不见，只把图标录进 backdrop。
            // 图标直接画成强调色，等玻璃珠折射时，珠子里就是个彩色图标。
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .padding(BarInset)
                    .alpha(0f)
                    .layerBackdrop(tabsBackdrop),
            ) {
                // 高光线：没有实体，只给玻璃珠折射用。
                // 珠子顶角那道彩虹弧，就是这条线被色散分成红绿蓝三份的结果。
                // 静止也留着一点：珠子常驻折射，没有这条线顶角就干巴巴的。
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(top = 1.dp)
                        .height(8.dp)
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    Color.Transparent,
                                    Color.White.copy(alpha = 0.26f + 0.34f * press),
                                    Color.Transparent,
                                ),
                            ),
                        ),
                )
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEach { item -> GhostTabItem(item.label, item.icon, accent, press) }
                }
            }

            Box(Modifier.matchParentSize().padding(BarInset)) {
                // 可见页签画在玻璃珠「下面」：珠子盖住的那个图标，
                // 由珠子里那份强调色副本顶替（上游也是这个层次）。
                // 画在珠子上面的话，白图标会和琥珀色副本叠成重影。
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HomeTab.entries.forEachIndexed { index, item ->
                        TabItem(
                            label = item.label,
                            selected = tab == item,
                            covered = { beadIndex.value == index },
                            icon = item.icon,
                            press = press,
                        ) { onTabNow(item) }
                    }
                }

                // 选中块：静止就是一颗会折射的玻璃珠，按下去再浮起一点、折射更强
                Box(
                    modifier = Modifier
                        .width(TabWidth)
                        .fillMaxHeight()
                        .offset { IntOffset((drag.value.value * tabWidthPx).roundToInt(), 0) }
                        .graphicsLayer {
                            // 没有 RuntimeShader 时玻璃珠没有光学效果，只剩一层淡底；
                            // 用页签自己的静态胶囊表示选中，别让这颗空珠子盖住图标。
                            if (!shaderActive) alpha = 0f
                            // 缩放放在最外面这一层：drawBackdrop 内部的 layerBlock 会把玻璃裁在自己的
                            // 原始高度里，按下放大时上沿会出现一条直边
                            val v = drag.velocity.value / 10f
                            val pop = 1f + 0.07f * sin((PI * selectionPop.value.coerceIn(0f, 1f)).toFloat())
                            scaleX = drag.scaleX.value / (1f - (v * 0.75f).coerceIn(-0.12f, 0.12f)) * pop
                            scaleY = drag.scaleY.value * (1f - (v * 0.25f).coerceIn(-0.10f, 0.10f)) * pop
                            // 静止必须在栏里居中：珠子跟栏同高，往上抬就会顶出栏外、看着偏心。
                            // 「浮起」只做按下的 1.5dp，配合放大与阴影，读作被按起来
                            translationY = -(1.5f * press).dp.toPx()
                        }
                        .drawBackdrop(
                            // 页面 + 底栏玻璃 + 图标三层一起折射，珠子里才有东西可弯
                            backdrop = beadBackdrop,
                            shape = { pill },
                            effects = {
                                // 透镜：上游的 lens 预设。静止就常驻折射，
                                // 按下把折射和色散再推一点
                                val lens = LiquidGlassSpecs.Lens.copy(
                                    refraction = LiquidGlassSpecs.Lens.refraction - 1.2f * press,
                                    dispersion = LiquidGlassSpecs.Lens.dispersion + 1.5f * press,
                                )
                                liquidGlass(
                                    if (lite) lens.lite() else lens,
                                    32.dp.toPx(),
                                )
                            },
                            // rim 暗线在 shader 里做，不要 kyant 那圈亮描边
                            highlight = { Highlight(alpha = 0f) },
                            // 静止时不挂阴影，否则珠子周围一圈暗影，看着像个洞
                            shadow = { Shadow(alpha = press) },
                            innerShadow = { InnerShadow(radius = 8.dp * press, alpha = press) },
                                onDrawSurface = {
                                // 珠子得透：以前铺一层 42% 的白，看着像块白板；
                                // 现在只留一点点底色，透出下面的图标
                                drawRect(surface, alpha = (1f - press) * 0.10f)
                                drawRect(pressedShade)
                            },
                        ),
                )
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
     * 玻璃珠此刻盖住了这一格：可见的那份要让位给珠子里的副本。
     *
     * 用函数而不是布尔值：状态在页签项自己身上读，重组范围才只到这里。
     */
    covered: () -> Boolean,
    icon: TabIcon,
    press: Float,
    onClick: () -> Unit,
) {
    // 按下时选中的页签往强调色偏一点，跟高光一起「亮起来」
    val color = if (selected) lerp(Ink.ink, Ink.accent, 0.35f * press) else Ink.muted
    val canvasColor = Ink.canvas
    // 有透镜时，珠子盖住的那一格不再画可见的一份：珠子是透明的，两份会叠成重影；
    // 没有折射的机型（API < 33）必须留着，否则那一格会凭空消失
    val lensActive = com.kyant.backdrop.isRuntimeShaderSupported()
    val hidden = covered() && lensActive
    val isSelected = selected
    // 没有 RuntimeShader 时玻璃珠不出现，用一层很淡的胶囊兜住选中态；
    // 否则 API 31/32 上只剩图标颜色深浅，选中的页签不够明显。
    val selectedSurface = if (selected && !lensActive) {
        Glass.palette.glassTop.copy(alpha = if (Glass.palette.isDark) 0.12f else 0.32f)
    } else {
        Color.Transparent
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .width(TabWidth)
            .fillMaxHeight()
            .background(selectedSurface, RoundedCornerShape(percent = 50))
            .graphicsLayer {
                val scale = 1f + 0.12f * press
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(percent = 50))
            .clickable(interactionSource = null, indication = null, role = Role.Tab, onClick = onClick)
            // 屏幕阅读器要能听出「现在在哪个页签」
            .semantics {
                // 选中状态用文字说清：页签图标是画出来的，读不出来
                stateDescription = if (isSelected) "已选中" else "未选中"
            },
    ) {
        if (!hidden) {
            Canvas(Modifier.size(19.dp)) {
                drawTabIcon(icon, color, holeColor = canvasColor)
            }
            Spacer(Modifier.height(3.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = color,
                fontSize = 10.5.sp,
                lineHeight = 12.sp,
                letterSpacing = 0.sp,
                maxLines = 1,
            )
        }
    }
}

/**
 * 隐形那层的页签：只为了把图标录进 backdrop，屏幕上不显示。
 * 结构和可见那层一模一样，图标才会落在同一个位置，玻璃珠折射时才对得上。
 * 图标直接画成强调色（不再靠整层染色），这样同一层里还能放别的颜色。
 */
@Composable
private fun GhostTabItem(label: String, icon: TabIcon, accent: Color, press: Float) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .width(TabWidth)
            .fillMaxHeight()
            .graphicsLayer {
                val scale = 1f + 0.12f * press
                scaleX = scale
                scaleY = scale
            }
            // 这一层只是给玻璃珠折射用的副本，屏幕上看不见：
            // 不清掉的话屏幕阅读器会把同一个页签念两遍
            .clearAndSetSemantics { },
    ) {
        Canvas(Modifier.size(19.dp)) {
            drawTabIcon(icon, accent, holeColor = null)
        }
        Spacer(Modifier.height(3.dp))
        // 这份副本是珠子里的主角：可见那份已经在选中时隐去
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = accent.copy(alpha = 0.85f),
            fontSize = 10.5.sp,
            lineHeight = 12.sp,
            letterSpacing = 0.sp,
            maxLines = 1,
        )
    }
}

/**
 * 页签图标。
 *
 * holeColor 不为 null 时，滑块旋钮的圆孔填这个颜色（可见那层用底色填）；
 * 为 null 时旋钮直接实心——隐形那层要的是干净的形状，染成强调色后才和可见那层对得上。
 */
private fun DrawScope.drawTabIcon(icon: TabIcon, color: Color, holeColor: Color?) {
    val stroke = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val w = size.width
    when (icon) {
        TabIcon.Today -> {
            drawRoundRect(
                color = color,
                topLeft = Offset(w * 0.14f, w * 0.2f),
                size = androidx.compose.ui.geometry.Size(w * 0.72f, w * 0.66f),
                cornerRadius = CornerRadius(w * 0.18f),
                style = stroke,
            )
            drawLine(color, Offset(w * 0.33f, w * 0.09f), Offset(w * 0.33f, w * 0.3f), 1.5.dp.toPx(), StrokeCap.Round)
            drawLine(color, Offset(w * 0.67f, w * 0.09f), Offset(w * 0.67f, w * 0.3f), 1.5.dp.toPx(), StrokeCap.Round)
            val path = Path().apply {
                moveTo(w * 0.33f, w * 0.55f)
                lineTo(w * 0.46f, w * 0.68f)
                lineTo(w * 0.7f, w * 0.42f)
            }
            drawPath(path, color, style = stroke)
        }

        TabIcon.Record -> {
            // 三根高低不同的柱子 + 底线：一眼看成「记录 / 统计」
            listOf(
                0.24f to 0.46f,
                0.46f to 0.26f,
                0.68f to 0.58f,
            ).forEach { (x, top) ->
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * x, w * top),
                    size = androidx.compose.ui.geometry.Size(w * 0.14f, w * (0.80f - top)),
                    cornerRadius = CornerRadius(w * 0.05f),
                )
            }
        }

        TabIcon.Settings -> {
            drawLine(color, Offset(w * 0.12f, w * 0.34f), Offset(w * 0.88f, w * 0.34f), 1.5.dp.toPx(), StrokeCap.Round)
            drawLine(color, Offset(w * 0.12f, w * 0.68f), Offset(w * 0.88f, w * 0.68f), 1.5.dp.toPx(), StrokeCap.Round)
            listOf(Offset(w * 0.38f, w * 0.34f), Offset(w * 0.64f, w * 0.68f)).forEach { c ->
                drawCircle(
                    color = holeColor ?: color,
                    radius = w * 0.11f,
                    center = c,
                )
                drawCircle(color = color, radius = w * 0.11f, center = c, style = stroke)
            }
        }
    }
}
