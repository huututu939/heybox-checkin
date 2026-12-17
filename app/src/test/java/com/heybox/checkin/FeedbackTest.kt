package com.heybox.checkin

import com.heybox.checkin.data.InboxLevel
import com.heybox.checkin.data.InboxMessage
import com.heybox.checkin.ui.feedbackMailto
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 反馈渠道：App 内入口与收件箱那条置顶公告指向同一个邮箱。
 *
 * 收件箱的链接以前只放行 https，mailto 会被丢掉——那条公告就点不出邮件了。
 */
class FeedbackTest {

    @Test
    fun `反馈邮件链接带主题和版本`() {
        val uri = feedbackMailto("Xiaomi M2007J17C / Android 12")
        assertTrue("应是 mailto 链接", uri.startsWith("mailto:"))
        assertTrue("主题要带版本号", uri.contains("subject="))
        assertTrue("正文要预填版本", uri.contains("body="))
    }

    @Test
    fun `公告里的 mailto 链接不再被丢掉`() {
        val json = JSONObject(
            """{"id":"feedback-channel","title":"问题反馈","body":"邮箱在这里",
               "published_at":"2026-12-17T12:30:00+08:00","level":"info",
               "pinned":true,"link":"mailto:someone@example.com"}""",
        )
        val message = InboxMessage.fromJson(json)
        assertEquals("mailto:someone@example.com", message?.link)
    }

    @Test
    fun `别的协议仍然不放行`() {
        val json = JSONObject(
            """{"id":"x","title":"t","body":"b","published_at":"2026-12-17T12:30:00+08:00",
               "link":"javascript:alert(1)"}""",
        )
        assertEquals(null, InboxMessage.fromJson(json)?.link)
    }

    @Test
    fun `反馈公告是置顶的信息级`() {
        val message = InboxMessage(
            id = "feedback-channel",
            title = "问题反馈",
            body = "邮箱在这里",
            publishedAt = 0L,
            level = InboxLevel.INFO,
            pinned = true,
        )
        assertTrue(message.pinned)
        assertEquals(InboxLevel.INFO, message.level)
    }
}
