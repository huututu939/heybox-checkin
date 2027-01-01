package com.heybox.checkin.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.ui.theme.AppRadius
import com.heybox.checkin.ui.theme.AppSpace
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Glass
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.continuousShape
import com.heybox.checkin.ui.theme.glass
import kotlin.math.roundToInt

/* ------------------------------------------------------------------ 品牌印章（旧版兼容） */

/**
 * 盒签的品牌印章：墨色圆角方块里一枚「盒子 + 对勾」。
 * Native 首页改由 toolbar 胶囊承担品牌位；这个保留给尚未迁移的旧调用点。
 */
@Composable
internal fun SealMark(modifier: Modifier = Modifier, size: Dp = 26.dp) {
    val fg = Ink.canvas
    Box(
        modifier = modifier
            .size(size)
            .clip(continuousShape(size * 0.31f))
            .background(Ink.ink),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size * 0.65f)) {
            val s = this.size.width / 40f
            val stroke = Stroke(width = 2.2f * s, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawRoundRect(
                color = fg,
                topLeft = Offset(7.5f * s, 7.5f * s),
                size = Size(25f * s, 25f * s),
                cornerRadius = CornerRadius(8.5f * s, 8.5f * s),
                style = stroke,
            )
            val check = Path().apply {
                moveTo(14f * s, 20.6f * s)
                lineTo(18.2f * s, 24.8f * s)
                lineTo(26.4f * s, 15.4f * s)
            }
            drawPath(check, fg, style = stroke)
        }
    }
}

/* ------------------------------------------------------------------ Native 面板 / 列表 */

/** 一行列表的形状：首行上圆角、末行下圆角，中间直角接缝。 */
internal fun insetRowShape(first: Boolean, last: Boolean, radius: Dp = AppRadius.Panel): Shape =
    RoundedCornerShape(
        topStart = if (first) radius else 0.dp,
        topEnd = if (first) radius else 0.dp,
        bottomEnd = if (last) radius else 0.dp,
        bottomStart = if (last) radius else 0.dp,
    )

/** 列表行间的分隔线：左缩进 60dp（对齐标题，不切过图标列）。 */
@Composable
internal fun RowDivider(modifier: Modifier = Modifier, inset: Dp = 60.dp) {
    Box(
        modifier
            .fillMaxWidth()
            .padding(start = inset)
            .height(1.dp)
            .background(Ink.hairline),
    )
}

/** 旧名兼容。 */
@Composable
internal fun InsetDivider(modifier: Modifier = Modifier, inset: Dp = 60.dp) = RowDivider(modifier, inset)

/** Native 列表卡：26 圆角玻璃面板，列表上下 4dp 内边距。 */
@Composable
internal fun ListPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .glass(AppRadius.Panel, raised = true)
            .padding(vertical = 4.dp),
        content = content,
    )
}

/** 带 18/14 内边距的玻璃面板（给非列表内容用；列表用 [ListPanel]）。 */
@Composable
internal fun PanelBlock(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .glass(AppRadius.Panel, raised = true)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        content = content,
    )
}

/** 旧名兼容。 */
@Composable
internal fun InsetList(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) = ListPanel(modifier, content)

/**
 * LazyColumn 里的列表卡行：多行合起来是一整块 26 圆角玻璃面板。
 *
 * 每行只画直通色与「该露出来」的 rim：首行画上沿与上圆角、末行画下沿与下圆角、
 * 中间行只画左右两条侧边——相邻行之间不会出现横向高光或分隔感；
 * 行间分隔线仍由行自己（60dp 缩进 hairline）画。
 */
@Composable
internal fun Modifier.glassListRow(
    first: Boolean,
    last: Boolean,
    radius: Dp = AppRadius.Panel,
): Modifier {
    val palette = Glass.palette
    val dark = palette.isDark
    val tint = palette.glassTint
    val shape = insetRowShape(first, last, radius)
    val rimTop = if (dark) palette.rim.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.95f)
    val rimBottom = if (dark) palette.rim.copy(alpha = 0.04f) else Color.White.copy(alpha = 0.25f)
    val r = with(androidx.compose.ui.platform.LocalDensity.current) { radius.toPx() }
    return this
        .clip(shape)
        .background(tint.copy(alpha = maxOf(tint.alpha, 0.78f)))
        .drawWithContent {
            drawContent()
            val w = size.width
            val h = size.height
            val stroke = 0.75.dp.toPx()
            val inset = stroke / 2f
            val brush = Brush.verticalGradient(
                colors = listOf(rimTop, rimBottom),
                startY = 0f,
                endY = h,
            )
            val l = inset
            val t = inset
            val rr = w - inset
            val b = h - inset
            val corner = r.coerceAtMost(minOf(w, h) / 2f)
            val style = Stroke(width = stroke)
            if (first && last) {
                val round = androidx.compose.ui.geometry.RoundRect(
                    left = l, top = t, right = rr, bottom = b,
                    cornerRadius = CornerRadius(corner, corner),
                )
                val path = Path().apply { addRoundRect(round) }
                drawPath(path, brush, style = style)
            } else if (first) {
                val path = Path().apply {
                    moveTo(l, h)
                    lineTo(l, t + corner)
                    arcTo(
                        Rect(l, t, l + 2 * corner, t + 2 * corner),
                        180f, 90f, false,
                    )
                    lineTo(rr - corner, t)
                    arcTo(
                        Rect(rr - 2 * corner, t, rr, t + 2 * corner),
                        270f, 90f, false,
                    )
                    lineTo(rr, h)
                }
                drawPath(path, brush, style = style)
            } else if (last) {
                val path = Path().apply {
                    moveTo(l, 0f)
                    lineTo(l, b - corner)
                    arcTo(
                        Rect(l, b - 2 * corner, l + 2 * corner, b),
                        180f, -90f, false,
                    )
                    lineTo(rr - corner, b)
                    arcTo(
                        Rect(rr - 2 * corner, b - 2 * corner, rr, b),
                        90f, -90f, false,
                    )
                    lineTo(rr, 0f)
                }
                drawPath(path, brush, style = style)
            } else {
                drawLine(brush, Offset(l, 0f), Offset(l, h), stroke)
                drawLine(brush, Offset(rr, 0f), Offset(rr, h), stroke)
            }
        }
}

/**
 * Native 列表行：54 / 双行 66 高，18 水平内边距，30dp 图标列 + 18dp 线稿，
 * 标题 17/400、副行 15/400、右侧值 17/400 等宽。
 * [current] 表示「此刻正在发生」的一行：标题 600、图标与副行用琥珀 tint。
 */
@Composable
internal fun NativeListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    showDivider: Boolean = true,
    dividerInset: Dp = 60.dp,
    minHeight: Dp = if (subtitle != null) AppSpace.RowTwo else AppSpace.Row,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    current: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val source = remember { MutableInteractionSource() }
    Box(modifier.fillMaxWidth()) {
        if (showDivider) {
            RowDivider(Modifier.align(Alignment.TopStart), inset = dividerInset)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (onClick != null) {
                        Modifier
                            .pressScale(source, pressedScale = 0.985f, enabled = enabled)
                            .clickable(
                                interactionSource = source,
                                indication = null,
                                enabled = enabled,
                                role = Role.Button,
                                onClick = onClick,
                            )
                    } else {
                        Modifier
                    },
                )
                .heightIn(min = minHeight)
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = AppType.rowTitle.copy(
                        fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = if (enabled) Ink.ink else Ink.ink2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        subtitle,
                        style = AppType.rowSub,
                        color = when {
                            !enabled -> Ink.ink2
                            current -> Ink.accentText
                            else -> Ink.ink2
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(10.dp))
                trailing()
            }
        }
    }
}

/** 旧名兼容：A++ 的 InsetRow 现在直接走 NativeListRow。 */
@Composable
internal fun InsetRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    showDivider: Boolean = true,
    dividerInset: Dp = 60.dp,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    NativeListRow(
        title = title,
        modifier = modifier,
        subtitle = subtitle,
        showDivider = showDivider,
        dividerInset = dividerInset,
        leading = leading,
        trailing = trailing,
        onClick = onClick,
    )
}

/** 行右侧的值 + chevron。 */
@Composable
internal fun RowTrailing(
    value: String? = null,
    modifier: Modifier = Modifier,
    color: Color = Ink.ink2,
    chevron: Boolean = true,
    valueStyle: androidx.compose.ui.text.TextStyle = AppType.rowValue,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (!value.isNullOrBlank()) {
            Text(
                value,
                style = valueStyle,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (chevron) Spacer(Modifier.width(5.dp))
        }
        if (chevron) {
            ChevronIcon(Modifier.size(13.dp), color = Ink.ink2, strokeWidth = 1.8.dp)
        }
    }
}

/** 横向滚动容器右缘渐隐：暗示还能往右滑。叠在内容最右侧，颜色取页面画布。 */
internal fun Modifier.rightEdgeFade(color: Color, width: Dp = 28.dp): Modifier = this.drawWithContent {
    drawContent()
    val w = width.toPx().coerceAtMost(size.width)
    if (w <= 0f) return@drawWithContent
    drawRect(
        brush = Brush.horizontalGradient(
            colors = listOf(Color.Transparent, color),
            startX = size.width - w,
            endX = size.width,
        ),
        topLeft = Offset(size.width - w, 0f),
        size = Size(w, size.height),
    )
}

/** 分组标签：15/600 ink-2，18 水平内边距，可带计数与右侧文字操作。 */
@Composable
internal fun SectionLabel(
    label: String,
    modifier: Modifier = Modifier,
    count: String? = null,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    warn: Boolean = false,
    top: Dp = 18.dp,
    bottom: Dp = 8.dp,
) {
    val actionSource = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 2.dp, end = 2.dp, top = top, bottom = bottom),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = AppType.sectionLabel,
            color = if (warn) Ink.error else Ink.ink2,
        )
        if (!count.isNullOrBlank()) {
            Spacer(Modifier.width(6.dp))
            Text(
                count,
                style = AppType.rowSub.copy(fontFeatureSettings = "tnum"),
                color = Ink.ink2,
            )
        }
        if (action != null && onAction != null) {
            Spacer(Modifier.weight(1f))
            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .pressScale(actionSource, pressedScale = 0.94f)
                    .clickable(
                        interactionSource = actionSource,
                        indication = null,
                        role = Role.Button,
                        onClick = onAction,
                    )
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(action, style = AppType.rowSub, color = Ink.ink2, maxLines = 1)
                Spacer(Modifier.width(3.dp))
                ChevronIcon(Modifier.size(11.dp), color = Ink.ink2, strokeWidth = 1.6.dp)
            }
        }
    }
}

/** 旧名兼容。 */
@Composable
internal fun SectionHeader(
    label: String,
    modifier: Modifier = Modifier,
    count: String? = null,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    warn: Boolean = false,
) = SectionLabel(label, modifier, count, action, onAction, warn)

/** 中性平台图标：30dp 列里的 18–20dp 墨色线稿（没有彩色底块）。 */
@Composable
internal fun Pico(
    platform: com.heybox.checkin.data.Platform,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
) {
    PlatformIcon(
        platform = platform,
        iconSize = size.value.roundToInt(),
        description = null,
        modifier = modifier,
        boxed = false,
    )
}

/* ------------------------------------------------------------------ 工具栏 / 按钮 */

/** 工具栏玻璃胶囊：44 高，14 琥珀图标 + 16/600 ink 文案。 */
@Composable
internal fun ToolbarPill(
    text: String,
    modifier: Modifier = Modifier,
    icon: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .heightIn(min = 44.dp)
            .then(
                if (onClick != null) {
                    Modifier
                        .pressScale(source, pressedScale = 0.96f)
                        .clickable(
                            interactionSource = source,
                            indication = null,
                            role = Role.Button,
                            onClick = onClick,
                        )
                } else {
                    Modifier
                },
            )
            .glass(shape = RoundedCornerShape(percent = 50), raised = true)
            .padding(
                start = if (icon != null) 14.dp else 16.dp,
                end = 16.dp,
                top = 6.dp,
                bottom = 6.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) { icon() }
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = AppType.toolbarPill, color = Ink.ink, maxLines = 1)
    }
}

/** 工具栏玻璃圆钮：44dp 视觉、48dp 触控，20dp ink 线稿。 */
@Composable
internal fun ToolbarCircle(
    onClick: () -> Unit,
    description: String,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(48.dp)
            .pressScale(source, pressedScale = 0.92f)
            .clickable(
                interactionSource = source,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .glass(shape = CircleShape, raised = true),
            contentAlignment = Alignment.Center,
            content = content,
        )
    }
}

/** 二级页左上角的玻璃圆钮返回键：44dp 视觉、48dp 触控、20dp chevron。 */
@Composable
internal fun BackCircleButton(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    description: String = "返回",
) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(48.dp)
            .pressScale(source, pressedScale = 0.92f)
            .clickable(
                interactionSource = source,
                indication = null,
                role = Role.Button,
                onClickLabel = description,
                onClick = onBack,
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .glass(shape = CircleShape, raised = true),
            contentAlignment = Alignment.Center,
        ) {
            ChevronIcon(Modifier.size(20.dp), color = Ink.ink, strokeWidth = 1.9.dp, left = true)
        }
    }
}

/** 主按钮：50dp glow 胶囊，17/600 onGlow 文案；可带一个前置图标，一屏最多一个。 */
@Composable
internal fun GlowButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: (@Composable () -> Unit)? = null,
) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .pressScale(source, pressedScale = 0.97f, enabled = enabled)
            .clip(RoundedCornerShape(percent = 50))
            .background(if (enabled) Ink.glow else Ink.well)
            .clickable(
                interactionSource = source,
                indication = null,
                role = Role.Button,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (icon != null) {
                Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) { icon() }
            }
            Text(
                text,
                style = AppType.button,
                color = if (enabled) Ink.onGlow else Ink.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 次要按钮：玻璃胶囊。 */
@Composable
internal fun GlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .pressScale(source, pressedScale = 0.96f, enabled = enabled)
            .glass(shape = RoundedCornerShape(percent = 50), raised = false, clear = true)
            .clickable(
                interactionSource = source,
                indication = null,
                role = Role.Button,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = AppType.button,
            color = if (enabled) Ink.ink else Ink.ink2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 文字操作：17/600，默认文字型琥珀 accentText，48dp 触控区。 */
@Composable
internal fun TextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = Ink.accentText,
    enabled: Boolean = true,
) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .pressScale(source, pressedScale = 0.95f, enabled = enabled)
            .clickable(
                interactionSource = source,
                indication = null,
                role = Role.Button,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = AppType.button,
            color = if (enabled) color else Ink.ink2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/* ------------------------------------------------------------------ 数据组件 */

/** 小统计瓷砖：24 圆角玻璃，标签 15/600、数字 36/500 + 17 单位、说明 15。 */
@Composable
internal fun StatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    unit: String? = null,
    note: String? = null,
) {
    Column(
        modifier = modifier
            .glass(AppRadius.Tile, raised = true)
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Text(label, style = AppType.sectionLabel, color = Ink.ink2)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, style = AppType.tileNumber, color = Ink.ink, maxLines = 1)
            if (!unit.isNullOrBlank()) {
                Spacer(Modifier.width(3.dp))
                Text(
                    unit,
                    style = AppType.tileUnit,
                    color = Ink.ink2,
                    modifier = Modifier.padding(bottom = 2.dp),
                    maxLines = 1,
                )
            }
        }
        if (!note.isNullOrBlank()) {
            Spacer(Modifier.height(1.dp))
            Text(note, style = AppType.rowSub, color = Ink.ink2)
        }
    }
}

/** 三列 stamp：标签 13/400 ink-2 + 值 17/600 ink，左 / 中 / 右对齐。 */
@Composable
internal fun Stamps(
    items: List<Pair<String, String>>,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        items.forEachIndexed { index, (label, value) ->
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = when (index) {
                    0 -> Alignment.Start
                    items.lastIndex -> Alignment.End
                    else -> Alignment.CenterHorizontally
                },
            ) {
                Text(label, style = AppType.stampLabel, color = Ink.ink2, maxLines = 1)
                Spacer(Modifier.height(2.dp))
                Text(value, style = AppType.stampValue, color = Ink.ink, maxLines = 1)
            }
        }
    }
}

/** 8dp 进度带：well 轨道 + 琥珀填充 + 白环琥珀 now 点。 */
@Composable
internal fun RibbonProgress(
    progress: Float,
    modifier: Modifier = Modifier,
    showNow: Boolean = true,
) {
    val p = progress.coerceIn(0f, 1f)
    val track = Ink.well
    val fill = Ink.tint
    val glow = Ink.glow
    val disc = if (Ink.isDark) Ink.surface else Color.White
    Canvas(
        modifier
            .fillMaxWidth()
            .height(18.dp),
    ) {
        val cy = size.height / 2f
        val trackH = 8.dp.toPx()
        val radius = CornerRadius(trackH / 2f, trackH / 2f)
        drawRoundRect(
            color = track,
            topLeft = Offset(0f, cy - trackH / 2f),
            size = Size(size.width, trackH),
            cornerRadius = radius,
        )
        val fillW = size.width * p
        if (fillW > 0.5f) {
            drawRoundRect(
                color = fill,
                topLeft = Offset(0f, cy - trackH / 2f),
                size = Size(fillW, trackH),
                cornerRadius = radius,
            )
        }
        if (showNow && p > 0.01f && p < 0.995f) {
            val nowX = fillW.coerceIn(9.dp.toPx(), size.width - 9.dp.toPx())
            drawCircle(color = glow.copy(alpha = 0.55f), radius = 17.dp.toPx(), center = Offset(nowX, cy))
            drawCircle(color = disc, radius = 9.dp.toPx(), center = Offset(nowX, cy))
            drawCircle(color = fill, radius = 4.dp.toPx(), center = Offset(nowX, cy))
        }
    }
}

/* ------------------------------------------------------------------ 开关 / 分段 / 步进 */

/**
 * Native 开关：46×28 视觉（52×48 触控区），24dp 圆钮；
 * 关 = well 轨道，开 = 浅色 ink 轨道 / 深色 glow 轨道，圆钮纯白（深色开态用 canvas）。
 */
@Composable
internal fun AppSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String? = null,
) {
    val scale = rememberMotionScale()
    val source = remember { MutableInteractionSource() }
    val dark = Ink.isDark
    val offset by animateDpAsState(
        targetValue = if (checked) 18.dp else 0.dp,
        animationSpec = MotionToken.Control.spec(scale),
        label = "appSwitchThumb",
    )
    val trackColor by animateColorAsState(
        targetValue = when {
            checked && dark -> Ink.glow
            checked -> Ink.ink
            else -> Ink.well
        },
        animationSpec = MotionToken.Control.spec(scale),
        label = "appSwitchTrack",
    )
    val thumbColor = if (checked && dark) Ink.canvas else Color.White
    Box(
        modifier = modifier
            .size(52.dp, 48.dp)
            .pressScale(source, pressedScale = 0.96f, enabled = enabled)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = source,
                indication = null,
                onValueChange = onCheckedChange,
            )
            .then(
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(46.dp, 28.dp)) {
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(46.dp, 28.dp)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(trackColor),
            )
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = 2.dp + offset)
                    .size(24.dp)
                    .shadow(
                        1.5.dp,
                        CircleShape,
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = 0.18f),
                        spotColor = Color.Black.copy(alpha = 0.18f),
                    )
                    .clip(CircleShape)
                    .background(thumbColor),
            )
        }
    }
}

/**
 * 胶囊分段控件：32dp 视觉轨道（44dp 触控区），well 底 + 2dp 内缩白胶囊 + 小阴影；
 * 标签 13pt，选中 600 ink、未选 500 ink-2。Control 弹簧滑动。
 */
@Composable
internal fun <T> SegmentedControl(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    optionModifier: (T) -> Modifier = { Modifier },
) {
    val scale = rememberMotionScale()
    val index = options.indexOf(selected).coerceAtLeast(0)
    val activeColor = Ink.selected
    val indicator = remember { Animatable(index.toFloat()) }
    LaunchedEffect(index) {
        indicator.animateTo(index.toFloat(), MotionToken.Control.spec(scale))
    }
    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
    ) {
        val count = options.size.coerceAtLeast(1)
        val segWidth = maxWidth / count
        val segWidthPx = with(androidx.compose.ui.platform.LocalDensity.current) { segWidth.toPx() }
        // 轨道视觉 32dp（外框 ≥44dp 触控区），2dp 内缩；大字号时随行高增长
        Box(
            modifier = Modifier
                .matchParentSize()
                .padding(vertical = 6.dp)
                .clip(RoundedCornerShape(percent = 50))
                .background(Ink.well)
                .padding(2.dp),
        ) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .width(segWidth)
                    .fillMaxHeight()
                    .offset { IntOffset((indicator.value * segWidthPx).roundToInt(), 0) }
                    .shadow(
                        1.dp,
                        RoundedCornerShape(percent = 50),
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = 0.12f),
                        spotColor = Color.Black.copy(alpha = 0.12f),
                    )
                    .clip(RoundedCornerShape(percent = 50))
                    .background(activeColor),
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEach { option ->
                val isSelected = option == selected
                val source = remember(option) { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                        .then(optionModifier(option))
                        .selectable(
                            selected = isSelected,
                            interactionSource = source,
                            indication = LocalIndication.current,
                            role = Role.RadioButton,
                            onClick = { onSelect(option) },
                        )
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label(option),
                        style = AppType.toolbarPill.copy(
                            fontSize = 13.sp,
                            lineHeight = 16.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (isSelected) Ink.ink else Ink.ink2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** 详情页 / 设置页的胶囊步进器：well 轨道 + 圆钮 −/+，17/600 等宽值。 */
@Composable
internal fun MiniStepper(
    value: String,
    canDec: Boolean,
    canInc: Boolean,
    onDec: () -> Unit,
    onInc: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val decSource = remember { MutableInteractionSource() }
    val incSource = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(percent = 50))
            .background(Ink.well)
            .padding(horizontal = 2.dp)
            .then(
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else {
                    Modifier
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepperButton("−", canDec, "减少", decSource, onDec)
        SpringStepValue(
            value = value,
            style = AppType.rowTitle.copy(
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
                fontSize = 17.sp,
            ),
            color = Ink.ink,
            fontSize = 17.sp,
            modifier = Modifier
                .widthIn(min = 32.dp)
                .heightIn(min = 24.dp),
        )
        StepperButton("+", canInc, "增加", incSource, onInc)
    }
}

@Composable
private fun StepperButton(
    symbol: String,
    enabled: Boolean,
    description: String,
    source: MutableInteractionSource,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(48.dp, 48.dp)
            .pressScale(source, pressedScale = 0.90f, enabled = enabled)
            .clickable(
                interactionSource = source,
                enabled = enabled,
                indication = LocalIndication.current,
                role = Role.Button,
                onClickLabel = description,
                onClick = onClick,
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(if (enabled) Ink.selected else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                symbol,
                style = AppType.toolbarPill.copy(fontWeight = FontWeight.Medium, fontSize = 17.sp),
                color = if (enabled) Ink.ink else Ink.ink2,
            )
        }
    }
}

/* ------------------------------------------------------------------ 表单行 */

/**
 * Native 表单行：放在 [ListPanel] 里的一行输入（labels 12/400 ink-2 在上，值 17/400 ink 在下）。
 * 聚焦时标签与光标用琥珀 tint；右侧可挂一个文字操作（如「获取验证码」）。
 */
@Composable
internal fun NativeFieldRow(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Default,
    onImeDone: () -> Unit = {},
    onFocusChanged: (Boolean) -> Unit = {},
    visualTransformation: VisualTransformation = VisualTransformation.None,
    textStyle: TextStyle = AppType.rowTitle,
    placeholder: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = AppType.caption,
                color = if (focused) Ink.accentText else Ink.ink2,
            )
            Spacer(Modifier.height(2.dp))
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                enabled = enabled,
                textStyle = textStyle.copy(
                    color = if (enabled) Ink.ink else Ink.ink2,
                    fontSize = 17.sp,
                    lineHeight = 22.sp,
                ),
                cursorBrush = SolidColor(Ink.tint),
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
                keyboardActions = KeyboardActions(onDone = { onImeDone() }),
                visualTransformation = visualTransformation,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged {
                        focused = it.isFocused
                        onFocusChanged(it.isFocused)
                    },
                decorationBox = { inner ->
                    Box {
                        if (value.isEmpty() && placeholder != null) {
                            Text(
                                placeholder,
                                style = textStyle.copy(
                                    fontSize = 17.sp,
                                    lineHeight = 22.sp,
                                    fontWeight = FontWeight.Normal,
                                ),
                                color = Ink.ink2,
                            )
                        }
                        inner()
                    }
                },
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            trailing()
        }
    }
}

/** 单行表单面板：把 [NativeFieldRow] 包进一块 24 圆角玻璃面板，给不跟别的行成组的输入用。 */
@Composable
internal fun NativeFieldPanel(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Default,
    onImeDone: () -> Unit = {},
    onFocusChanged: (Boolean) -> Unit = {},
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailing: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .glass(AppRadius.Tile, raised = true),
    ) {
        NativeFieldRow(
            value = value,
            onValueChange = onValueChange,
            label = label,
            enabled = enabled,
            keyboardType = keyboardType,
            imeAction = imeAction,
            onImeDone = onImeDone,
            onFocusChanged = onFocusChanged,
            visualTransformation = visualTransformation,
            trailing = trailing,
        )
    }
}

/**
 * 多行编辑器面板：24 圆角玻璃 + 等宽字体（抓包凭据 / Cookie / YAML 这类逐字符内容）。
 * 等宽字体是功能例外：对齐和辨认等号、分号需要它。
 */
@Composable
internal fun NativeEditorPanel(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    minLines: Int = 4,
    maxLines: Int = 10,
) {
    val mono = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        color = Ink.ink,
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .glass(AppRadius.Tile, raised = true)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            textStyle = mono,
            cursorBrush = SolidColor(Ink.tint),
            minLines = minLines,
            maxLines = maxLines,
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) {
                        Text(placeholder, style = mono.copy(color = Ink.ink2))
                    }
                    inner()
                }
            },
        )
    }
}

/* ------------------------------------------------------------------ 小图形 */
/** 细线 chevron：默认向右，[left] 向左。 */
@Composable
internal fun ChevronIcon(
    modifier: Modifier = Modifier,
    color: Color = Ink.ink2,
    strokeWidth: Dp = 1.8.dp,
    left: Boolean = false,
) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            if (left) {
                moveTo(w * 0.62f, h * 0.18f)
                lineTo(w * 0.34f, h * 0.50f)
                lineTo(w * 0.62f, h * 0.82f)
            } else {
                moveTo(w * 0.38f, h * 0.18f)
                lineTo(w * 0.66f, h * 0.50f)
                lineTo(w * 0.38f, h * 0.82f)
            }
        }
        drawPath(
            path,
            color = color,
            style = Stroke(width = strokeWidth.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
internal fun PlayGlyph(modifier: Modifier = Modifier, color: Color = Ink.ink2) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.28f, h * 0.16f)
            lineTo(w * 0.84f, h * 0.50f)
            lineTo(w * 0.28f, h * 0.84f)
            close()
        }
        drawPath(path, color = color, style = Stroke(width = 1.7.dp.toPx(), join = StrokeJoin.Round))
    }
}

@Composable
internal fun PlusGlyph(modifier: Modifier = Modifier, color: Color = Ink.ink) {
    Canvas(modifier) {
        val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        val w = size.width
        val h = size.height
        drawLine(color, Offset(w * 0.5f, h * 0.18f), Offset(w * 0.5f, h * 0.82f), stroke.width, StrokeCap.Round)
        drawLine(color, Offset(w * 0.18f, h * 0.5f), Offset(w * 0.82f, h * 0.5f), stroke.width, StrokeCap.Round)
    }
}

@Composable
internal fun GiftGlyph(modifier: Modifier = Modifier, color: Color = Ink.ink2) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.12f, h * 0.34f),
            size = Size(w * 0.76f, h * 0.54f),
            cornerRadius = CornerRadius(w * 0.08f),
            style = stroke,
        )
        drawLine(color, Offset(w * 0.08f, h * 0.34f), Offset(w * 0.92f, h * 0.34f), stroke.width, StrokeCap.Round)
        drawLine(color, Offset(w * 0.5f, h * 0.34f), Offset(w * 0.5f, h * 0.88f), stroke.width, StrokeCap.Round)
        val bow = Path().apply {
            moveTo(w * 0.5f, h * 0.34f)
            quadraticBezierTo(w * 0.28f, h * 0.10f, w * 0.36f, h * 0.26f)
            quadraticBezierTo(w * 0.42f, h * 0.34f, w * 0.5f, h * 0.34f)
            quadraticBezierTo(w * 0.72f, h * 0.10f, w * 0.64f, h * 0.26f)
            quadraticBezierTo(w * 0.58f, h * 0.34f, w * 0.5f, h * 0.34f)
        }
        drawPath(bow, color = color, style = stroke)
    }
}

@Composable
internal fun CalendarGlyph(modifier: Modifier = Modifier, color: Color = Ink.tint) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.12f, h * 0.2f),
            size = Size(w * 0.76f, h * 0.68f),
            cornerRadius = CornerRadius(w * 0.16f),
            style = stroke,
        )
        drawLine(color, Offset(w * 0.12f, h * 0.42f), Offset(w * 0.88f, h * 0.42f), stroke.width, StrokeCap.Round)
        drawLine(color, Offset(w * 0.32f, h * 0.08f), Offset(w * 0.32f, h * 0.28f), stroke.width, StrokeCap.Round)
        drawLine(color, Offset(w * 0.68f, h * 0.08f), Offset(w * 0.68f, h * 0.28f), stroke.width, StrokeCap.Round)
    }
}
