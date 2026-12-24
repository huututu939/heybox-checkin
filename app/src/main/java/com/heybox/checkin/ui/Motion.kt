package com.heybox.checkin.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.PI

/**
 * 盒签的动效手感：一套弹簧 token，全 App 共用。
 *
 * 以前是固定时长的 tween 曲线：一段动画播完才算一段，手指半路打断只能从头重来。
 * 现在所有位移、缩放、透明度都从弹簧来——response 定快慢，damping 定回弹，
 * 半路反向会从当前位置和速度接着走。
 *
 * 数值是在动效原型里和用户一起调定的「活泼」那一档：
 * 一碰就缩、松手弹回；卡片落位、页签、成功反馈回弹明显；页面转场也带一点过冲。
 */
internal enum class MotionToken(
    /** 一个完整周期的秒数：越小越快。 */
    val response: Float,
    /** 阻尼比：1 不回弹；越小回弹越明显。 */
    val damping: Float,
) {
    /** 按压 / 松手回弹。 */
    Press(0.20f, 0.48f),

    /** 开关、选中、展开、小控件。 */
    Control(0.30f, 0.58f),

    /** 卡片落位、页签、数字弹跳、成功反馈。 */
    Bounce(0.42f, 0.52f),

    /** 页面推入 / 返回（带轻过冲）。 */
    Page(0.46f, 0.68f),

    /** 弹窗进出。 */
    Sheet(0.40f, 0.62f),

    /** 数字滚动、无过冲位移。 */
    Settle(0.35f, 1.00f);

    /**
     * response（秒）→ 弹簧刚度（单位质量：ω = 2π / response，k = ω²）。
     *
     * 系统把动画调慢（倍率 < 1）时周期同比缩短；倍率为 0 时由 [spec] 直接给 snap。
     */
    fun stiffness(scale: Float): Float {
        val r = (response * scale).coerceAtLeast(MinResponse)
        val w = (2.0 * PI / r).toFloat()
        return w * w
    }

    /** 按系统动画倍率缩放后的弹簧；倍率为 0 时直接到位。 */
    fun <T> spec(scale: Float): FiniteAnimationSpec<T> =
        if (scale <= 0f) snap<T>() else spring<T>(dampingRatio = damping, stiffness = stiffness(scale))

    private companion object {
        /** 倍率再小也别把刚度推到炸（周期下限 30ms）。 */
        const val MinResponse = 0.03f
    }
}

/**
 * 全局动效工具与转场。
 *
 * 位移/缩放全部走 [MotionToken] 弹簧；[Ease] 只留给无限循环的扫光/呼吸
 * （循环动画没有「终态」，套弹簧没有意义）。
 */
internal object Motion {
    /** 循环类动画（扫光、呼吸）的缓动；一次性动效不要用它。 */
    val Ease = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)

    /**
     * 系统「动画时长缩放」的倍率。
     *
     * 0 = 关掉动画（无障碍里的「移除动画」），1 = 正常，0.5 = 加快一倍，2 = 放慢一倍。
     * 所有弹簧、延迟、循环都在这里统一过一遍；倍率为 0 时直接到终态。
     */
    fun scale(context: Context): Float = runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
    }.getOrDefault(1f)

    /** 按倍率缩放一个时长；倍率为 0 时时长就是 0。 */
    fun scaledMs(base: Int, scale: Float): Int = (base * scale.coerceAtLeast(0f)).toInt().coerceAtLeast(0)

    /**
     * 特例弹簧：拖拽跟手、底栏这类物理部件用（不在六个 token 里）。
     * 同样吃系统倍率；倍率为 0 时直接到位。
     */
    fun <T> springSpec(response: Float, damping: Float, scale: Float): FiniteAnimationSpec<T> {
        if (scale <= 0f) return snap()
        val r = (response * scale).coerceAtLeast(0.03f)
        val w = (2.0 * PI / r).toFloat()
        return spring<T>(dampingRatio = damping, stiffness = w * w)
    }

    /** 页签切换：交叉淡入淡出，不再横滑。 */
    fun tabEnter(scale: Float): EnterTransition =
        fadeIn(animationSpec = MotionToken.Control.spec(scale))

    fun tabExit(scale: Float): ExitTransition =
        fadeOut(animationSpec = MotionToken.Control.spec(scale))

    /** 弹窗：从 0.90 弹到 1，同时淡入。 */
    fun dialogEnter(scale: Float): EnterTransition =
        scaleIn(animationSpec = MotionToken.Sheet.spec(scale), initialScale = 0.90f) +
            fadeIn(animationSpec = MotionToken.Control.spec(scale))

    fun dialogExit(scale: Float): ExitTransition =
        scaleOut(animationSpec = MotionToken.Sheet.spec(scale), targetScale = 0.90f) +
            fadeOut(animationSpec = MotionToken.Control.spec(scale))

    /** 顶层流程（欢迎 → 登录 → 就绪 → 首页）：轻微上浮淡入。 */
    fun flowEnter(scale: Float): EnterTransition =
        fadeIn(animationSpec = MotionToken.Control.spec(scale)) +
            slideInVertically(animationSpec = MotionToken.Page.spec(scale)) { it / 10 }

    fun flowExit(scale: Float): ExitTransition =
        fadeOut(animationSpec = MotionToken.Control.spec(scale)) +
            slideOutVertically(animationSpec = MotionToken.Page.spec(scale)) { -it / 16 }
}

/** 读一次系统的动画倍率（配置变了要重启 App 才生效，缓存住就够）。 */
@Composable
internal fun rememberMotionScale(): Float {
    val context = LocalContext.current
    return remember(context) { Motion.scale(context) }
}

/**
 * 顶层整块内容的进场：淡入 + 从下往上落一点（弹簧，带轻过冲）。
 *
 * 用在「整块内容被另一块替换」的地方（就绪页 → 首页这类）。
 */
@Composable
internal fun SpringEnter(content: @Composable () -> Unit) {
    val scale = rememberMotionScale()
    val distPx = with(LocalDensity.current) { 24.dp.toPx() }
    val p = remember { Animatable(if (scale <= 0f) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (scale > 0f) p.animateTo(1f, MotionToken.Page.spec(scale))
    }
    Box(
        Modifier.graphicsLayer {
            val v = p.value
            alpha = v.coerceIn(0f, 1f)
            translationY = (1f - v) * distPx
        },
    ) {
        content()
    }
}
