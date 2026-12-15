package com.heybox.checkin.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally

/**
 * 页面切换的手感。
 *
 * 之前整个 App 一点动画都没有，页面是「啪」地换掉的——这才是「生硬」的来源，
 * 跟玻璃好不好看没关系。
 *
 * 曲线用 iOS 那套「起步快、尾巴长」的（不是弹簧：弹簧会过头，列表滑动时更晕），
 * 位移只走一小段（1/4~1/8）：全屏推入看着像网页跳转，不像系统 App。
 */
internal object Motion {
    /** iOS 的标准缓动：起步快、收尾稳。 */
    val Ease = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)

    const val PageMs = 300
    const val TabMs = 240
    const val FadeMs = 200

    /** 二级页进入：从右边滑进来一点，同时淡入。 */
    fun pageEnter(distance: Int = 4): EnterTransition =
        slideInHorizontally(tween(PageMs, easing = Ease)) { it / distance } +
            fadeIn(tween(FadeMs))

    /** 二级页退出：往右退一点，淡出。 */
    fun pageExit(distance: Int = 4): ExitTransition =
        slideOutHorizontally(tween(PageMs, easing = Ease)) { it / distance } +
            fadeOut(tween(FadeMs))

    /** 推进下一层：新的从右边进来，旧的往左退一点（视差）。 */
    fun pushEnter(): EnterTransition =
        slideInHorizontally(tween(PageMs, easing = Ease)) { it / 4 } + fadeIn(tween(FadeMs))

    fun pushExit(): ExitTransition =
        slideOutHorizontally(tween(PageMs, easing = Ease)) { -it / 10 } + fadeOut(tween(FadeMs))

    /** 退回上一层：旧的往右边滑出去，新的从左边回来。 */
    fun popEnter(): EnterTransition =
        slideInHorizontally(tween(PageMs, easing = Ease)) { -it / 10 } + fadeIn(tween(FadeMs))

    fun popExit(): ExitTransition =
        slideOutHorizontally(tween(PageMs, easing = Ease)) { it / 4 } + fadeOut(tween(FadeMs))

    /**
     * 页签切换：跟着页签顺序横移。
     *
     * @param forward 目标页签在右边还是左边（决定往哪边滑）
     */
    fun tabEnter(forward: Boolean): EnterTransition =
        slideInHorizontally(tween(TabMs, easing = Ease)) { it / 8 * if (forward) 1 else -1 } +
            fadeIn(tween(FadeMs))

    fun tabExit(forward: Boolean): ExitTransition =
        slideOutHorizontally(tween(TabMs, easing = Ease)) { -it / 8 * if (forward) 1 else -1 } +
            fadeOut(tween(FadeMs / 2))

    /** 弹窗：轻微放大着淡入（系统弹窗都是这么起来的）。 */
    fun dialogEnter(): EnterTransition =
        scaleIn(tween(PageMs, easing = Ease), initialScale = 0.94f) + fadeIn(tween(FadeMs))

    fun dialogExit(): ExitTransition =
        scaleOut(tween(PageMs, easing = Ease), targetScale = 0.96f) + fadeOut(tween(FadeMs))
}

/**
 * 整块内容换掉时的进场：淡入 + 轻微上移。
 *
 * 用于「整个页面被另一块替换」的地方（欢迎页 → 首页）。
 */
@Composable
internal fun FadeInUp(content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = true,
        enter = fadeIn(tween(Motion.FadeMs + 80)) +
            slideInVertically(tween(Motion.PageMs, easing = Motion.Ease)) { it / 14 },
    ) {
        content()
    }
}
