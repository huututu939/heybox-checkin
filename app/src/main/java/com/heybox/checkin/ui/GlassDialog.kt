package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.heybox.checkin.ui.theme.Glass
import com.heybox.checkin.ui.theme.GlassQuality
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.LiquidGlassSpecs
import com.heybox.checkin.ui.theme.LocalBackdrop
import com.heybox.checkin.ui.theme.LocalGlassQuality
import com.heybox.checkin.ui.theme.lite
import com.heybox.checkin.ui.theme.liquidGlass
import com.heybox.checkin.ui.theme.dialogSurface
import com.heybox.checkin.ui.theme.staticGlassFallback
import com.heybox.checkin.ui.theme.withTheme
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow

/**
 * 和 App 其他卡片同一套语言的弹窗：圆角玻璃卡、主按钮是墨色实心块。
 *
 * 弹窗现在画在**同一个窗口**里（见 [DialogOverlayHost]），不再是独立窗口：
 * 独立窗口是另一个 Window，采不到页面后景，玻璃只能画成静态表面；
 * 放进同一个窗口后，卡片才能折射背后的页面。
 *
 * [scrollable] 给内容可能超出屏幕的弹窗（表单、长文本）：卡片限高后可滚动，
 * 大字体或键盘弹起时底部的按钮不会直接被裁掉。
 */
@Composable
internal fun GlassDialog(
    onDismissRequest: () -> Unit,
    scrollable: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val host = LocalDialogOverlay.current
    if (host == null) {
        // 没有宿主（比如单独预览某个页面）：退回独立窗口，功能不残
        WindowGlassDialog(onDismissRequest, scrollable, content)
        return
    }
    val dismiss by rememberUpdatedState(onDismissRequest)
    // 交给宿主的那份内容必须是**稳定**的：
    // 每次重组都塞一个新的 lambda 进去，宿主的读者就被作废一次——
    // 弹窗整棵子树重组、玻璃 shader 重跑一遍。
    // 而父层在签到过程中每跳一个阶段就重组一次，等于弹窗跟着一起白重组。
    val scroll = rememberUpdatedState(scrollable)
    val latest = rememberUpdatedState(content)
    val slot = remember { DialogOverlayHost.Slot() }
    SideEffect {
        if (slot.content == null) {
            slot.content = {
                DialogCard(
                    onDismissRequest = { dismiss() },
                    scrollable = scroll.value,
                    content = { latest.value.invoke(this) },
                )
            }
        }
    }
    DisposableEffect(host, slot) {
        host.add(slot)
        onDispose { host.remove(slot) }
    }
}

/** 同窗口里的弹窗：遮罩 + 卡片，由顶层宿主绘制。 */
@Composable
private fun DialogCard(
    onDismissRequest: () -> Unit,
    scrollable: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 返回键：宿主在页面之后注册，这里的回调比「回今天页」优先
    BackHandler { onDismissRequest() }
    Box(Modifier.fillMaxSize()) {
        // 遮罩单独一层，点它才关；卡片自己吃掉点击，别穿透
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.32f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismissRequest,
                ),
        )
        // 内容层单独处理键盘和手势条：遮罩仍铺满全屏，卡片在剩余区域内居中，
        // 输入弹窗的框和保存按钮不会被键盘盖住。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 26.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp)
                    .then(
                        if (scrollable) {
                            Modifier
                                .heightIn(max = 560.dp)
                                .verticalScroll(rememberScrollState())
                        } else {
                            Modifier
                        },
                    )
                    .dialogGlass()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {}
                    .padding(start = 22.dp, end = 22.dp, top = 20.dp, bottom = 16.dp),
                content = content,
            )
        }
    }
}

/** 没有宿主时的退路：还是独立窗口，玻璃只保留静态表面。 */
@Composable
private fun WindowGlassDialog(
    onDismissRequest: () -> Unit,
    scrollable: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.32f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismissRequest,
                    ),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 26.dp, vertical = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 420.dp)
                        .then(
                            if (scrollable) {
                                Modifier
                                    .heightIn(max = 560.dp)
                                    .verticalScroll(rememberScrollState())
                            } else {
                                Modifier
                            },
                        )
                        .dialogGlass()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {}
                        .padding(start = 22.dp, end = 22.dp, top = 20.dp, bottom = 16.dp),
                    content = content,
                )
            }
        }
    }
}

/**
 * 弹窗卡片：真玻璃——模糊 + 凸起折射 + rim 暗线 + 均匀色散。
 *
 * 和页面上那些卡片是同一套光学，只是弹窗现在能采到背后的页面，
 * 所以边缘的折射是真的把内容掰弯，不是画上去的。
 */
@Composable
private fun Modifier.dialogGlass(shape: Shape = RoundedCornerShape(26.dp)): Modifier {
    val g = Glass.palette
    val backdrop = LocalBackdrop.current
    // 没有同窗口宿主时退回静态表面，至少不会让弹窗变成页面上的一个洞
    if (backdrop == null) return this.dialogSurface(shape)
    // 弹窗是全 App 最大的一块玻璃，扛不住的时候降档最划算
    val lite = LocalGlassQuality.current == GlassQuality.Lite
    // 弹窗预设：厚玻璃，保证文字压得住背后的内容；深色主题也走同一套修正
    val alert = LiquidGlassSpecs.Alert.withTheme().let { if (lite) it.lite() else it }
    val glassLayer = drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            liquidGlass(alert, 26.dp.toPx())
        },
        highlight = { Highlight(alpha = 0f) },
        shadow = { Shadow.Default },
    )
    // API 31/32：Alert 的直通色/暗线在 shader 里，不会自己出现，补一层静态玻璃面
    val staticFallback = if (!com.kyant.backdrop.isRuntimeShaderSupported()) {
        Modifier.staticGlassFallback(
            shape = shape,
            spec = alert,
            fill = g.glassTint.copy(alpha = alert.tint.alpha.coerceAtMost(0.86f)),
        )
    } else {
        Modifier
    }
    return this
        .shadow(24.dp, shape, clip = false, ambientColor = g.shadow, spotColor = g.shadow)
        .clip(shape)
        .then(glassLayer)
        .then(staticFallback)
}

@Composable
internal fun DialogTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        color = Ink.ink,
        lineHeight = 24.sp,
    )
}

@Composable
internal fun DialogBody(
    text: String,
    color: Color = Ink.muted,
    modifier: Modifier = Modifier,
) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = color,
        lineHeight = 22.sp,
        modifier = modifier,
    )
}

/**
 * 弹窗底部按钮：右边一个墨色主按钮，左边一个次要文字按钮。
 * [primaryEnabled] 关掉时主按钮变成灰底（下载中之类的状态）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DialogActions(
    primary: String,
    onPrimary: () -> Unit,
    secondary: String? = "取消",
    onSecondary: () -> Unit = {},
    danger: Boolean = false,
    primaryEnabled: Boolean = true,
) {
    val primarySource = remember { MutableInteractionSource() }
    val secondarySource = remember { MutableInteractionSource() }
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (secondary != null) {
            TextButton(
                onClick = onSecondary,
                modifier = Modifier
                    .pressScale(secondarySource, pressedScale = 0.95f)
                    .heightIn(min = 48.dp),
                interactionSource = secondarySource,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(secondary, style = MaterialTheme.typography.labelLarge, color = Ink.muted)
            }
        }
        Spacer(Modifier.height(0.dp))
        Button(
            onClick = onPrimary,
            modifier = Modifier
                .pressScale(primarySource, pressedScale = 0.95f)
                .heightIn(min = 48.dp),
            enabled = primaryEnabled,
            shape = RoundedCornerShape(13.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (danger) MaterialTheme.colorScheme.error else Ink.ink,
                contentColor = if (danger) MaterialTheme.colorScheme.onError else Ink.onInk,
                disabledContainerColor = Ink.raised,
                disabledContentColor = Ink.muted,
            ),
            contentPadding = PaddingValues(horizontal = 20.dp),
            interactionSource = primarySource,
        ) {
            Text(primary, style = MaterialTheme.typography.labelLarge)
        }
    }
}
