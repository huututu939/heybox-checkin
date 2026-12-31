package com.heybox.checkin

import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.maxSlots
import com.heybox.checkin.data.Platform
import com.heybox.checkin.work.Notifications
import com.heybox.checkin.work.RequestCodes
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通知编号与 PendingIntent 的 requestCode 不能重号。
 *
 * 两套编号各自共用一个命名空间：撞了系统会当成同一个，
 * 后发的把先发的盖掉——版本更新提醒被某个账号的签到结果顶掉，
 * 通知里的「重新登录」点开变成更新弹窗。
 *
 * 每账号一类的编号是「基址 + lockCode」，lockCode = 平台序号 * 10 + 槽位，
 * 会随平台数量变长。所以这里按「全部平台 × 全部槽位」算一遍，
 * 而不是只验眼下这几个账号——加平台时撞上也跑不掉。
 */
class NotificationIdsTest {

    private val lockCodes: List<Int> = Platform.entries.flatMap { platform ->
        (0 until maxSlots(platform)).map { slot -> AccountRef(platform, slot).lockCode }
    }

    @Test
    fun `通知编号不能重号`() {
        val ids = mutableListOf<Int>()
        ids += Notifications.SERVICE_ID
        ids += Notifications.UPDATE_ALERT_ID
        ids += Notifications.MISSED_ID
        ids += Notifications.REPORT_ID
        ids += Notifications.SUMMARY_ID
        ids += Notifications.AGENT_ID
        lockCodes.forEach {
            ids += Notifications.RESULT_ID + it
            ids += Notifications.SESSION_ID + it
            ids += Notifications.REWARD_ID + it
        }
        assertNoDuplicate("通知编号", ids)
    }

    @Test
    fun `PendingIntent 的 requestCode 不能重号`() {
        val codes = mutableListOf<Int>()
        // 每账号一条的入口：登录、修复、通知重试、桌面补签、主闹钟、截止闹钟
        lockCodes.forEach {
            codes += Notifications.LOGIN_REQUEST + it
            codes += Notifications.REPAIR_REQUEST + it
            codes += RequestCodes.NOTIFICATION_RETRY + it
            codes += RequestCodes.WIDGET_RUN + it
            codes += RequestCodes.SCHEDULE_RUN + it
            codes += RequestCodes.SCHEDULE_DEADLINE + it
        }
        // 全局唯一的入口
        codes += Notifications.UPDATE_REQUEST
        codes += Notifications.STATUS_REQUEST
        codes += Notifications.REWARD_REQUEST
        codes += Notifications.REPORT_REQUEST
        codes += RequestCodes.OPEN_APP
        codes += RequestCodes.WIDGET_OPEN
        codes += RequestCodes.TILE_OPEN
        codes += RequestCodes.DIGEST
        codes += RequestCodes.NIGHT_AUDIT
        assertNoDuplicate("requestCode", codes)
    }

    @Test
    fun `固定通知编号不落在账号段里`() {
        // 账号段是 11 ~ 186（基址 11/13/15 + lockCode）；
        // 固定编号一旦落进去，就会顶掉某个账号的签到结果通知。
        val accountIds = mutableListOf<Int>()
        lockCodes.forEach {
            accountIds += Notifications.RESULT_ID + it
            accountIds += Notifications.SESSION_ID + it
            accountIds += Notifications.REWARD_ID + it
        }
        val fixed = listOf(
            Notifications.SERVICE_ID,
            Notifications.UPDATE_ALERT_ID,
            Notifications.MISSED_ID,
            Notifications.REPORT_ID,
            Notifications.SUMMARY_ID,
            Notifications.AGENT_ID,
        )
        fixed.forEach { id ->
            assertTrue(
                "固定通知编号 $id 落在账号段里，会顶掉某个账号的通知",
                accountIds.none { it == id },
            )
        }
    }

    private fun assertNoDuplicate(what: String, values: List<Int>) {
        val seen = mutableSetOf<Int>()
        val duplicated = values.filter { !seen.add(it) }.distinct().sorted()
        assertTrue("$what 撞号了：$duplicated", duplicated.isEmpty())
    }
}
