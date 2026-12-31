package com.heybox.checkin

import com.heybox.checkin.data.AppLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLogRuntimeSecretsTest {

    @Test
    fun `运行时凭据值在日志脱敏里被替换`() {
        val secret = "custom-sign-key-9f2a7c1e"
        val out = AppLog.withRuntimeSecrets(listOf(secret)) {
            AppLog.redact("请求失败 url=https://x.com/?k=$secret&other=1")
        }
        assertFalse(out.contains(secret))
        assertTrue(out.contains("<脱敏>"))
        assertTrue(out.contains("other=1"))
    }

    @Test
    fun `嵌套与恢复后不再替换`() {
        val outer = "outer-secret-1234"
        val inner = "inner-secret-5678"
        val text = "$outer / $inner"
        val insideInner = AppLog.withRuntimeSecrets(listOf(outer)) {
            AppLog.withRuntimeSecrets(listOf(inner)) { AppLog.redact(text) }
        }
        assertFalse(insideInner.contains(outer))
        assertFalse(insideInner.contains(inner))

        val afterExit = AppLog.withRuntimeSecrets(listOf(outer)) {
            AppLog.withRuntimeSecrets(listOf(inner)) { "inner scope" }
        }
        // 内层退出后外层仍生效
        val outerStill = AppLog.withRuntimeSecrets(listOf(outer)) {
            AppLog.withRuntimeSecrets(listOf(inner)) { AppLog.redact(text) }
        }
        assertEquals(insideInner, outerStill)
        assertTrue(afterExit.contains("inner scope"))
    }

    @Test
    fun `太短的值不登记避免误伤`() {
        val out = AppLog.withRuntimeSecrets(listOf("1", "ab")) {
            AppLog.redact("第 1 条 abc")
        }
        assertEquals("第 1 条 abc", out)
    }

    @Test
    fun `脱敏后不会留下半个凭据值`() {
        val secret = "tok-1234567890"
        val out = AppLog.withRuntimeSecrets(listOf(secret)) {
            AppLog.summarizeBody("""{"echoed":"$secret","status":"ok"}""")
        }
        assertFalse(out.contains(secret))
        assertTrue(out.contains("<脱敏>"))
        assertTrue(out.contains("\"status\":\"ok\""))
    }
}
