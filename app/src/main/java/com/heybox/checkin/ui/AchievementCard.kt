package com.heybox.checkin.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AchievementDef
import com.heybox.checkin.data.AchievementGroup
import com.heybox.checkin.data.AchievementState
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 五组低饱和分类色；只用于印章线稿、淡底和进度弧。 */
@Composable
internal fun AchievementGroup.tint(): Color {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.2f
    return when (this) {
        AchievementGroup.PERSIST -> Ink.accent
        AchievementGroup.PERFECT -> Ink.success
        AchievementGroup.EXPLORE -> if (dark) Color(0xFF8FB6D9) else Color(0xFF3F6E9E)
        AchievementGroup.HARVEST -> if (dark) Color(0xFFD3A15F) else Color(0xFF8A5A2B)
        AchievementGroup.SECRET -> if (dark) Color(0xFFB6A6D9) else Color(0xFF6B5A8E)
    }
}

/** 年度章的金色，跟随主题给两档。 */
@Composable
internal fun annualGold(): Color {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.2f
    return if (dark) Color(0xFFD3A957) else Color(0xFFB48634)
}

/**
 * 印章勋章：外环是边界/进度，内环是章面，中间手绘图形。
 * 所有尺寸按传入的 [size] 等比缩放，卡片、详情、胶囊共用一套。
 */
@Composable
internal fun AchievementSeal(
    state: AchievementState,
    size: Dp = 56.dp,
    showCheck: Boolean = true,
) {
    val tint = state.def.group.tint()
    val raised = Ink.raised
    val line = Ink.line
    val success = Ink.success
    val surface = Ink.surface
    val fraction = if (state.def.target <= 0) 0f
    else (state.progress.toFloat() / state.def.target).coerceIn(0f, 1f)
    val hidden = state.def.hidden && !state.unlocked
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val radius = this.size.minDimension / 2f
            val border = 1.8.dp.toPx()
            if (state.unlocked) {
                drawCircle(tint.copy(alpha = 0.12f), radius = radius)
                drawCircle(tint, radius = radius - border / 2f, style = Stroke(border))
                drawCircle(
                    tint.copy(alpha = 0.48f),
                    radius = radius - 4.5.dp.toPx(),
                    style = Stroke(1.dp.toPx()),
                )
            } else {
                drawCircle(raised, radius = radius)
                drawCircle(
                    line,
                    radius = radius - border / 2f,
                    style = Stroke(
                        width = 1.4.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(
                            floatArrayOf(3.4.dp.toPx(), 2.6.dp.toPx()),
                        ),
                    ),
                )
                drawCircle(
                    line.copy(alpha = 0.75f),
                    radius = radius - 4.5.dp.toPx(),
                    style = Stroke(1.dp.toPx()),
                )
                if (fraction > 0f) {
                    drawArc(
                        color = tint,
                        startAngle = -90f,
                        sweepAngle = 360f * fraction,
                        useCenter = false,
                        topLeft = androidx.compose.ui.geometry.Offset.Zero,
                        size = this.size,
                        style = Stroke(2.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            }
        }
        if (hidden) {
            Text(
                "?",
                color = Ink.muted,
                fontSize = (size.value * 0.38f).sp,
                fontWeight = FontWeight.Bold,
            )
        } else {
            AchievementGlyphIcon(
                glyph = state.def.glyph,
                color = if (state.unlocked) tint else Ink.muted.copy(alpha = 0.48f),
                modifier = Modifier.size(size * 0.48f),
            )
        }
        if (showCheck && state.unlocked) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(size * 0.27f)
                    .clip(CircleShape)
                    .background(success)
                    .border(1.5.dp, surface, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                // 对勾要跟着明暗主题反色：深色主题的成功色是亮绿，白对勾对比度不够
                val checkColor = Ink.onInk
                Canvas(Modifier.size(size * 0.13f)) {
                    val w = this.size.width
                    val h = this.size.height
                    drawLine(
                        color = checkColor,
                        start = androidx.compose.ui.geometry.Offset(0f, h * 0.55f),
                        end = androidx.compose.ui.geometry.Offset(w * 0.42f, h),
                        strokeWidth = 1.8.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = checkColor,
                        start = androidx.compose.ui.geometry.Offset(w * 0.42f, h),
                        end = androidx.compose.ui.geometry.Offset(w, h * 0.18f),
                        strokeWidth = 1.8.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
    }
}

/** 收藏卡：纸卡表面 + 顶部色线 + 圆形凹槽 + 名称/条件/进度。 */
@Composable
internal fun AchievementCard(
    state: AchievementState,
    index: Int,
    isNew: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val tint = state.def.group.tint()
    val hidden = state.def.hidden && !state.unlocked
    val title = if (hidden) "???" else state.def.title
    val description = if (hidden) "隐藏成就" else state.def.description
    val fraction = if (state.unlocked) 1f
    else if (state.def.target <= 0) 0f
    else (state.progress.toFloat() / state.def.target).coerceIn(0f, 1f)
    val status = when {
        state.unlocked -> "已解锁"
        hidden -> "隐藏"
        state.progress > 0 -> "${state.progress} / ${state.def.target}"
        else -> "未开始"
    }
    val dateText = if (state.unlocked) formatAchievementDate(state.achievedAt) else null
    val source = remember { MutableInteractionSource() }

    Column(
        modifier = modifier
            .pressScale(source, pressedScale = 0.97f)
            .clip(RoundedCornerShape(18.dp))
            .background(
                Brush.verticalGradient(
                    listOf(
                        MaterialTheme.colorScheme.surface,
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f),
                    ),
                ),
            )
            .drawBehind {
                drawRect(
                    color = tint.copy(alpha = 0.55f),
                    size = Size(size.width, 2.dp.toPx()),
                )
            }
            .border(1.dp, Ink.line.copy(alpha = 0.85f), RoundedCornerShape(18.dp))
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .padding(11.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(5.dp).clip(CircleShape).background(tint))
            Spacer(Modifier.width(5.dp))
            Text(
                text = state.def.group.label,
                color = Ink.muted,
                fontSize = 8.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.6.sp,
            )
            Spacer(Modifier.weight(1f))
            // 「新解锁」小点与编号共用同一行高度：点不占字高，
            // 直接换成一个 6dp 的盒子会让这张卡比同排矮一截。
            Box(contentAlignment = Alignment.CenterEnd) {
                Text(
                    text = "No.${(index + 1).toString().padStart(2, '0')}",
                    color = if (isNew) Color.Transparent else Ink.muted.copy(alpha = 0.78f),
                    fontSize = 8.sp,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                )
                if (isNew) {
                    Box(
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(Ink.accent)
                            .border(1.5.dp, Ink.surface, CircleShape),
                    )
                }
            }
        }
        Spacer(Modifier.height(3.dp))
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(
                            MaterialTheme.colorScheme.surface,
                            Ink.raised,
                        ),
                    ),
                )
                .border(1.dp, Ink.line.copy(alpha = 0.55f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            AchievementSeal(state = state, size = 56.dp)
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = title,
            color = if (state.unlocked) Ink.ink else Ink.muted,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Text(
            text = description,
            color = Ink.muted,
            fontSize = 9.sp,
            lineHeight = 12.sp,
            maxLines = 2,
            minLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.heightIn(min = 24.dp),
        )
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(3.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Ink.raised),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction)
                        .height(3.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (state.unlocked) tint else tint.copy(alpha = 0.55f)),
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = status,
                style = NumberTiny,
                color = if (state.unlocked) Ink.success else Ink.muted,
                fontSize = 8.sp,
                maxLines = 1,
            )
        }
        // 日期行始终占位：未解锁卡没有日期，但也要留出这一行，
        // 否则同一排卡片会一高一矮（已解锁的比未解锁的多一行）。
        Spacer(Modifier.height(2.dp))
        Text(
            text = dateText ?: "\u00A0",
            color = if (dateText != null) Ink.muted else Color.Transparent,
            fontSize = 8.sp,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
        )
    }
}

/** 记录页顶部的成就墙入口：两枚迷你卡叠放 + 收集进度。 */
@Composable
internal fun AchievementEntryCard(
    unlocked: Int,
    total: Int,
    latest: AchievementDef?,
    hasNew: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val displayDef = latest ?: com.heybox.checkin.data.ACHIEVEMENTS.firstOrNull()
    // latest 从 null 异步变成某个成就时，displayDef 可能仍是同一个（如 first）；
    // 必须把 latest 也当输入，否则会停在首次的「未解锁」状态
    val latestState = remember(displayDef, latest) {
        displayDef?.let { def ->
            if (latest != null && def.id == latest.id) AchievementState(def, def.target, true, null)
            else AchievementState(def, 0, false, null)
        }
    }
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .pressScale(source, pressedScale = 0.975f)
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(
                Brush.horizontalGradient(
                    listOf(
                        Ink.accent.copy(alpha = 0.07f),
                        MaterialTheme.colorScheme.surface,
                    ),
                ),
            )
            .border(
                1.dp,
                Ink.accent.copy(alpha = 0.22f),
                RoundedCornerShape(20.dp),
            )
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                if (latestState != null) {
                    Box(
                        Modifier
                            .size(38.dp)
                            .graphicsLayer { rotationZ = -9f }
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(1.dp, Ink.line, RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        AchievementSeal(latestState, size = 28.dp, showCheck = false)
                    }
                    Box(
                        Modifier
                            .size(38.dp)
                            .offset(x = 3.dp, y = 1.dp)
                            .graphicsLayer { rotationZ = 7f }
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(1.dp, Ink.line, RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        AchievementSeal(latestState, size = 28.dp)
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "成就墙",
                    color = Ink.ink,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = buildString {
                        append("已收集 ")
                        append(unlocked)
                        append(" / ")
                        append(total)
                        append(" 张勋章卡")
                        if (latest != null) {
                            append(" · 最近解锁「")
                            append(latest.title)
                            append("」")
                        }
                    },
                    color = Ink.muted,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text("›", color = Ink.muted, fontSize = 20.sp)
        }
        if (hasNew) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(Ink.accent)
                    .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape),
            )
        }
    }
}

internal fun formatAchievementDate(at: Long?): String? {
    if (at == null || at <= 0L) return null
    return runCatching {
        SimpleDateFormat("yyyy.MM.dd", Locale.CHINA).format(Date(at))
    }.getOrNull()
}
