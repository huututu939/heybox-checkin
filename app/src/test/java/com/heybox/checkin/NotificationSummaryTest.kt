package com.heybox.checkin

import com.heybox.checkin.data.TodayProgress
import com.heybox.checkin.work.Notifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 成功汇总通知的文案：单账号保持原样，多账号按进度合并成一条。 */
class NotificationSummaryTest {

    @Test
    fun `单个账号保持原来的标题与奖励明细`() {
        val copy = Notifications.successSummaryCopy(
            progress = TodayProgress(done = 1, total = 1),
            accountLabel = "小黑盒 · 账号 1",
            text = "经验 +135 · H币 +420 · 电池 +2",
        )

        assertEquals("今日签到完成 · 小黑盒 · 账号 1", copy.title)
        assertEquals("经验 +135 · H币 +420 · 电池 +2", copy.body)
        assertNull(copy.progress)
    }

    @Test
    fun `多个账号进行中只显示一条进度`() {
        val progress = TodayProgress(done = 12, total = 36)
        val copy = Notifications.successSummaryCopy(progress, accountLabel = "哔哩哔哩 · 大号", text = "经验 +15")

        assertEquals("今日签到 · 已完成 12/36", copy.title)
        assertEquals("点开看今日进度", copy.body)
        assertEquals(progress, copy.progress)
    }

    @Test
    fun `全部签完说全部完成并引导看今日收益`() {
        val copy = Notifications.successSummaryCopy(TodayProgress(done = 36, total = 36))

        assertEquals("今日签到全部完成", copy.title)
        assertEquals("36 个账号都签好了 · 点开看今日收益", copy.body)
        assertNull(copy.progress)
    }

    @Test
    fun `读不到进度时退回单条文案不显示假数字`() {
        val copy = Notifications.successSummaryCopy(null, accountLabel = "小黑盒 · 账号 1", text = "经验 +90")

        assertEquals("今日签到完成 · 小黑盒 · 账号 1", copy.title)
        assertEquals("经验 +90", copy.body)
        assertNull(copy.progress)
    }

    @Test
    fun `没有账号名时标题也不带分隔符`() {
        val copy = Notifications.successSummaryCopy(null, accountLabel = "", text = "经验 +90")

        assertEquals("今日签到完成", copy.title)
        assertEquals("经验 +90", copy.body)
    }
}
