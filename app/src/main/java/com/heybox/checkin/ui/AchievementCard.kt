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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 六组低饱和分类色；只用于印章线稿、淡底和进度弧。 */
@Composable
internal fun AchievementGroup.tint(): Color {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.2f
    return when (this) {
        AchievementGroup.PERSIST -> Ink.accent
        AchievementGroup.PERFECT -> Ink.success
        AchievementGroup.EXPLORE -> if (dark) Color(0xFF8FB6D9) else Color(0xFF3F6E9E)
        AchievementGroup.HARVEST -> if (dark) Color(0xFFD3A15F) else Color(0xFF8A5A2B)
        AchievementGroup.FUN -> if (dark) Color(0xFFD994A0) else Color(0xFFA8505E)
        AchievementGroup.SECRET -> if (dark) Color(0xFFB6A6D9) else Color(0xFF6B5A8E)
    }
}

/** 稀有度药丸的文字/底色颜色。 */
@Composable
internal fun rarityTint(rarity: AchievementRarity): Color {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.2f
    return when (rarity) {
        AchievementRarity.COMMON -> Ink.muted
        AchievementRarity.RARE -> if (dark) Color(0xFFA9CBE8) else Color(0xFF456277)
        AchievementRarity.EPIC -> if (dark) Color(0xFFD0C2EE) else Color(0xFF6F5498)
        AchievementRarity.LEGEND -> if (dark) annualGold() else Color(0xFF8A6421)
    }
}

@Composable
internal fun RarityPill(
    rarity: AchievementRarity,
    hidden: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val label = if (hidden) "隐藏" else rarity.label
    val color = if (hidden) Ink.muted else rarityTint(rarity)
    val shape = RoundedCornerShape(999.dp)
    val base = when {
        hidden -> Modifier.border(1.dp, Ink.line, shape)
        rarity == AchievementRarity.COMMON -> Modifier.background(Ink.raised, shape)
        else -> Modifier.background(color.copy(alpha = 0.13f), shape)
    }
    Text(
        text = label,
        color = color,
        fontSize = 7.5.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Clip,
        modifier = modifier
            .clip(shape)
            .then(base)
            .padding(horizontal = 5.dp, vertical = 2.5.dp),
    )
}

/** 年度章的金色，跟随主题给两档。 */
@Composable
internal fun annualGold(): Color {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.2f
    return if (dark) Color(0xFFD3A957) else Color(0xFFB48634)
}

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
                        val steel = if (dark) Color(0xFF9BAAB5) else Color(0xFFE7EDF2)
                        val steelDeep = if (dark) Color(0xFF566571) else Color(0xFF83919C)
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
                                    mix(tint, if (dark) Color(0xFF6E7A84) else Color(0xFFCFD8DF), 0.45f),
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
                            Color(0xFFF2DDFF), Color(0xFF9FD8FF), Color(0xFFFFE7AB),
                            Color(0xFFB9FFDC), Color(0xFFFFD3EC), Color(0xFFF2DDFF),
                        ).map { if (dark) mix(it, Color(0xFF1A1C22), 0.25f) else it }
                        drawCircle(
                            brush = Brush.sweepGradient(iridescent, Offset(this.size.width / 2f, this.size.height / 2f)),
                            radius = radius,
                        )
                        val face = radius - 3.4.dp.toPx()
                        drawCircle(
                            brush = Brush.radialGradient(
                                listOf(
                                    mix(tint, faceLight, if (dark) 0.42f else 0.88f),
                                    mix(tint, if (dark) Color(0xFF7E8798) else Color(0xFFDFE4EE), 0.42f),
                                    mix(tint, if (dark) Color(0xFF3D4656) else Color(0xFFBFC8D6), 0.45f),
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
                            Color(0xFFFFD8E8), Color(0xFFFFE9A8), Color(0xFFB8FFD9),
                            Color(0xFF9FDCFF), Color(0xFFD8B8FF), Color(0xFFFFD8E8),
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
                                    mix(tint, if (dark) Color(0xFF8796A8) else Color(0xFFBDE8FF), 0.42f),
                                    mix(tint, if (dark) Color(0xFF7A6272) else Color(0xFFFFE4F0), 0.42f),
                                    mix(tint, if (dark) Color(0xFF4A4860) else Color(0xFFD6C8FF), 0.48f),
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
    val tint = def.group.tint()
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.2f
    val surface = MaterialTheme.colorScheme.surface
    val raised = Ink.raised
    val line = Ink.line
    val hidden = def.hidden && !state.unlocked
    val unlocked = state.unlocked
    val title = if (hidden) "???" else def.title
    val description = if (hidden) (def.hint ?: "隐藏成就") else def.description
    val fraction = when {
        unlocked -> 1f
        hidden || def.target <= 0 -> 0f
        else -> (state.progress.toFloat() / def.target).coerceIn(0f, 1f)
    }
    val status = when {
        unlocked -> "已解锁"
        hidden -> "隐藏"
        state.progress > 0 -> "${state.progress} / ${def.target}"
        else -> "未开始"
    }
    val dateText = if (unlocked) formatAchievementDate(state.achievedAt) else null
    val source = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(18.dp)

    Column(
        modifier = modifier
            .pressScale(source, pressedScale = 0.97f)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        surface,
                        if (unlocked && def.rarity == AchievementRarity.LEGEND) {
                            mix(surface, tint, if (dark) 0.13f else 0.055f)
                        } else {
                            surface
                        },
                    ),
                ),
            )
            .drawBehind {
                val radiusPx = 18.dp.toPx()
                val corner = CornerRadius(radiusPx, radiusPx)
                val w = size.width
                val h = size.height
                val inset = 1.dp.toPx() / 2f
                // 纸卡顶部色线
                val lineInset = 15.dp.toPx()
                if (w > lineInset * 2) {
                    drawRect(
                        color = tint.copy(alpha = if (unlocked) 0.55f else 0.18f),
                        topLeft = Offset(lineInset, 0f),
                        size = Size(w - lineInset * 2, 2.dp.toPx()),
                    )
                }
                // 基底线
                drawRoundRect(
                    color = line.copy(alpha = 0.85f),
                    topLeft = Offset(inset, inset),
                    size = Size(w - inset * 2, h - inset * 2),
                    cornerRadius = corner,
                    style = Stroke(1.dp.toPx()),
                )
                if (unlocked || def.rarity == AchievementRarity.COMMON) {
                    val borderBrush: Brush? = when (def.rarity) {
                        AchievementRarity.COMMON -> null
                        AchievementRarity.RARE -> Brush.linearGradient(
                            listOf(
                                mix(tint, Color.White, 0.55f).copy(alpha = if (unlocked) 0.85f else 0.35f),
                                mix(tint, Color(0xFFAEB9C4), 0.5f).copy(alpha = if (unlocked) 0.65f else 0.25f),
                                mix(tint, Color.White, 0.45f).copy(alpha = if (unlocked) 0.55f else 0.25f),
                            ),
                        )
                        AchievementRarity.EPIC -> Brush.sweepGradient(
                            listOf(
                                mix(tint, Color(0xFFD9C5FF), 0.45f),
                                mix(tint, Color(0xFF9FDCFF), 0.42f),
                                mix(tint, Color(0xFFFFF1B8), 0.42f),
                                mix(tint, Color(0xFFC8FFE4), 0.42f),
                                mix(tint, Color(0xFFD9C5FF), 0.45f),
                            ),
                            Offset(w / 2f, h / 2f),
                        ).let { if (unlocked) it else it } // 锁定卡降透明度由下面统一处理
                        AchievementRarity.LEGEND -> Brush.sweepGradient(
                            listOf(
                                Color(0xFFFFC9DF), Color(0xFFFFE0A0), Color(0xFFB5FFD8),
                                Color(0xFFA0DCFF), Color(0xFFD8BFFF), Color(0xFFFFC9DF),
                            ),
                            Offset(w / 2f, h / 2f),
                        )
                    }
                    if (borderBrush != null) {
                        val alpha = when {
                            unlocked && def.rarity == AchievementRarity.LEGEND -> 0.95f
                            unlocked && def.rarity == AchievementRarity.EPIC -> 0.85f
                            unlocked -> 0.65f
                            def.rarity == AchievementRarity.LEGEND -> 0.30f
                            def.rarity == AchievementRarity.EPIC -> 0.28f
                            else -> 0.28f
                        }
                        drawRoundRect(
                            brush = borderBrush,
                            topLeft = Offset(inset, inset),
                            size = Size(w - inset * 2, h - inset * 2),
                            cornerRadius = corner,
                            alpha = alpha,
                            style = Stroke(1.dp.toPx()),
                        )
                    }
                }
            }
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
                text = def.group.label,
                color = Ink.muted,
                fontSize = 8.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.6.sp,
                maxLines = 1,
            )
            Spacer(Modifier.width(4.dp))
            RarityPill(rarity = def.rarity, hidden = hidden)
            Spacer(Modifier.weight(1f))
            Box(contentAlignment = Alignment.CenterEnd) {
                Text(
                    text = "No.${(index + 1).toString().padStart(2, '0')}",
                    color = if (isNew) Color.Transparent else Ink.muted.copy(alpha = 0.78f),
                    fontSize = 8.sp,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    maxLines = 1,
                )
                if (isNew) {
                    Box(
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(Ink.accent)
                            .border(1.5.dp, surface, CircleShape),
                    )
                }
            }
        }
        Spacer(Modifier.height(3.dp))
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(
                            mix(raised, surface, 0.55f),
                            raised,
                        ),
                        center = Offset(64.dp.value * 0.36f, 64.dp.value * 0.28f),
                        radius = 64.dp.value * 1.05f,
                    ),
                )
                .border(1.dp, line.copy(alpha = 0.55f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            AchievementSeal(state = state, size = 54.dp)
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = title,
            color = if (unlocked) Ink.ink else Ink.muted,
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
                    .background(raised),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction)
                        .height(3.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (unlocked) tint else tint.copy(alpha = 0.55f)),
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = status,
                style = NumberTiny,
                color = if (unlocked) Ink.success else Ink.muted,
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
