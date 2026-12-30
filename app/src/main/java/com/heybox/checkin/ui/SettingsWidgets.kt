package com.heybox.checkin.ui

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.CheckItem
import com.heybox.checkin.data.runSelfCheck
import com.heybox.checkin.data.selfCheckText
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberSmall
import com.heybox.checkin.ui.theme.glass
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember



/* ------------------------------------------------------------------ 通用组件 */

@Composable
internal fun GroupLabel(text: String, first: Boolean = false) {
    Spacer(Modifier.height(if (first) 18.dp else 20.dp))
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = Ink.muted,
        modifier = Modifier.padding(start = 2.dp, bottom = 8.dp),
    )
}

@Composable
internal fun Card(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .glass(24.dp)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        content = content,
    )
}

@Composable
internal fun switchColors() = SwitchDefaults.colors(
    checkedThumbColor = Ink.onAccent,
    checkedTrackColor = Ink.accent,
    uncheckedThumbColor = Ink.muted,
    uncheckedTrackColor = Ink.raised,
    uncheckedBorderColor = Ink.line,
)

/** 一个开关行：标题 + 一句可省的说明，说明写「关掉会怎样」而不重复标题。 */
@Composable
internal fun ToggleRow(
    title: String,
    note: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Ink.ink)
            if (note != null) {
                Spacer(Modifier.height(3.dp))
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.5.sp,
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = switchColors(),
            modifier = Modifier.semantics { contentDescription = title },
        )
    }
}

/**
 * 一行一个权限/开关：图标同时表达「是哪一项」和「当前状态」，
 * 没就绪时整行可点，就绪了就不再挂一句「已就绪」。
 */
@Composable
internal fun PermissionRow(
    name: String,
    ok: Boolean?,
    glyph: PermGlyph,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.975f)
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = source,
                enabled = ok != true,
                onClick = onClick,
            )
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PermIcon(glyph, ok)
        Spacer(Modifier.width(12.dp))
        Text(
            name,
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.ink,
            modifier = Modifier.weight(1f),
        )
        if (ok != true) {
            Text(
                "›",
                style = MaterialTheme.typography.titleMedium,
                color = Ink.accent,
                fontSize = 16.sp,
            )
        }
    }
}

@Composable
internal fun ChevronRow(
    text: String,
    glyph: RowGlyph? = null,
    note: String? = null,
    status: String? = null,
    /** 右对齐的小标签：CSV / JSON 这类格式，用它代替一句解释。 */
    tag: String? = null,
    onClick: () -> Unit,
) {
    val muted = Ink.muted
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.975f)
            // 这是一行可点的入口：屏幕阅读器要念得出「按钮」
            .clickable(interactionSource = source, onClick = onClick, role = Role.Button)
            .padding(vertical = 13.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            if (glyph != null) {
                RowIcon(glyph)
                Spacer(Modifier.width(12.dp))
            }
            Column {
                Text(text, style = MaterialTheme.typography.titleMedium, color = Ink.ink)
                if (note != null) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        note,
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.muted,
                        fontSize = 11.5.sp,
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (tag != null) {
                Text(
                    tag,
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 10.5.sp,
                )
                Spacer(Modifier.width(8.dp))
            }
            if (status != null) {
                Text(status, style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 12.sp)
                Spacer(Modifier.width(8.dp))
            }
            Canvas(Modifier.size(8.dp, 13.dp)) {
                val path = Path().apply {
                    moveTo(size.width * 0.2f, size.height * 0.12f)
                    lineTo(size.width * 0.8f, size.height * 0.5f)
                    lineTo(size.width * 0.2f, size.height * 0.88f)
                }
                drawPath(
                    path,
                    color = muted,
                    style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
    }
}

@Composable
internal fun SegmentedOption(text: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val scale = rememberMotionScale()
    val source = remember { MutableInteractionSource() }
    val bg by animateColorAsState(
        if (selected) Ink.surface else Color.Transparent,
        MotionToken.Control.spec(scale),
        label = "segmentedOption",
    )
    Box(
        modifier = modifier
            .heightIn(min = 34.dp)
            .pressScale(source, pressedScale = 0.96f)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            // 用 selectable 而不是 clickable：屏幕阅读器要能念出「已选中」
            .selectable(
                selected = selected,
                interactionSource = source,
                indication = LocalIndication.current,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = if (selected) Ink.ink else Ink.muted,
            fontSize = 13.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

@Composable
internal fun HourStepper(
    label: String,
    hour: Int,
    canDec: Boolean,
    canInc: Boolean,
    modifier: Modifier = Modifier,
    onChange: (Int) -> Unit,
) {
    Row(
        modifier = modifier
            .background(Ink.raised, RoundedCornerShape(14.dp))
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        StepButton("−", canDec) { onChange(hour - 1) }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            SpringStepValue(
                value = hourLabel(hour),
                style = NumberSmall,
                color = Ink.ink,
                fontSize = 14.sp,
                modifier = Modifier.heightIn(min = 20.dp),
            )
            Text(label, style = MaterialTheme.typography.labelSmall, color = Ink.muted, fontSize = 9.sp)
        }
        StepButton("+", canInc) { onChange(hour + 1) }
    }
}

@Composable
private fun StepButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    // 外层 48dp 可点区，里面仍是 30dp 的小方块，视觉尺寸不变
    Box(
        modifier = Modifier
            .size(48.dp)
            .pressScale(source, pressedScale = 0.90f, enabled = enabled)
            .clickable(
                interactionSource = source,
                enabled = enabled,
                onClick = onClick,
                role = Role.Button,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(if (enabled) Ink.surface else Ink.raised),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text,
                style = NumberSmall,
                color = if (enabled) Ink.ink else Ink.muted.copy(alpha = 0.5f),
            )
        }
    }
}

/* ------------------------------------------------------------------ 图标 */

internal enum class PermGlyph { Bell, Battery, Alarm, Power }

/**
 * 入口行的图形。
 *
 * 规矩有三条：
 * 1. **对勾不在这儿**——它只表示「已完成 / 已就绪」，是状态不是入口；
 * 2. **图标只说动作或对象**，跨页同一个动作必须是同一个图形；
 * 3. 状态用颜色表达，不靠换一个图标。
 */
internal enum class RowGlyph {
    Info,
    Export,
    Import,
    Table,
    Exit,
    Account,
    /** 保活向导：盾。 */
    Shield,
    /** 奖励对账：天平。 */
    Scale,
    /** 运行状态：脉冲。 */
    Pulse,
    /** 运行自检：放大镜。 */
    Search,
    /** 快捷设置磁贴：2×2 方块。 */
    Tiles,
    /** 常见问题：问号。 */
    Question,
    /** 数据与备份：箱子。 */
    Box,
    /** 换机迁移：手机 + 箭头。 */
    Migration,
    /** 扫码接收：取景框。 */
    Scanner,
    /** 文档：月报。 */
    Document,
    /** 奖章：成就与年度报告。 */
    Award,
    /** 柱状图：今日收益。 */
    Chart,
    /** 加号：添加平台。 */
    Plus,
    /** 信封：收件箱。 */
    Inbox,
    /** 齿轮：设置。 */
    Settings,
}

/** 低频入口网格里的一项。 */
internal data class EntryItem(val id: String, val text: String, val glyph: RowGlyph)

@Composable
internal fun RowIcon(glyph: RowGlyph, iconSize: androidx.compose.ui.unit.Dp = 18.dp) {
    val color = Ink.muted
    Canvas(Modifier.size(iconSize)) {
        val stroke = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height
        when (glyph) {
            RowGlyph.Info -> {
                drawCircle(color, radius = w * 0.34f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
                drawCircle(color, radius = w * 0.045f, center = Offset(w * 0.5f, h * 0.36f))
                drawLine(color, Offset(w * 0.5f, h * 0.48f), Offset(w * 0.5f, h * 0.66f), 1.5.dp.toPx(), StrokeCap.Round)
            }

            RowGlyph.Export -> {
                drawLine(color, Offset(w * 0.5f, h * 0.72f), Offset(w * 0.5f, h * 0.26f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.36f, h * 0.4f), Offset(w * 0.5f, h * 0.26f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.64f, h * 0.4f), Offset(w * 0.5f, h * 0.26f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.24f, h * 0.82f), Offset(w * 0.76f, h * 0.82f), 1.5.dp.toPx(), StrokeCap.Round)
            }

            RowGlyph.Import -> {
                drawLine(color, Offset(w * 0.5f, h * 0.26f), Offset(w * 0.5f, h * 0.72f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.36f, h * 0.58f), Offset(w * 0.5f, h * 0.72f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.64f, h * 0.58f), Offset(w * 0.5f, h * 0.72f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.24f, h * 0.86f), Offset(w * 0.76f, h * 0.86f), 1.5.dp.toPx(), StrokeCap.Round)
            }

            RowGlyph.Table -> {
                // 表格：外框 + 两条横线，和「导出配置」的箭头区分开
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.18f, h * 0.24f),
                    size = Size(w * 0.64f, h * 0.52f),
                    cornerRadius = CornerRadius(w * 0.06f),
                    style = stroke,
                )
                drawLine(color, Offset(w * 0.18f, h * 0.42f), Offset(w * 0.82f, h * 0.42f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.18f, h * 0.58f), Offset(w * 0.82f, h * 0.58f), 1.5.dp.toPx(), StrokeCap.Round)
            }

            RowGlyph.Exit -> {
                // 门 + 向外的箭头，和「自启动」的电源符号区分开
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.16f, h * 0.22f),
                    size = Size(w * 0.36f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.06f),
                    style = stroke,
                )
                drawLine(color, Offset(w * 0.46f, h * 0.5f), Offset(w * 0.84f, h * 0.5f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.72f, h * 0.36f), Offset(w * 0.86f, h * 0.5f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.72f, h * 0.64f), Offset(w * 0.86f, h * 0.5f), 1.5.dp.toPx(), StrokeCap.Round)
            }

            RowGlyph.Account -> {
                // 头 + 肩膀：账号与登录
                drawCircle(color, radius = w * 0.15f, center = Offset(w * 0.5f, h * 0.31f), style = stroke)
                drawArc(
                    color = color,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(w * 0.24f, h * 0.52f),
                    size = Size(w * 0.52f, h * 0.42f),
                    style = stroke,
                )
            }

            RowGlyph.Shield -> {
                // 盾：护住后台不被系统清掉
                val path = Path().apply {
                    moveTo(w * 0.5f, h * 0.13f)
                    lineTo(w * 0.79f, h * 0.23f)
                    lineTo(w * 0.79f, h * 0.47f)
                    cubicTo(w * 0.79f, h * 0.63f, w * 0.67f, h * 0.78f, w * 0.5f, h * 0.84f)
                    cubicTo(w * 0.33f, h * 0.78f, w * 0.21f, h * 0.63f, w * 0.21f, h * 0.47f)
                    lineTo(w * 0.21f, h * 0.23f)
                    close()
                }
                drawPath(path, color, style = stroke)
            }

            RowGlyph.Scale -> {
                // 天平：两个秤盘比一比，奖励到底到没到
                drawLine(color, Offset(w * 0.5f, h * 0.17f), Offset(w * 0.5f, h * 0.79f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.21f, h * 0.29f), Offset(w * 0.79f, h * 0.29f), 1.5.dp.toPx(), StrokeCap.Round)
                drawPath(
                    Path().apply {
                        moveTo(w * 0.21f, h * 0.29f)
                        lineTo(w * 0.08f, h * 0.54f)
                        lineTo(w * 0.33f, h * 0.54f)
                        close()
                    },
                    color,
                    style = stroke,
                )
                drawPath(
                    Path().apply {
                        moveTo(w * 0.79f, h * 0.29f)
                        lineTo(w * 0.67f, h * 0.54f)
                        lineTo(w * 0.92f, h * 0.54f)
                        close()
                    },
                    color,
                    style = stroke,
                )
                drawLine(color, Offset(w * 0.38f, h * 0.79f), Offset(w * 0.62f, h * 0.79f), 1.5.dp.toPx(), StrokeCap.Round)
            }

            RowGlyph.Pulse -> {
                // 脉冲：跑没跑、跑得怎么样
                val path = Path().apply {
                    moveTo(w * 0.08f, h * 0.5f)
                    lineTo(w * 0.25f, h * 0.5f)
                    lineTo(w * 0.38f, h * 0.17f)
                    lineTo(w * 0.54f, h * 0.83f)
                    lineTo(w * 0.67f, h * 0.5f)
                    lineTo(w * 0.92f, h * 0.5f)
                }
                drawPath(path, color, style = stroke)
            }

            RowGlyph.Search -> {
                // 放大镜 + 勾：自己查一遍
                drawCircle(color, radius = w * 0.27f, center = Offset(w * 0.45f, h * 0.45f), style = stroke)
                drawLine(color, Offset(w * 0.66f, h * 0.66f), Offset(w * 0.85f, h * 0.85f), 1.5.dp.toPx(), StrokeCap.Round)
                drawPath(
                    Path().apply {
                        moveTo(w * 0.36f, h * 0.46f)
                        lineTo(w * 0.43f, h * 0.53f)
                        lineTo(w * 0.55f, h * 0.39f)
                    },
                    color,
                    style = stroke,
                )
            }

            RowGlyph.Tiles -> {
                // 2×2 方块：快捷设置里的磁贴
                val r = CornerRadius(w * 0.08f)
                listOf(
                    Offset(w * 0.17f, h * 0.17f),
                    Offset(w * 0.56f, h * 0.17f),
                    Offset(w * 0.17f, h * 0.56f),
                    Offset(w * 0.56f, h * 0.56f),
                ).forEach { topLeft ->
                    drawRoundRect(
                        color = color,
                        topLeft = topLeft,
                        size = Size(w * 0.27f, h * 0.27f),
                        cornerRadius = r,
                        style = stroke,
                    )
                }
            }

            RowGlyph.Question -> {
                // 问号：常见问题
                drawCircle(color, radius = w * 0.35f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
                drawArc(
                    color = color,
                    startAngle = 195f,
                    sweepAngle = 245f,
                    useCenter = false,
                    topLeft = Offset(w * 0.40f, h * 0.30f),
                    size = Size(w * 0.20f, h * 0.20f),
                    style = stroke,
                )
                drawLine(color, Offset(w * 0.5f, h * 0.49f), Offset(w * 0.5f, h * 0.56f), 1.5.dp.toPx(), StrokeCap.Round)
                drawCircle(color, radius = w * 0.025f, center = Offset(w * 0.5f, h * 0.65f))
            }

            RowGlyph.Box -> {
                // 箱子：数据与备份
                val path = Path().apply {
                    moveTo(w * 0.13f, h * 0.35f)
                    lineTo(w * 0.29f, h * 0.17f)
                    lineTo(w * 0.71f, h * 0.17f)
                    lineTo(w * 0.87f, h * 0.35f)
                    lineTo(w * 0.87f, h * 0.83f)
                    lineTo(w * 0.13f, h * 0.83f)
                    close()
                }
                drawPath(path, color, style = stroke)
                drawLine(color, Offset(w * 0.13f, h * 0.35f), Offset(w * 0.87f, h * 0.35f), 1.5.dp.toPx(), StrokeCap.Round)
            }

            RowGlyph.Migration -> {
                // 手机 + 箭头：这台传到那台
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.13f, h * 0.29f),
                    size = Size(w * 0.42f, h * 0.42f),
                    cornerRadius = CornerRadius(w * 0.07f),
                    style = stroke,
                )
                drawLine(color, Offset(w * 0.34f, h * 0.5f), Offset(w * 0.87f, h * 0.5f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.75f, h * 0.38f), Offset(w * 0.87f, h * 0.5f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.75f, h * 0.62f), Offset(w * 0.87f, h * 0.5f), 1.5.dp.toPx(), StrokeCap.Round)
            }

            RowGlyph.Scanner -> {
                // 取景框：扫码接收
                drawLine(color, Offset(w * 0.17f, h * 0.3f), Offset(w * 0.17f, h * 0.17f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.17f, h * 0.17f), Offset(w * 0.3f, h * 0.17f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.7f, h * 0.17f), Offset(w * 0.83f, h * 0.17f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.83f, h * 0.17f), Offset(w * 0.83f, h * 0.3f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.83f, h * 0.7f), Offset(w * 0.83f, h * 0.83f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.83f, h * 0.83f), Offset(w * 0.7f, h * 0.83f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.3f, h * 0.83f), Offset(w * 0.17f, h * 0.83f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.17f, h * 0.83f), Offset(w * 0.17f, h * 0.7f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.17f, h * 0.5f), Offset(w * 0.83f, h * 0.5f), 1.5.dp.toPx(), StrokeCap.Round)
            }

            RowGlyph.Document -> {
                // 文档：月报
                val path = Path().apply {
                    moveTo(w * 0.25f, h * 0.125f)
                    lineTo(w * 0.583f, h * 0.125f)
                    lineTo(w * 0.75f, h * 0.292f)
                    lineTo(w * 0.75f, h * 0.875f)
                    lineTo(w * 0.25f, h * 0.875f)
                    close()
                }
                drawPath(path, color, style = stroke)
                drawLine(color, Offset(w * 0.583f, h * 0.125f), Offset(w * 0.583f, h * 0.292f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.583f, h * 0.292f), Offset(w * 0.75f, h * 0.292f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.375f, h * 0.5f), Offset(w * 0.625f, h * 0.5f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.375f, h * 0.667f), Offset(w * 0.583f, h * 0.667f), 1.5.dp.toPx(), StrokeCap.Round)
            }

            RowGlyph.Award -> {
                // 奖章：圆章 + 两条绶带
                drawCircle(color, radius = w * 0.25f, center = Offset(w * 0.5f, h * 0.37f), style = stroke)
                drawLine(color, Offset(w * 0.38f, h * 0.58f), Offset(w * 0.31f, h * 0.87f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.62f, h * 0.58f), Offset(w * 0.69f, h * 0.87f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.31f, h * 0.87f), Offset(w * 0.5f, h * 0.75f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.69f, h * 0.87f), Offset(w * 0.5f, h * 0.75f), 1.5.dp.toPx(), StrokeCap.Round)
            }

            RowGlyph.Chart -> {
                // 柱状图：今日收益
                drawLine(color, Offset(w * 0.17f, h * 0.17f), Offset(w * 0.17f, h * 0.83f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.17f, h * 0.83f), Offset(w * 0.86f, h * 0.83f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.34f, h * 0.67f), Offset(w * 0.34f, h * 0.53f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.5f, h * 0.67f), Offset(w * 0.5f, h * 0.35f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.66f, h * 0.67f), Offset(w * 0.66f, h * 0.44f), 1.5.dp.toPx(), StrokeCap.Round)
            }

            RowGlyph.Plus -> {
                drawLine(color, Offset(w * 0.5f, h * 0.2f), Offset(w * 0.5f, h * 0.8f), 1.6.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.2f, h * 0.5f), Offset(w * 0.8f, h * 0.5f), 1.6.dp.toPx(), StrokeCap.Round)
            }

            RowGlyph.Inbox -> {
                // 信封：收件箱
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.13f, h * 0.24f),
                    size = Size(w * 0.74f, h * 0.52f),
                    cornerRadius = CornerRadius(w * 0.08f),
                    style = stroke,
                )
                drawLine(color, Offset(w * 0.17f, h * 0.3f), Offset(w * 0.5f, h * 0.55f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.5f, h * 0.55f), Offset(w * 0.83f, h * 0.3f), 1.5.dp.toPx(), StrokeCap.Round)
            }

            RowGlyph.Settings -> {
                // 齿轮：设置
                drawCircle(color, radius = w * 0.13f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
                drawCircle(color, radius = w * 0.31f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
                listOf(0f, 90f, 180f, 270f).forEach { angle ->
                    val rad = angle * kotlin.math.PI.toFloat() / 180f
                    drawLine(
                        color,
                        Offset(w * 0.5f + kotlin.math.cos(rad) * w * 0.31f, h * 0.5f + kotlin.math.sin(rad) * h * 0.31f),
                        Offset(w * 0.5f + kotlin.math.cos(rad) * w * 0.42f, h * 0.5f + kotlin.math.sin(rad) * h * 0.42f),
                        1.5.dp.toPx(),
                        StrokeCap.Round,
                    )
                }
            }
        }
    }
}

/**
 * 低频入口的 2×2 网格。
 *
 * 四个入口各占一整行、再各配一张单行卡，页面就碎了；
 * 收成一张网格，高度省掉一半，入口之间的关系也一眼看得出是同一类。
 */
@Composable
internal fun EntryGrid(items: List<EntryItem>, onClick: (EntryItem) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEach { item ->
                    EntryTile(
                        item = item,
                        modifier = Modifier.weight(1f),
                        onClick = { onClick(item) },
                    )
                }
                if (pair.size < 2) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun EntryTile(
    item: EntryItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .pressScale(source, pressedScale = 0.97f)
            .clip(RoundedCornerShape(18.dp))
            .clickable(interactionSource = source, onClick = onClick, role = Role.Button)
            .glass(18.dp)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowIcon(item.glyph, iconSize = 16.dp)
        Spacer(Modifier.width(10.dp))
        Text(
            item.text,
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.ink,
            fontSize = 13.sp,
            maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun PermIcon(glyph: PermGlyph, ok: Boolean?) {
    val color = when (ok) {
        true -> Ink.success
        false -> Ink.accent
        null -> Ink.muted
    }
    Canvas(Modifier.size(18.dp)) {
        val stroke = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height
        when (glyph) {
            PermGlyph.Bell -> {
                val bell = Path().apply {
                    moveTo(w * 0.2f, h * 0.68f)
                    cubicTo(w * 0.3f, h * 0.6f, w * 0.3f, h * 0.5f, w * 0.3f, h * 0.4f)
                    cubicTo(w * 0.3f, h * 0.2f, w * 0.7f, h * 0.2f, w * 0.7f, h * 0.4f)
                    cubicTo(w * 0.7f, h * 0.5f, w * 0.7f, h * 0.6f, w * 0.8f, h * 0.68f)
                    close()
                }
                drawPath(bell, color, style = stroke)
                drawCircle(color, radius = w * 0.055f, center = Offset(w * 0.5f, h * 0.8f))
            }

            PermGlyph.Battery -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.12f, h * 0.3f),
                    size = Size(w * 0.66f, h * 0.4f),
                    cornerRadius = CornerRadius(w * 0.09f),
                    style = stroke,
                )
                drawLine(color, Offset(w * 0.84f, h * 0.42f), Offset(w * 0.84f, h * 0.58f), 2.dp.toPx(), StrokeCap.Round)
                val bolt = Path().apply {
                    moveTo(w * 0.5f, h * 0.34f)
                    lineTo(w * 0.4f, h * 0.5f)
                    lineTo(w * 0.5f, h * 0.5f)
                    lineTo(w * 0.44f, h * 0.66f)
                }
                drawPath(bolt, color, style = stroke)
            }

            PermGlyph.Alarm -> {
                drawCircle(color, radius = w * 0.31f, center = Offset(w * 0.5f, h * 0.55f), style = stroke)
                drawLine(color, Offset(w * 0.5f, h * 0.4f), Offset(w * 0.5f, h * 0.55f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.5f, h * 0.55f), Offset(w * 0.6f, h * 0.61f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.28f, h * 0.16f), Offset(w * 0.37f, h * 0.25f), 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.72f, h * 0.16f), Offset(w * 0.63f, h * 0.25f), 1.5.dp.toPx(), StrokeCap.Round)
            }

            PermGlyph.Power -> {
                drawArc(
                    color = color,
                    startAngle = -60f,
                    sweepAngle = 300f,
                    useCenter = false,
                    topLeft = Offset(w * 0.18f, h * 0.24f),
                    size = Size(w * 0.64f, h * 0.64f),
                    style = stroke,
                )
                drawLine(color, Offset(w * 0.5f, h * 0.12f), Offset(w * 0.5f, h * 0.46f), 1.5.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}

/* ------------------------------------------------------------------ 对话框 */

/** 设置页的「运行自检」：把「某天没跑」可能的原因一次查完，结果可复制给维护者。 */
@Composable
internal fun SelfCheckDialog(context: Context, onClose: () -> Unit) {
    var items by remember { mutableStateOf<List<CheckItem>?>(null) }
    LaunchedEffect(Unit) { items = runSelfCheck(context) }

    GlassDialog(onDismissRequest = onClose, scrollable = true) {
        DialogTitle("运行自检")
        Spacer(Modifier.height(10.dp))
        val current = items
        if (current == null) {
            DialogBody("正在检查权限、闹钟与网络…")
        } else {
            Column(
                modifier = Modifier
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                current.forEach { item ->
                    Row(verticalAlignment = Alignment.Top) {
                        Text(
                            if (item.ok) "✓" else "✕",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (item.ok) Ink.success else Ink.error,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.width(22.dp),
                        )
                        Column {
                            Text(item.label, style = MaterialTheme.typography.bodyMedium, color = Ink.ink)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                item.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.muted,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                }
            }
            // 这一项系统不给接口，探测不到；放在列表外当说明，免得设过的人一直看到「没过」
            Spacer(Modifier.height(10.dp))
            Text(
                "自启动与最近任务锁定无法自动检测，请在系统设置里按机型手动确认。",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 10.8.sp,
                lineHeight = 15.sp,
            )
        }
        DialogActions(
            primary = "复制结果",
            onPrimary = {
                items?.let { copyText(context, "盒签自检", selfCheckText(it)) }
                onClose()
            },
            secondary = "关闭",
            onSecondary = onClose,
            primaryEnabled = items != null,
        )
    }
}

/** 首次进首页时的权限提醒：缺哪项、为什么缺了会出问题。 */
@Composable
internal fun PermissionHelpDialog(
    permissions: Permissions,
    onGoSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val missing = buildList {
        if (!permissions.notify) add("通知权限" to "签到结果和失败提醒会收不到")
        if (!permissions.battery) add("忽略电池优化" to "后台执行可能被系统清理")
        if (!permissions.exactAlarm) add("精确闹钟" to "定时触发时间可能不准")
    }
    // 用户在设置里补齐后（回到 App 会重新读权限），这个提示自己消失
    if (missing.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    GlassDialog(onDismissRequest = onDismiss) {
        DialogTitle("还有 ${missing.size} 项没开")
        Spacer(Modifier.height(10.dp))
        DialogBody(
            "缺了这些，签到可能漏掉或提醒不到：\n\n" +
                missing.joinToString("\n") { "· ${it.first}：${it.second}" } +
                "\n\n自启动需按机型在系统设置里手动开启。",
        )
        DialogActions(primary = "去设置", onPrimary = onGoSettings, secondary = "稍后", onSecondary = onDismiss)
    }
}
