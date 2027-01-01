package com.heybox.checkin.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role

/**
 * 按压回弹：按下缩一点，松手弹回。
 *
 * 这是全 App「Q 弹」感的主要来源——比页面转场更常被手指碰到。
 * 缩放层必须放在背景/玻璃/描边这些视觉修饰符**前面**，否则只会缩内容、不缩卡面：
 * ```
 * Modifier
 *     .pressScale(source, pressedScale = 0.97f)
 *     .glass(24.dp)
 *     .clickable(interactionSource = source, onClick = ...)
 * ```
 *
 * @param interactionSource 必须和同一个元素的 `clickable` 用同一个源，按压力才有地方来
 * @param pressedScale 按下时缩到多少：卡片/整行 0.97，图标按钮 0.90，胶囊 0.94
 */
@Composable
internal fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.97f,
    enabled: Boolean = true,
): Modifier {
    val scale = rememberMotionScale()
    val pressed by interactionSource.collectIsPressedAsState()
    val progress = animateFloatAsState(
        targetValue = if (pressed && enabled) 1f else 0f,
        animationSpec = MotionToken.Press.spec(scale),
        label = "pressScale",
    )
    return this.graphicsLayer {
        val s = 1f - progress.value * (1f - pressedScale)
        scaleX *= s
        scaleY *= s
        // Native 按压反馈：透明度 0.7 + 轻微缩小
        alpha *= 1f - 0.3f * progress.value
    }
}

/**
 * 一步到位的可按压点击：自带按压缩放 + 点击语义 + 水波。
 *
 * 只适合「点击修饰符本来就放在视觉修饰符最前面」的元素；
 * 已经有背景/玻璃在前面时，请分开写 [pressScale] 和 `clickable(interactionSource = ...)`。
 */
@Composable
internal fun Modifier.bounceClick(
    pressedScale: Float = 0.97f,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = null,
    indication: Indication? = LocalIndication.current,
    onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    return this
        .pressScale(source, pressedScale, enabled)
        .clickable(
            interactionSource = source,
            indication = indication,
            enabled = enabled,
            onClickLabel = onClickLabel,
            role = role,
            onClick = onClick,
        )
}
