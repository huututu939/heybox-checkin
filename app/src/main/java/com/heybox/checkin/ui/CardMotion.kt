package com.heybox.checkin.ui

/**
 * 一个账号「完成」时，卡片那条 顶起 → 落下 → 压扁 → 弹回 的时间线。
 *
 * 写成一张关键帧表，而不是几个 [androidx.compose.animation.core.Animatable] 串行：
 * 串行的话每段都要单独收尾，改一处就得重排后面几段，还容易前后错位。
 * 这里只用一条 0→1 的进度，[cardFrameAt] 把进度映射成姿态——
 * 想调手感只改 [CompleteKeys] 这一张表。
 *
 * 关键帧和原型 `today-motion.html` 的 `@keyframes cardComplete` 一一对应。
 */
internal data class CardFrame(
    /** 位移多少 dp：负值往上，正值往下。 */
    val lift: Float,
    val scaleX: Float,
    val scaleY: Float,
)

/** 时间点（0~1）→ 卡片的姿态。 */
internal val CompleteKeys: List<Pair<Float, CardFrame>> = listOf(
    // 从「正在跑」的位置起步，接着往上顶
    0.00f to CardFrame(lift = -7f, scaleX = 1.045f, scaleY = 1.045f),
    // 顶到最高：光点在这一刻炸开
    0.18f to CardFrame(lift = -14f, scaleX = 1.052f, scaleY = 1.052f),
    // 落下
    0.40f to CardFrame(lift = -1f, scaleX = 1f, scaleY = 1f),
    // 落地压扁
    0.52f to CardFrame(lift = 0f, scaleX = 1.010f, scaleY = 0.978f),
    // 弹回
    0.70f to CardFrame(lift = 0f, scaleX = 0.998f, scaleY = 1.004f),
    1.00f to CardFrame(lift = 0f, scaleX = 1f, scaleY = 1f),
)

/** 整条时间线的时长（毫秒，还没按系统动画倍率缩放）。 */
internal const val CompleteMs = 620

/**
 * 一个元素「落进画面」时的那条时间线。
 *
 * 跟 [CompleteKeys] 同一套写法：一条进度 + 一张关键帧表。
 *
 * 进场不能只是「淡入 + 上移十几像素」——那是微调，6 寸屏上等于没做。
 * 这里是真的从下方落下来、落地压一下、再弹回去：
 * 位置和尺寸都变了，眼睛才看得见。
 */
internal val DropKeys: List<Pair<Float, CardFrame>> = listOf(
    // 从下方 24dp 进来，带一点缩小
    0.00f to CardFrame(lift = 24f, scaleX = 0.96f, scaleY = 0.96f),
    // 落地
    0.42f to CardFrame(lift = 0f, scaleX = 1f, scaleY = 1f),
    // 落地压扁
    0.62f to CardFrame(lift = 0f, scaleX = 1.012f, scaleY = 0.976f),
    // 弹回
    0.82f to CardFrame(lift = 0f, scaleX = 0.998f, scaleY = 1.004f),
    // 定住
    1.00f to CardFrame(lift = 0f, scaleX = 1f, scaleY = 1f),
)

/** 落位整条时间线的时长（毫秒，还没按系统动画倍率缩放）。 */
internal const val DropMs = 240

/** 进度 → 卡片姿态，段内线性插值。 */
internal fun cardFrameAt(progress: Float): CardFrame = frameAt(CompleteKeys, progress)

/** 进度 → 落位姿态，段内线性插值。 */
internal fun dropFrameAt(progress: Float, distance: Float = 24f): CardFrame {
    val frame = frameAt(DropKeys, progress)
    // 起点位移按距离缩放：卡片从 24dp 落下来，按钮只需要 10dp
    return if (distance == 24f) frame else frame.copy(lift = frame.lift * (distance / 24f))
}

/** 进度 → 姿态，段内线性插值。 */
private fun frameAt(keys: List<Pair<Float, CardFrame>>, progress: Float): CardFrame {
    val p = progress.coerceIn(0f, 1f)
    for (i in 1 until keys.size) {
        val (endAt, end) = keys[i]
        if (p > endAt) continue
        val (startAt, start) = keys[i - 1]
        val span = endAt - startAt
        if (span <= 0f) return end
        val k = (p - startAt) / span
        return CardFrame(
            lift = start.lift + (end.lift - start.lift) * k,
            scaleX = start.scaleX + (end.scaleX - start.scaleX) * k,
            scaleY = start.scaleY + (end.scaleY - start.scaleY) * k,
        )
    }
    return keys.last().second
}

/**
 * 光点从对勾那儿散开的方向与距离（dp）。
 *
 * 六个点往六个方向去，不对称——对称会显得像装饰图形。
 */
internal val SparkOffsets: List<Pair<Float, Float>> = listOf(
    -18f to -16f,
    16f to -18f,
    -24f to 3f,
    24f to 1f,
    -11f to 18f,
    13f to 17f,
)

/** 光点在时间线的哪一段里散开。 */
internal const val SparkFrom = 0.10f
internal const val SparkTo = 0.55f

/** 光点在这一段的进度；不在这一段就是 0（还没开始）或 1（已经散完）。 */
internal fun sparkProgressAt(progress: Float): Float =
    ((progress - SparkFrom) / (SparkTo - SparkFrom)).coerceIn(0f, 1f)
