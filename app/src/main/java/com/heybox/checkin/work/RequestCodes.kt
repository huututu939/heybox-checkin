package com.heybox.checkin.work

import com.heybox.checkin.data.AccountRef

/**
 * PendingIntent 的 requestCode 分段。
 *
 * PendingIntent 的相等性不看 extras：两个 requestCode 相同、目标组件也相同的
 * PendingIntent 会被系统当成同一个，后来建的把前面的 extras 盖掉。
 * 以前桌面小组件用 2 + lockCode、通知栏「立即重试」用 42 + lockCode，
 * 米游社槽位 0 的 2 + 40 正好等于小黑盒槽位 0 的 42——桌面按钮可能签错账号。
 */
internal object RequestCodes {

    /**
     * 通知栏失败通知上的「立即重试」。
     *
     * 段位要避开小组件那段：两个 PendingIntent 的目标组件与类型都相同，
     * requestCode 撞了系统会当成同一个，后来建的把前面的 extras 盖掉——
     * 桌面按钮就会去签别的账号。
     */
    const val NOTIFICATION_RETRY = 200

    /** 桌面小组件上的「立即补签」。 */
    const val WIDGET_RUN = 5000

    /**
     * 通知里的「打开盒签」。
     *
     * 小组件的打开按钮用 1、磁贴用 0，都不是这一段；
     * 撞上就会互相顶掉对方的入口。
     */
    const val OPEN_APP = 7000

    /** 桌面小组件上的「打开盒签」。 */
    const val WIDGET_OPEN = 1

    /** 磁贴上的「打开盒签」。 */
    const val TILE_OPEN = 0

    /** 每日签到闹钟：每账号一条。 */
    const val SCHEDULE_RUN = 1000

    /** 当天截止时间闹钟：每账号一条。 */
    const val SCHEDULE_DEADLINE = 2000

    /** 汇总推送的兜底闹钟：全局一条。 */
    const val DIGEST = 3000

    /** 当晚未执行审计的闹钟：全局一条。 */
    const val NIGHT_AUDIT = 4000

    fun notificationRetry(ref: AccountRef): Int = NOTIFICATION_RETRY + ref.lockCode

    fun widgetRun(ref: AccountRef): Int = WIDGET_RUN + ref.lockCode
}