package com.heybox.checkin

import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.core.platform.tieba.TiebaClient
import com.heybox.checkin.core.platform.tieba.TiebaLoginExpired
import com.heybox.checkin.testing.FakeTransport
import com.heybox.checkin.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 贴吧契约：tbs、关注列表分页、签到 error_code 的四种结局。 */
class TiebaContractTest {

    private fun client(fake: FakeTransport) = TiebaClient(PlatformHttp(fake))

    @Test
    fun `tbs 成功响应兼容数字和布尔两种登录标记`() {
        val numeric = FakeTransport().apply {
            on("dc/common/tbs", Fixtures.load("tieba/tbs_ok.json"))
        }
        assertEquals("tbs-value", client(numeric).session(mapOf("BDUSS" to "b")).tbs)
        numeric.assertAllRequestsMatched()

        val boolean = FakeTransport().apply {
            on("dc/common/tbs", """{"is_login":true,"tbs":"tbs-value"}""")
        }
        assertEquals("tbs-value", client(boolean).session(mapOf("BDUSS" to "b")).tbs)
        boolean.assertAllRequestsMatched()
    }

    @Test
    fun `未登录响应判定为登录过期`() {
        val fake = FakeTransport().apply {
            on("dc/common/tbs", Fixtures.load("tieba/tbs_expired.json"))
        }
        assertThrows(TiebaLoginExpired::class.java) {
            client(fake).session(mapOf("BDUSS" to "b"))
        }
        assertTrue(client(fake).probeSession(mapOf("BDUSS" to "b")) is SessionProbeResult.Expired)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `缺 tbs 是接口异常不是掉登录`() {
        val fake = FakeTransport().apply {
            on("dc/common/tbs", """{"is_login":1}""")
        }
        assertThrows(IllegalStateException::class.java) {
            client(fake).session(mapOf("BDUSS" to "b"))
        }
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `关注列表按两组数组解析并跳过屏蔽吧`() {
        val fake = FakeTransport().apply {
            on("forum/like", Fixtures.load("tieba/forum_list.json"))
        }
        val forums = client(fake).forums(mapOf("BDUSS" to "b"))

        assertEquals(listOf("测试吧", "游戏吧"), forums.map { it.name })
        assertTrue(fake.requests.single().body!!.contains("page_no=1"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `签到 error_code 分别统计成功已签屏蔽和失败`() {
        var call = 0
        val fake = FakeTransport().apply {
            on("forum/sign") {
                when (call++) {
                    0 -> com.heybox.checkin.core.TransportResponse(Fixtures.load("tieba/sign_ok.json"))
                    1 -> com.heybox.checkin.core.TransportResponse(Fixtures.load("tieba/sign_already.json"))
                    2 -> com.heybox.checkin.core.TransportResponse(Fixtures.load("tieba/sign_shielded.json"))
                    else -> com.heybox.checkin.core.TransportResponse(Fixtures.load("tieba/sign_failed.json"))
                }
            }
        }
        val forums = listOf(
            TiebaClient.Forum("1", "测试吧", false),
            TiebaClient.Forum("2", "已签吧", false),
            TiebaClient.Forum("3", "屏蔽吧", false),
            TiebaClient.Forum("4", "失败吧", false),
        )

        val summary = client(fake).signForums(mapOf("BDUSS" to "b"), "tbs-value", forums, sleep = {})

        assertEquals(1, summary.success)
        assertEquals(1, summary.already)
        assertEquals(1, summary.shielded)
        assertEquals(1, summary.failed)
        assertEquals(listOf("失败吧"), summary.failedNames)
        fake.assertAllRequestsMatched()
    }
}
