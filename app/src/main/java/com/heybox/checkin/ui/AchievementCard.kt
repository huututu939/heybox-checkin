package com.heybox.checkin.ui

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
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AchievementDef
import com.heybox.checkin.data.AchievementGlyph
import com.heybox.checkin.data.AchievementGroup
import com.heybox.checkin.data.AchievementRarity
import com.heybox.checkin.data.AchievementState
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 六组分类色：Native 单色预算下收成 ink / tint 两档，靠图形与文案区分。 */
@Composable
internal fun AchievementGroup.tint(): Color {
    return when (this) {
        AchievementGroup.PERSIST -> Ink.tint
        AchievementGroup.PERFECT -> Ink.ink
        AchievementGroup.EXPLORE -> Ink.ink2
        AchievementGroup.HARVEST -> Ink.tint
        AchievementGroup.FUN -> Ink.tint
        AchievementGroup.SECRET -> Ink.ink2
    }
}

/** 稀有度药丸的文字/底色颜色：从普通到传说逐步升到 ink 与琥珀 tint。 */
@Composable
internal fun rarityTint(rarity: AchievementRarity): Color {
    return when (rarity) {
        AchievementRarity.COMMON -> Ink.ink2
        AchievementRarity.RARE -> Ink.ink2
        AchievementRarity.EPIC -> Ink.ink
        AchievementRarity.LEGEND -> Ink.accentText
    }
}

@Composable
internal fun RarityPill(
    rarity: AchievementRarity,
    hidden: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val label = if (hidden) "隐藏" else rarity.label
    val color = if (hidden) Ink.ink2 else rarityTint(rarity)
    val shape = RoundedCornerShape(percent = 50)
    Text(
        text = label,
        color = color,
        fontSize = 10.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Clip,
        modifier = modifier
            .clip(shape)
            .background(Ink.well)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** 年度章的主色：Native 琥珀 tint。 */
@Composable
internal fun annualGold(): Color = Ink.tint

private fun mix(a: Color, b: Color, t: Float): Color = lerp(a, b, t.coerceIn(0f, 1f))

/** 只在需要扫光时启动循环动画；否则返回固定 -1，卡墙上的 66 张卡不会各自跑动画。 */
@Composable
private fun rememberSweep(active: Boolean): State<Float> {
    if (!active) return remember { mutableStateOf(-1f) }
    val transition = rememberInfiniteTransition(label = "seal-sweep")
    return transition.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2800, easing = Motion.Ease),
            repeatMode = RepeatMode.Restart,
        ),
        label = "seal-sweep-progress",
    )
}

/**
 * 材质化勋章：外环与章面按稀有度换材质。
 *
 * 普通=珐琅压印，稀有=金属拉丝，史诗=金属浮雕+虹彩细边，传说=全息镭射。
 * 所有尺寸按传入的 [size] 等比缩放，卡片、详情、胶囊、庆祝共用一套。
 * 只有 [shine] 为 true（展示台/详情/庆祝）才跑扫光，卡墙默认静态。
 */
@Composable
internal fun AchievementSeal(
    state: AchievementState,
    size: Dp = 56.dp,
    showCheck: Boolean = true,
    shine: Boolean = false,
) {
    val def = state.def
    val tint = def.group.tint()
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.2f
    val raised = Ink.raised
    val line = Ink.line
    val success = Ink.success
    val surface = Ink.surface
    val white = Color.White
    // Canvas 里取不到 @Composable getter：Native 材质色先在外面取好
    val tintColor = Ink.tint
    val glowColor = Ink.glow
    val inkColor = Ink.ink
    val ink2Color = Ink.ink2
    val ink3Color = Ink.ink2
    val fraction = if (def.target <= 0) 0f
    else (state.progress.toFloat() / def.target).coerceIn(0f, 1f)
    val hidden = def.hidden && !state.unlocked
    val activeShine = shine && state.unlocked && def.rarity == AchievementRarity.LEGEND
    val sweep = rememberSweep(activeShine)
    val glyphColor = if (dark) mix(tint, white, 0.28f) else mix(tint, Color.Black, 0.18f)
    val faceLight = if (dark) Color(0xFF1E2225) else white

    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val radius = this.size.minDimension / 2f
            val border = 1.8.dp.toPx()
            if (state.unlocked) {
                when (def.rarity) {
                    AchievementRarity.COMMON -> {
                        drawCircle(
                            brush = Brush.radialGradient(
                                listOf(
                                    mix(tint, faceLight, if (dark) 0.42f else 0.82f),
                                    mix(tint, faceLight, if (dark) 0.62f else 0.64f),
                                ),
                                center = Offset(this.size.width * 0.34f, this.size.height * 0.26f),
                                radius = this.size.minDimension * 0.85f,
                            ),
                            radius = radius,
                        )
                        drawCircle(
                            color = mix(tint, line, 0.55f),
                            radius = radius - border / 2f,
                            style = Stroke(border),
                        )
                        drawCircle(
                            color = tint.copy(alpha = 0.48f),
                            radius = radius - 4.5.dp.toPx(),
                            style = Stroke(1.dp.toPx()),
                        )
                        drawArc(
                            color = white.copy(alpha = if (dark) 0.14f else 0.55f),
                            startAngle = 205f,
                            sweepAngle = 70f,
                            useCenter = false,
                            topLeft = Offset(radius * 0.28f, radius * 0.28f),
                            size = Size(radius * 1.44f, radius * 1.44f),
                            style = Stroke((border * 0.55f), cap = StrokeCap.Round),
                        )
                    }
                    AchievementRarity.RARE -> {
                        val steel = if (dark) ink2Color else mix(ink3Color, white, 0.55f)
                        val steelDeep = if (dark) mix(ink2Color, inkColor, 0.45f) else ink3Color
                        drawCircle(
                            brush = Brush.sweepGradient(
                                colors = listOf(steel, steelDeep, white, steelDeep, steel, steelDeep, steel),
                                center = Offset(this.size.width / 2f, this.size.height / 2f),
                            ),
                            radius = radius,
                        )
                        val face = radius - 3.4.dp.toPx()
                        drawCircle(
                            brush = Brush.linearGradient(
                                listOf(
                                    mix(tint, faceLight, if (dark) 0.45f else 0.82f),
                                    mix(tint, if (dark) mix(ink2Color, inkColor, 0.3f) else mix(ink3Color, white, 0.4f), 0.45f),
                                    mix(tint, faceLight, if (dark) 0.56f else 0.78f),
                                ),
                                start = Offset(0f, 0f),
                                end = Offset(this.size.width, this.size.height),
                            ),
                            radius = face,
                        )
                        // 拉丝细纹
                        val lineColor = white.copy(alpha = if (dark) 0.08f else 0.28f)
                        for (i in -2..2) {
                            val y = this.size.height * (0.5f + i * 0.12f)
                            drawLine(
                                color = lineColor,
                                start = Offset(this.size.width * 0.22f, y - this.size.height * 0.08f),
                                end = Offset(this.size.width * 0.78f, y + this.size.height * 0.08f),
                                strokeWidth = 0.8.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }
                        drawCircle(
                            color = tint.copy(alpha = 0.42f),
                            radius = radius - 5.2.dp.toPx(),
                            style = Stroke(1.dp.toPx()),
                        )
                        drawArc(
                            color = white.copy(alpha = if (dark) 0.18f else 0.5f),
                            startAngle = 210f,
                            sweepAngle = 65f,
                            useCenter = false,
                            topLeft = Offset(radius * 0.28f, radius * 0.28f),
                            size = Size(radius * 1.44f, radius * 1.44f),
                            style = Stroke(1.2.dp.toPx(), cap = StrokeCap.Round),
                        )
                    }
                    AchievementRarity.EPIC -> {
                        val iridescent = listOf(
                            glowColor, tintColor, mix(tintColor, white, 0.45f),
                            glowColor, tintColor, glowColor,
                        ).map { if (dark) mix(it, inkColor, 0.25f) else it }
                        drawCircle(
                            brush = Brush.sweepGradient(iridescent, Offset(this.size.width / 2f, this.size.height / 2f)),
                            radius = radius,
                        )
                        val face = radius - 3.4.dp.toPx()
                        drawCircle(
                            brush = Brush.radialGradient(
                                listOf(
                                    mix(tint, faceLight, if (dark) 0.42f else 0.88f),
                                    mix(tint, if (dark) mix(ink2Color, inkColor, 0.3f) else mix(ink3Color, white, 0.55f), 0.42f),
                                    mix(tint, if (dark) mix(ink2Color, inkColor, 0.6f) else mix(ink3Color, white, 0.35f), 0.45f),
                                ),
                                center = Offset(this.size.width * 0.32f, this.size.height * 0.24f),
                                radius = this.size.minDimension * 0.86f,
                            ),
                            radius = face,
                        )
                        drawArc(
                            color = white.copy(alpha = if (dark) 0.22f else 0.55f),
                            startAngle = 208f,
                            sweepAngle = 68f,
                            useCenter = false,
                            topLeft = Offset(radius * 0.28f, radius * 0.28f),
                            size = Size(radius * 1.44f, radius * 1.44f),
                            style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round),
                        )
                        drawCircle(
                            brush = Brush.sweepGradient(
                                iridescent.map { it.copy(alpha = 0.68f) },
                                Offset(this.size.width / 2f, this.size.height / 2f),
                            ),
                            radius = radius - 5.dp.toPx(),
                            style = Stroke(1.1.dp.toPx()),
                        )
                    }
                    AchievementRarity.LEGEND -> {
                        val rainbow = listOf(
                            glowColor, mix(tintColor, white, 0.35f), tintColor,
                            glowColor, tintColor, glowColor,
                        )
                        drawCircle(
                            brush = Brush.sweepGradient(rainbow, Offset(this.size.width / 2f, this.size.height / 2f)),
                            radius = radius,
                        )
                        val face = radius - 3.8.dp.toPx()
                        drawCircle(
                            brush = Brush.linearGradient(
                                listOf(
                                    mix(tint, faceLight, if (dark) 0.45f else 0.88f),
                                    mix(tint, if (dark) mix(ink2Color, inkColor, 0.35f) else mix(glowColor, white, 0.35f), 0.42f),
                                    mix(tint, if (dark) mix(tintColor, inkColor, 0.3f) else mix(glowColor, white, 0.15f), 0.42f),
                                    mix(tint, if (dark) mix(ink2Color, inkColor, 0.55f) else mix(glowColor, tintColor, 0.4f), 0.48f),
                                ),
                                start = Offset(0f, 0f),
                                end = Offset(this.size.width, this.size.height),
                            ),
                            radius = face,
                        )
                        drawArc(
                            color = white.copy(alpha = if (dark) 0.25f else 0.62f),
                            startAngle = 205f,
                            sweepAngle = 65f,
                            useCenter = false,
                            topLeft = Offset(radius * 0.28f, radius * 0.28f),
                            size = Size(radius * 1.44f, radius * 1.44f),
                            style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round),
                        )
                        drawCircle(
                            brush = Brush.sweepGradient(
                                rainbow.map { it.copy(alpha = 0.66f) },
                                Offset(this.size.width / 2f, this.size.height / 2f),
                            ),
                            radius = radius - 5.3.dp.toPx(),
                            style = Stroke(1.15.dp.toPx()),
                        )
                        val sweepValue = sweep.value
                        if (sweepValue > -0.5f) {
                            val facePath = Path().apply {
                                addOval(Rect(radius - face, radius - face, radius + face, radius + face))
                            }
                            clipPath(facePath) {
                                rotate(22f) {
                                    val x = (sweepValue * 2.2f - 0.6f) * this.size.width
                                    drawRect(
                                        color = white.copy(alpha = 0.42f),
                                        topLeft = Offset(x, -this.size.height * 0.2f),
                                        size = Size(this.size.width * 0.2f, this.size.height * 1.4f),
                                    )
                                }
                            }
                        }
                    }
                }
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
                        topLeft = Offset.Zero,
                        size = Size(this.size.width, this.size.height),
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
                glyph = def.glyph,
                color = if (state.unlocked) glyphColor else Ink.muted.copy(alpha = 0.48f),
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
                        start = Offset(0f, h * 0.55f),
                        end = Offset(w * 0.42f, h),
                        strokeWidth = 1.8.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = checkColor,
                        start = Offset(w * 0.42f, h),
                        end = Offset(w, h * 0.18f),
                        strokeWidth = 1.8.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
    }
}

/** 收藏卡：纸卡表面 + 顶部色线 + 稀有度材质边 + 圆形凹槽 + 名称/条件/进度。 */
@Composable
internal fun AchievementCard(
    state: AchievementState,
    index: Int,
    isNew: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val def = state.def
    val hidden = def.hidden && !state.unlocked
    val unlocked = state.unlocked
    val title = if (hidden) "???" else def.title
    val description = if (hidden) (def.hint ?: "隐藏成就") else def.description
    val status = when {
        unlocked -> "已解锁"
        hidden -> "隐藏"
        state.progress > 0 -> "${state.progress} / ${def.target}"
        else -> "未开始"
    }
    val dateText = if (unlocked) formatAchievementDate(state.achievedAt) else null
    val source = remember { MutableInteractionSource() }

    Column(
        modifier = modifier
            .pressScale(source, pressedScale = 0.97f)
            .glass(com.heybox.checkin.ui.theme.AppRadius.Panel, raised = true)
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RarityPill(rarity = def.rarity, hidden = hidden)
            Spacer(Modifier.weight(1f))
            Box(contentAlignment = Alignment.CenterEnd) {
                Text(
                    text = "No.${(index + 1).toString().padStart(2, '0')}",
                    style = com.heybox.checkin.ui.theme.AppType.caption.copy(fontFeatureSettings = "tnum"),
                    color = if (isNew) Color.Transparent else Ink.ink2,
                    fontSize = 10.sp,
                    maxLines = 1,
                )
                if (isNew) {
                    Box(
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(Ink.tint)
                            .border(1.5.dp, Ink.surface, CircleShape),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(Ink.well)
                .border(1.dp, Ink.hairline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            AchievementSeal(state = state, size = 54.dp)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = title,
            style = com.heybox.checkin.ui.theme.AppType.rowTitle.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                lineHeight = 20.sp,
            ),
            color = if (unlocked) Ink.ink else Ink.ink2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Text(
            text = description,
            style = com.heybox.checkin.ui.theme.AppType.caption,
            color = Ink.ink2,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            maxLines = 2,
            minLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.heightIn(min = 30.dp),
        )
        Spacer(Modifier.height(6.dp))
        // 一张卡只留一处状态：已解锁显示日期，未解锁显示进度或「未开始」
        Text(
            text = if (unlocked) (dateText ?: "已解锁") else status,
            style = com.heybox.checkin.ui.theme.AppType.caption.copy(fontFeatureSettings = "tnum"),
            color = Ink.ink2,
            fontSize = 12.sp,
            maxLines = 1,
        )
    }
}

/** 记录页顶部的成就墙入口：单行「成就墙 0 / 66 ›」；进度只写一遍。 */
@Composable
internal fun AchievementEntryCard(
    unlocked: Int,
    total: Int,
    hasNew: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .pressScale(source, pressedScale = 0.985f)
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .glass(com.heybox.checkin.ui.theme.AppRadius.Panel, raised = true)
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(30.dp), contentAlignment = Alignment.CenterStart) {
            RowIcon(RowGlyph.Award, iconSize = 18.dp)
        }
        Spacer(Modifier.width(12.dp))
        Text(
            "成就墙",
            style = com.heybox.checkin.ui.theme.AppType.rowTitle,
            color = com.heybox.checkin.ui.theme.Ink.ink,
            modifier = Modifier.weight(1f),
        )
        if (hasNew) {
            Box(
                Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(com.heybox.checkin.ui.theme.Ink.tint),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            "$unlocked / $total",
            style = com.heybox.checkin.ui.theme.AppType.rowValue,
            color = com.heybox.checkin.ui.theme.Ink.ink2,
        )
        Spacer(Modifier.width(5.dp))
        ChevronIcon(Modifier.size(13.dp), color = com.heybox.checkin.ui.theme.Ink.ink2, strokeWidth = 1.8.dp)
    }
}

internal fun formatAchievementDate(at: Long?): String? {
    if (at == null || at <= 0L) return null
    return runCatching {
        SimpleDateFormat("yyyy.MM.dd", Locale.CHINA).format(Date(at))
    }.getOrNull()
}
