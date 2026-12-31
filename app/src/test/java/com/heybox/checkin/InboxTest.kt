package com.heybox.checkin

import com.heybox.checkin.data.InboxFeed
import com.heybox.checkin.data.InboxLevel
import com.heybox.checkin.data.InboxMessage
import com.heybox.checkin.data.inboxPreview
import com.heybox.checkin.data.inboxTimeLabel
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.Calendar
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxTest {

    private val now = java.time.OffsetDateTime.parse("2026-12-01T12:00:00+08:00")
        .toInstant().toEpochMilli()

    private val feed = """
        {
          "schema": 1,
          "messages": [
            {
              "id": "normal",
              "title": "普通公告",
              "body": "第一段\n\n第二段",
              "published_at": "2026-11-30T10:00:00+08:00",
              "level": "info"
            },
            {
              "id": "pinned",
              "title": "置顶公告",
              "body": "正文",
              "published_at": "2026-11-29T10:00:00+08:00",
              "level": "important",
              "pinned": true
            },
            {
              "id": "expired",
              "title": "已过期",
              "body": "不应该出现",
              "published_at": "2026-01-01T09:00:00+08:00",
              "expires_at": "2026-01-02T00:00:00+08:00"
            },
            {
              "id": "",
              "title": "缺少 id",
              "body": "无效"
            }
          ]
        }
    """.trimIndent()

    @Test
    fun `解析时过滤过期和无效公告，置顶排最前`() {
        val messages = InboxFeed.parse(feed, now)

        assertEquals(2, messages.size)
        assertEquals("pinned", messages[0].id)
        assertTrue(messages[0].pinned)
        assertEquals(InboxLevel.IMPORTANT, messages[0].level)
        assertEquals("normal", messages[1].id)
        assertEquals("第一段\n\n第二段", messages[1].body)
    }

    @Test
    fun `预约公告到发布时间才出现`() {
        val scheduled = """
            {"messages":[
              {"id":"later","title":"预约公告","body":"x","published_at":"2026-12-02T09:00:00+08:00"}
            ]}
        """.trimIndent()

        assertTrue(InboxFeed.parse(scheduled, now).isEmpty())
        assertEquals(
            1,
            InboxFeed.parse(
                scheduled,
                java.time.OffsetDateTime.parse("2026-12-02T09:01:00+08:00")
                    .toInstant().toEpochMilli(),
            ).size,
        )
    }

    @Test
    fun `从 HTTP 拉取后按置顶排序`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/inbox.json") { exchange ->
            val body = feed.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/inbox.json"
            val data = InboxFeed.fetch(listOf(url)).getOrThrow()

            assertEquals(2, data.messages.size)
            assertEquals("pinned", data.messages[0].id)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `解析远端反馈邮箱并兼容收件箱公告兜底`() {
        val withField = InboxFeed.parseData(
            """
            {"feedback_email":"  someone@example.com  ","messages":[
              {"id":"a","title":"a","body":"x","published_at":"2026-11-30T10:00:00+08:00"}
            ]}
            """.trimIndent(),
            now,
        )
        assertEquals("someone@example.com", withField.feedbackEmail)

        val fromLink = InboxFeed.parseData(
            """
            {"messages":[
              {"id":"feedback-channel","title":"问题反馈","body":"x","published_at":"2026-11-30T10:00:00+08:00","link":"mailto:help@example.org"}
            ]}
            """.trimIndent(),
            now,
        )
        assertEquals("help@example.org", fromLink.feedbackEmail)

        val invalid = InboxFeed.parseData(
            """{"feedback_email":"bad@example.com?x=1","messages":[]}""",
            now,
        )
        assertNull(invalid.feedbackEmail)
    }

    @Test
    fun `缺少 messages 视为无效响应`() {
        assertTrue(runCatching { InboxFeed.parse("""{"schema":1}""", now) }.isFailure)
    }

    @Test
    fun `只接受 https 链接与图片`() {
        val messages = InboxFeed.parse(
            """
            {"messages":[
              {"id":"a","title":"a","body":"x","published_at":"2026-11-30T10:00:00+08:00","link":"http://example.com","image":"http://example.com/a.png"},
              {"id":"b","title":"b","body":"x","published_at":"2026-11-30T10:00:00+08:00","link":"https://example.com","image":"https://example.com/a.png"}
            ]}
            """.trimIndent(),
            now,
        )

        assertNull(messages.first { it.id == "a" }.link)
        assertNull(messages.first { it.id == "a" }.image)
        assertEquals("https://example.com", messages.first { it.id == "b" }.link)
        assertEquals("https://example.com/a.png", messages.first { it.id == "b" }.image)
    }

    @Test
    fun `缓存编码解码保持内容`() {
        val messages = InboxFeed.parse(feed, now)
        val restored = InboxFeed.decodeCache(InboxFeed.encodeCache(messages), now)

        assertEquals(messages.map { it.id }, restored.map { it.id })
        assertEquals(messages[1].body, restored[1].body)
    }

    @Test
    fun `成功三小时失败半小时节流`() {
        assertTrue(InboxFeed.shouldCheck(0L, true, now))
        assertFalse(InboxFeed.shouldCheck(now - 5 * 60_000L, true, now))
        assertTrue(InboxFeed.shouldCheck(now - 10 * 60_000L, true, now))
        assertFalse(InboxFeed.shouldCheck(now - 3 * 60_000L, false, now))
        assertTrue(InboxFeed.shouldCheck(now - 5 * 60_000L, false, now))
    }

    @Test
    fun `列表摘要取正文第一段并截断`() {
        val messages = InboxFeed.parse(feed, now)
        assertEquals("第一段", inboxPreview(messages[1]))
        assertTrue(inboxPreview(messages[1], maxChars = 2).endsWith("…"))
    }

    @Test
    fun `更新日志格式的正文摘要把标记去掉`() {
        // 公告直接贴 release-notes：### 是小节标题、- 是条目，
        // 摘要要跳过标题取第一条，否则列表上只会看到「### 移除」。
        val message = InboxMessage(
            id = "release",
            title = "v2.3.5 已更新",
            body = "### 移除\n\n- B 站自动投币：这条要显示\n\n### 优化\n\n- 其它",
            publishedAt = now,
            level = InboxLevel.IMPORTANT,
        )
        assertEquals("B 站自动投币：这条要显示", inboxPreview(message))
    }

    @Test
    fun `相对时间显示今天和昨天`() {
        val calendar = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 1, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val today = calendar.timeInMillis
        val yesterday = (calendar.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }.timeInMillis

        assertTrue(inboxTimeLabel(today - 2 * 3600_000L, today).startsWith("今天 "))
        assertTrue(inboxTimeLabel(yesterday, today).startsWith("昨天 "))
        assertTrue(inboxTimeLabel(today - 10L * 24 * 3600_000L, today).contains("11月21日"))
    }
}