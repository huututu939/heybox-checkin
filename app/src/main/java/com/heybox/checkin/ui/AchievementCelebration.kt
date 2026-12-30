package com.heybox.checkin.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.heybox.checkin.data.ACHIEVEMENTS
import com.heybox.checkin.data.AchievementDef
import com.heybox.checkin.data.AchievementState
import kotlin.math.max
import kotlin.math.min

/**
 * 史诗及以上或隐藏勋章解锁时的全屏庆祝。
 *
 * 一次批量解锁合并成一场：主勋章用最高稀有度，下面列出同批解锁的所有勋章。
 * 只由 HomeScreen 在消费到未展示的成就时调用一次，展示完由调用方 markAnnounced。
 */
@Composable
internal fun AchievementCelebrationDialog(
    defs: List<AchievementDef>,
    darkTheme: Boolean,
    onDismiss: () -> Unit,
) {
    if (defs.isEmpty()) return
    val order = remember { ACHIEVEMENTS.withIndex().associate { it.value.id to it.index } }
    val sorted = remember(defs) {
        defs.sortedWith(
            compareByDescending<AchievementDef> { it.rarity.ordinal }
                .thenByDescending { if (it.hidden) 1 else 0 }
                .thenBy { order[it.id] ?: Int.MAX_VALUE },
        )
    }
    val hero = sorted.first()
    val heroTint = hero.group.tint()
    val motion = rememberMotionScale()
    val enter = remember { Animatable(if (motion <= 0f) 1f else 0f) }
    LaunchedEffect(hero.id) {
        if (motion <= 0f) {
            enter.snapTo(1f)
        } else {
            enter.snapTo(0f)
            enter.animateTo(1f, MotionToken.Bounce.spec(motion))
        }
    }
    val phase: androidx.compose.runtime.State<Float>? = if (motion <= 0f) {
        null
    } else {
        val transition = rememberInfiniteTransition(label = "celebration-rays")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(18000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "celebration-phase",
        )
    }

    val view = LocalView.current
    val activity = remember(view) { view.context.findActivity() }
    DisposableEffect(Unit) {
        // 状态栏外观属于 Activity 窗口：庆祝期间切浅色图标，收起时按 App 主题恢复
        activity?.let { activity ->
            runCatching {
                WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
        }
        onDispose {
            activity?.let { activity ->
                runCatching {
                    WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
                        isAppearanceLightStatusBars = !darkTheme
                        isAppearanceLightNavigationBars = !darkTheme
                    }
                }
            }
        }
    }
    SideEffect {
        // 庆祝层是独立 Dialog 窗口：铺满状态栏，并把系统栏图标切成浅色
        var parent = view.parent
        while (parent != null && parent !is DialogWindowProvider) parent = parent.parent
        val dialogWindow = (parent as? DialogWindowProvider)?.window
        if (dialogWindow != null) {
            dialogWindow.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            runCatching {
                WindowCompat.getInsetsController(dialogWindow, dialogWindow.decorView).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        listOf(Color(0xFF2F2619), Color(0xFF14100C), Color(0xFF090807)),
                    ),
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClick = onDismiss,
                ),
        ) {
            // 放射光
            Canvas(Modifier.fillMaxSize()) {
                val cx = size.width / 2f
                val cy = size.height * 0.30f
                val p = phase?.value ?: 0f
                rotate(degrees = p * 12f, pivot = Offset(cx, cy)) {
                    for (i in 0 until 28) {
                        val angle = Math.toRadians((i * 360.0 / 28.0)).toFloat()
                        val dx = kotlin.math.cos(angle)
                        val dy = kotlin.math.sin(angle)
                        val inner = min(size.width, size.height) * 0.18f
                        val outer = max(size.width, size.height) * 0.72f
                        drawLine(
                            color = Color(0xFFFFD28C).copy(alpha = if (i % 2 == 0) 0.13f else 0.06f),
                            start = Offset(cx + dx * inner, cy + dy * inner),
                            end = Offset(cx + dx * outer, cy + dy * outer),
                            strokeWidth = if (i % 2 == 0) 2.2f else 1.2f,
                        )
                    }
                }
                // 漂浮光点
                for (i in 0 until 18) {
                    val r1 = ((i * 37) % 100) / 100f
                    val r2 = ((i * 61 + 13) % 100) / 100f
                    val drift = ((p + i * 0.11f) % 1f)
                    val x = size.width * (0.1f + r1 * 0.8f) + (drift - 0.5f) * 22f
                    val y = size.height * (0.18f + r2 * 0.46f) - drift * size.height * 0.12f
                    val alpha = (if (drift < 0.25f) drift / 0.25f else (1f - drift) / 0.75f).coerceIn(0f, 1f) * 0.7f
                    drawCircle(
                        color = Color(0xFFFFE8AD).copy(alpha = alpha),
                        radius = 1.8f + (i % 4),
                        center = Offset(x, y),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding(),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (hero.hidden) "隐藏勋章 · 解锁" else "${hero.rarity.label}勋章 · 解锁",
                        color = Color(0xFFD8B87A),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.2.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    Box(
                        modifier = Modifier.graphicsLayer {
                            val v = enter.value
                            rotationY = -110f * (1f - v)
                            val s = 0.66f + 0.34f * v
                            scaleX = s
                            scaleY = s
                            transformOrigin = TransformOrigin(0.5f, 0.5f)
                        },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .size(190.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    Brush.radialGradient(
                                        listOf(
                                            heroTint.copy(alpha = 0.42f),
                                            Color.Transparent,
                                        ),
                                    ),
                                ),
                        )
                        AchievementSeal(
                            state = AchievementState(hero, hero.target, true, null),
                            size = 138.dp,
                            shine = true,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        hero.title,
                        color = Color(0xFFF8F1E4),
                        fontSize = 25.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (sorted.size > 1) "同一批解锁 ${sorted.size} 枚勋章 · 按最高稀有度演出"
                        else "新勋章已收入你的成就墙",
                        color = Color(0xFFF8F1E4).copy(alpha = 0.66f),
                        fontSize = 10.5.sp,
                        lineHeight = 16.sp,
                        textAlign = TextAlign.Center,
                    )
                    if (sorted.size > 1) {
                        Spacer(Modifier.height(16.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
                        ) {
                            sorted.forEach { def ->
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.width(72.dp),
                                ) {
                                    AchievementSeal(
                                        state = AchievementState(def, def.target, true, null),
                                        size = 38.dp,
                                    )
                                    Spacer(Modifier.height(5.dp))
                                    Text(
                                        def.title,
                                        color = Color(0xFFF8F1E4).copy(alpha = 0.82f),
                                        fontSize = 8.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(22.dp))
                    val buttonSource = remember { MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .pressScale(buttonSource, pressedScale = 0.95f)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0xFFFFF1D6).copy(alpha = 0.10f))
                            .clickable(
                                interactionSource = buttonSource,
                                role = Role.Button,
                                onClick = onDismiss,
                            )
                            .padding(horizontal = 38.dp, vertical = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "收下",
                            color = Color(0xFFF8F1E4),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}

private fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

