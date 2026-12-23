package com.heybox.checkin

import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.tieba.TiebaClient
import com.heybox.checkin.core.platform.tieba.TiebaLoginExpired
import com.heybox.checkin.testing.FakeTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * 贴吧协议：以前一个用例都没有，改坏了也没人知道。
 *
 * 登录态判定只认 BDUSS，走的是 `dc/common/tbs`——别的接口要求更多 Cookie，
 * 明明网页里已经登上了也会报未登录。
 */
class TiebaClientTest {

    private fun client(fake: FakeTransport) = TiebaClient(PlatformHttp(fake))

    @Test
    fun `登录态正常时拿到 tbs`() {
        val fake = FakeTransport()
        fake.on("dc/common/tbs", """{"is_login":1,"tbs":"tbs-value"}""")

        val session = client(fake).session(mapOf("BDUSS" to "bduss"))

        assertEquals("tbs-value", session.tbs)
    }

    @Test
    fun `未登录时抛出登录过期`() {
        val fake = FakeTransport()
        fake.on("dc/common/tbs", """{"is_login":0}""")

        assertThrows(TiebaLoginExpired::class.java) {
            client(fake).session(mapOf("BDUSS" to "bduss"))
        }
    }

    @Test
    fun `数字形式的登录标记也认`() {
        val fake = FakeTransport()
        fake.on("dc/common/tbs", """{"is_login":1,"tbs":"tbs-value"}""")

        val session = client(fake).session(mapOf("BDUSS" to "bduss"))

        assertEquals("tbs-value", session.tbs)
    }

    @Test
    fun `凭据检查只认 BDUSS`() {
        val client = client(FakeTransport())

        assertNotNull(client.authFromCookies(mapOf("BDUSS" to "bduss")))
        assertNull(client.authFromCookies(mapOf("STOKEN" to "stoken")))
    }
}
