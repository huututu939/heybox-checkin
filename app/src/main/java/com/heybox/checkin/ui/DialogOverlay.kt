package com.heybox.checkin.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay

/**
 * 弹窗改成同窗口 overlay。
 *
 * 独立窗口（`androidx.compose.ui.window.Dialog`）是另一个 Window，采不到页面后景，
 * 玻璃只能画成一层静态表面；放进同一个窗口，弹窗才能折射背后的页面，
 * rim 暗线和色散也才有东西可作用。
 *
 * 弹窗自己只管把内容交上去，画在顶层的 [DialogOverlayHost] 里：
 * [GlassDialog] push，消失时 pop。
 *
 * 用栈而不是单槽：数据页里「导入」之上还能再弹一个「确认」，后弹的先关。
 */
internal class DialogOverlayHost {

    /** 一个弹窗槽。内容是可以被替换的，这样父层重组后弹窗里的内容不会变旧。 */
    internal class Slot {
        var content: (@Composable () -> Unit)? by mutableStateOf(null)

        /** 正在退场：退场动画播完才真正移除，不然弹窗会「啪」地消失。 */
        var exiting by mutableStateOf(false)
    }

    private val slots = mutableStateListOf<Slot>()

    /**
     * 现在有没有弹窗。
     *
     * 页面层只在有弹窗时才录：弹窗的玻璃要折射背后的页面内容，
     * 而平时页面被录一遍就等于整页画两遍——滚动时那一半的开销全在这里。
     */
    val hasDialogs: Boolean get() = slots.isNotEmpty()

    internal fun add(slot: Slot) {
        slots.add(slot)
    }

    /** 关掉一个弹窗：先播退场动画，播完再移除。 */
    internal fun remove(slot: Slot) {
        if (!slot.exiting) slot.exiting = true
    }

    internal fun removeNow(slot: Slot) {
        slots.remove(slot)
    }

    internal fun snapshot(): List<Slot> = slots.toList()
}

internal val LocalDialogOverlay = staticCompositionLocalOf<DialogOverlayHost?> { null }

/**
 * 顶层画弹窗的地方：放在 App 根节点，所有页面与底栏之上。
 *
 * 遮罩因此能盖住状态栏，弹窗卡片也能采到整页内容。
 */
@Composable
internal fun DialogOverlayHost(
    host: DialogOverlayHost,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize()) {
        for (slot in host.snapshot()) {
            key(slot) {
                // 退场动画播完再真正移除
                LaunchedEffect(slot.exiting) {
                    if (slot.exiting) {
                        delay(Motion.PageMs.toLong())
                        host.removeNow(slot)
                    }
                }
                AnimatedVisibility(
                    visible = !slot.exiting,
                    enter = Motion.dialogEnter(),
                    exit = Motion.dialogExit(),
                ) {
                    val content = slot.content
                    if (content != null) {
                        Box(Modifier.fillMaxSize()) { content() }
                    }
                }
            }
        }
    }
}
