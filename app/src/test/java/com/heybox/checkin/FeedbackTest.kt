package com.heybox.checkin

import com.heybox.checkin.data.InboxLevel
import com.heybox.checkin.data.InboxMessage
import com.heybox.checkin.data.sanitizeFeedbackEmail
import com.heybox.checkin.ui.feedbackMailto
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 反馈渠道：邮箱由仓库 docs/inbox.json 下发，App 内入口与收件箱那条置顶公告指向同一个邮箱。
 *
 * 收件箱的链接以前只放行 https，mailto 会被丢掉——那条公告就点不出邮件了。
 */
class FeedbackTest {

    @Test
    fun `反馈邮件链接带主题和版本`() {
        val uri = feedbackMailto("someone@example.com", "Xiaomi M2007J17C / Android 12")
        assertTrue("应是 mailto 链接", uri.startsWith("mailto:someone@example.com"))
        assertTrue("主题要带版本号", uri.contains("subject="))
        assertTrue("正文要预填版本", uri.contains("body="))
    }

    @Test
    fun `远端邮箱会拒绝非法格式与 mailto 参数注入`() {
        assertNull(sanitizeFeedbackEmail(""))
        assertNull(sanitizeFeedbackEmail("foo"))
        assertNull(sanitizeFeedbackEmail("a@b"))
        assertNull(sanitizeFeedbackEmail("a@b.c"))
        assertNull(sanitizeFeedbackEmail("someone@example.com?subject=x"))
        assertNull(sanitizeFeedbackEmail("someone@example.com&cc=x"))
        assertNull(sanitizeFeedbackEmail("a b@example.com"))
        assertNull(sanitizeFeedbackEmail("a@b..com"))
        assertNull(sanitizeFeedbackEmail("@example.com"))
        assertNull(sanitizeFeedbackEmail("a\nb@example.com"))
        assertEquals("someone@example.com", sanitizeFeedbackEmail("  someone@example.com  "))
        assertEquals("feedback@example.invalid", sanitizeFeedbackEmail("feedback@example.invalid"))
        assertEquals("", feedbackMailto("not-an-email", "device"))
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
    fun `非法 mailto 链接会被丢掉`() {
        val json = JSONObject(
            """{"id":"x","title":"t","body":"b","published_at":"2026-12-17T12:30:00+08:00",
               "link":"mailto:someone@example.com?subject=hi"}""",
        )
        assertEquals(null, InboxMessage.fromJson(json)?.link)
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
