package com.heybox.checkin

import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.maxSlots
import com.heybox.checkin.work.RequestCodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PendingIntent 的请求号分段。
 *
 * PendingIntent 的相等性不看 extras：请求号、目标组件、类型三者相同就是同一个，
 * 后建的会把先建的 extras 盖掉。之前小组件用 2+lockCode、通知用 42+lockCode，
 * 米游社槽位 0 的 2+40 正好等于小黑盒槽位 0 的 42——桌面按钮会签错账号。
 */
class RequestCodesTest {

    private val allRefs = Platform.entries.flatMap { platform ->
        (0 until maxSlots(platform)).map { slot -> AccountRef(platform, slot) }
    }

    @Test
    fun `小组件与通知重试的请求号不重叠`() {
        for (ref in allRefs) {
            assertTrue(
                "桌面按钮与通知重试撞号了：${ref.id}",
                RequestCodes.widgetRun(ref) != RequestCodes.notificationRetry(ref),
            )
        }
    }

    @Test
    fun `每个账号的请求号互不相同`() {
        val widgetCodes = allRefs.map { RequestCodes.widgetRun(it) }
        assertEquals("桌面按钮的请求号有重复", widgetCodes.size, widgetCodes.toSet().size)

        val retryCodes = allRefs.map { RequestCodes.notificationRetry(it) }
        assertEquals("通知重试的请求号有重复", retryCodes.size, retryCodes.toSet().size)
    }

    @Test
    fun `打开盒签的请求号不与任何执行入口撞号`() {
        val widgetCodes = allRefs.map { RequestCodes.widgetRun(it) }.toSet()
        val retryCodes = allRefs.map { RequestCodes.notificationRetry(it) }.toSet()
        assertTrue(
            "打开盒签与桌面按钮撞号了",
            RequestCodes.OPEN_APP !in widgetCodes,
        )
        assertTrue(
            "打开盒签与通知重试撞号了",
            RequestCodes.OPEN_APP !in retryCodes,
        )
    }
}
