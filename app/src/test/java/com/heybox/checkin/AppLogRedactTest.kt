package com.heybox.checkin

import com.heybox.checkin.data.AppLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 日志脱敏：日志会通过微信发出去，等同公开发布。
 * 这里锁死「凭据绝不进日志」——改脱敏规则时这些用例必须一起改。
 */
class AppLogRedactTest {

    @Test
    fun `query 参数里的凭据被替换`() {
        val text = "https://api.xiaoheihe.cn/task/list_v2/?heybox_id=100000777&pkey=abcdef&hkey=xyz&nonce=n1"
        val redacted = AppLog.redact(text)

        assertFalse(redacted.contains("100000777"))
        assertFalse(redacted.contains("abcdef"))
        assertFalse(redacted.contains("xyz"))
        assertFalse(redacted.contains("n1"))
        assertTrue(redacted.contains("heybox_id="))
        assertTrue(redacted.contains("<脱敏>"))
    }

    @Test
    fun `JSON 字段里的凭据被替换`() {
        val text = """{"pkey":"secretvalue","heybox_id":"100000777","status":"ok"}"""
        val redacted = AppLog.redact(text)

        assertFalse(redacted.contains("secretvalue"))
        assertFalse(redacted.contains("100000777"))
        assertTrue(redacted.contains("\"status\":\"ok\""))
    }

    @Test
    fun `userid 也是账号 id，一样要脱敏`() {
        // 小黑盒的 userid 与 heybox_id 是同一个值：接口返回里出现就必须脱敏
        val text = """{"userid":"100000777","account_detail":{"userid":"100000777"}}"""
        val redacted = AppLog.redact(text)

        assertFalse(redacted.contains("100000777"))
        assertTrue(redacted.contains("<脱敏>"))
    }

    @Test
    fun `数字形态的 userid 也要脱敏`() {
        // /task/list_v2/ 返回的 userid 是纯数字，字符串规则盖不住
        val text = """{"user":{"userid":100000777,"battery":5},"status":"ok"}"""
        val redacted = AppLog.redact(text)

        assertFalse(redacted.contains("100000777"))
        assertTrue(redacted.contains("\"battery\":5"))
    }

    @Test
    fun `Cookie 头整体替换`() {
        val text = "Cookie: pkey=abcdef; x_xhh_tokenid=Btokenvalue; x_heybox_id=100000777"
        val redacted = AppLog.redact(text)

        assertFalse(redacted.contains("abcdef"))
        assertFalse(redacted.contains("Btokenvalue"))
        assertFalse(redacted.contains("13800138000"))
    }

    @Test
    fun `手机号被替换`() {
        val redacted = AppLog.redact("手机号 13800138000 已发送")
        assertFalse(redacted.contains("13800138000"))
        assertTrue(redacted.contains("<脱敏>"))
    }

    @Test
    fun `设备标识与签名参数被替换`() {
        val text = "imei=abc-def-123&device_id=uuid-value&_time=1700000000&_rnd=rand"
        val redacted = AppLog.redact(text)

        assertFalse(redacted.contains("abc-def-123"))
        assertFalse(redacted.contains("uuid-value"))
        assertFalse(redacted.contains("1700000000"))
        assertFalse(redacted.contains("rand"))
    }

    @Test
    fun `无害内容保持原样`() {
        val text = """{"status":"ok","result":{"exp":90,"coin":300},"msg":""}"""
        assertEquals(text, AppLog.redact(text))
    }

    @Test
    fun `账号 id 只留尾号也足够定位问题`() {
        // 诊断里已经用「尾号」这种写法，日志沿用同一套习惯
        val redacted = AppLog.redact("账号 100000777 登录成功")
        assertTrue(redacted.contains("100000777"))
    }

    @Test
    fun `长响应体截断但保留头尾`() {
        val body = "A".repeat(5_000) + "标记尾巴"
        val summary = AppLog.summarizeBody(body)

        assertTrue(summary.length < body.length)
        assertTrue(summary.contains("已省略"))
        assertTrue(summary.contains("标记尾巴"))
    }

    @Test
    fun `其他平台的会话凭据也要脱敏`() {
        // 森空岛换凭据的响应带 cred；杉果刷新带 refreshToken；这些以前都按原样进日志
        val text = """{"cred":"cred-secret","token":"sign-secret","refreshToken":"refresh-secret","access_token":"access-secret","oauth_token":"oauth-secret"}"""
        val redacted = AppLog.redact(text)

        listOf("cred-secret", "sign-secret", "refresh-secret", "access-secret", "oauth-secret")
            .forEach { assertFalse(it, redacted.contains(it)) }
        assertTrue(redacted.contains("<脱敏>"))
    }

    @Test
    fun `截断点劈开凭据值时也不会漏出片段`() {
        // 旧实现先截断再脱敏：切点落在值中间，缺了收尾引号，正则匹配不上
        val body = "A".repeat(1_300) + """"token":"secret-token-123"""" + "B".repeat(1_300)
        val summary = AppLog.summarizeBody(body)

        assertTrue(summary.contains("已省略"))
        assertFalse(summary.contains("secret-token-123"))
    }

    @Test
    fun `短响应体原样保留但仍脱敏`() {
        val summary = AppLog.summarizeBody("""{"pkey":"secret","status":"ok"}""")
        assertFalse(summary.contains("secret"))
        assertTrue(summary.contains("status"))
    }
}
