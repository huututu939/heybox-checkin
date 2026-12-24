package com.heybox.checkin.work

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.annotation.RequiresApi
import com.heybox.checkin.data.TodayProgress

/**
 * 执行中通知的「实时更新」外观（Android 16 / API 36 起）。
 *
 * API 36 的系统支持把进行中的通知提到状态栏最上面，并画出进度：
 * 通知要带 [Notification.ProgressStyle] 与一句短文案。
 * 低于 API 36 没有这些 API，调用方走原来的普通通知，外观与行为不变。
 */
internal object LiveNotification {

    /** API 36。SDK 里还没有对应的常量（codename 还没进 SDK），写死这个数。 */
    const val API = 36

    /** 给通知挂上进度样式与短文案。 */
    @RequiresApi(API)
    fun decorate(builder: Notification.Builder, progress: TodayProgress?) {
        if (progress == null || progress.total <= 0) return
        val done = progress.done.coerceIn(0, progress.total)
        val style = Notification.ProgressStyle()
            .setProgress(done)
            .setStyledByProgress(true)
        style.addProgressSegment(Notification.ProgressStyle.Segment(progress.total))
        // 进度点只在中途有意义：0 或者已经走完，画个点说明不了什么
        if (done in 1 until progress.total) {
            style.addProgressPoint(Notification.ProgressStyle.Point(done))
        }
        builder.setStyle(style)
        builder.setShortCriticalText("$done/${progress.total}")
    }

    /**
     * 请求把这条通知提为实时更新。
     *
     * 「请求提升」这个开关是 Android 16.1 才有的（API 36.1），
     * 16.0 上系统按通知自身的特征决定要不要提升，所以那里跳过。
     * 用反射调：编译用的 SDK 比 36.0 新，直接调用会被静态检查判成「API 36.1 才有的」。
     */
    @RequiresApi(API)
    fun requestPromoted(context: Context, builder: Notification.Builder) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            // 用户在系统里关了「实时更新」就别请求，免得设置里显示成已开启却没效果
            if (!manager.canPostPromotedNotifications()) return
            val method = Notification.Builder::class.java
                .getMethod("setRequestPromotedOngoing", java.lang.Boolean.TYPE)
            method.invoke(builder, true)
        }
    }
}