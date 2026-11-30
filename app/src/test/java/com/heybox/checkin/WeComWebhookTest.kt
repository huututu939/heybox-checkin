package com.heybox.checkin

import com.heybox.checkin.data.WeComWebhook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** 企业微信 webhook 的地址校验与消息构造。 */
class WeComWebhookTest {

    private val good = "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=abcdef12-3456-7890-abcd-ef123456781a2b"

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance().apply {
            clear()
            set(year, month - 1, day, hour, minute, 0)
        }.timeInMillis

    @Test
    fun `合法地址通过校验`() {
        assertNull(WeComWebhook.validate(good))
        assertNull(WeComWebhook.validate("  $good  "))
    }

    @Test
    fun `错误地址被拒绝`() {
        assertNotNull(WeComWebhook.validate(""))
        assertNotNull(WeComWebhook.validate("http://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=abc"))
        assertNotNull(WeComWebhook.validate("https://evil.example.com/cgi-bin/webhook/send?key=abc"))
        assertNotNull(WeComWebhook.validate("https://qyapi.weixin.qq.com/cgi-bin/webhook/send"))
        assertNotNull(WeComWebhook.validate("https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key="))
    }

    @Test
    fun `密钥尾号只露四位`() {
        assertEquals("1a2b", WeComWebhook.keyTail(good))
        assertNull(WeComWebhook.keyTail("https://qyapi.weixin.qq.com/cgi-bin/webhook/send"))
    }

    @Test
    fun `成功消息包含增量与时间`() {
        val markdown = WeComWebhook.resultMarkdown(
            success = true,
            text = "经验 +90 · H 币 +300",
            now = at(2026, 11, 30, 8, 12),
        )
        assertTrue(markdown.contains("签到完成"))
        assertTrue(markdown.contains("+90"))
        assertTrue(markdown.contains("11月30日 08:12"))
        assertTrue(markdown.contains("color=\"info\""))
    }

    @Test
    fun `失败消息包含原因与建议`() {
        val markdown = WeComWebhook.resultMarkdown(
            success = false,
            text = "连接超时",
            hint = "检查手机网络，等下次自动重试",
            now = at(2026, 11, 29, 19, 55),
        )
        assertTrue(markdown.contains("签到失败"))
        assertTrue(markdown.contains("连接超时"))
        assertTrue(markdown.contains("检查手机网络"))
        assertTrue(markdown.contains("color=\"warning\""))
    }

    @Test
    fun `连续漏签标题带天数`() {
        val markdown = WeComWebhook.resultMarkdown(
            success = false,
            text = "连接超时",
            streak = 3,
            now = at(2026, 11, 30, 9, 0),
        )
        assertTrue(markdown.contains("连续 3 天没签上"))
    }

    @Test
    fun `今天已完成用另一个标题`() {
        val markdown = WeComWebhook.resultMarkdown(
            success = true,
            text = "今天已完成，跳过",
            now = at(2026, 11, 30, 9, 0),
        )
        assertTrue(markdown.contains("今日已完成"))
    }

    @Test
    fun `长文本截断到字节上限内`() {
        val markdown = WeComWebhook.resultMarkdown(
            success = false,
            text = "超长原因".repeat(2000),
            now = at(2026, 11, 30, 9, 0),
        )
        assertTrue(markdown.toByteArray(Charsets.UTF_8).size <= 3_800)
    }

    @Test
    fun `测试消息`() {
        val markdown = WeComWebhook.testMarkdown(at(2026, 11, 30, 9, 41))
        assertTrue(markdown.contains("推送测试"))
        assertTrue(markdown.contains("11月30日 09:41"))
    }
}
