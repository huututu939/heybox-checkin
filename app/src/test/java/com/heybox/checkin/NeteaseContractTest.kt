package com.heybox.checkin

import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.netease.NeteaseClient
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.testing.FakeTransport
import com.heybox.checkin.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 网易云：成长值与云贝的固定响应契约。 */
class NeteaseContractTest {

    private fun client(fake: FakeTransport) = NeteaseClient(PlatformHttp(fake))

    private val cookies = mapOf("MUSIC_U" to "m", "__csrf" to "c")

    @Test
    fun `成长值和云贝都成功时一并记账`() {
        val fake = FakeTransport()
        fake.on("point/dailyTask", Fixtures.load("netease/daily_task_ok.json"))
        fake.on("pointmall/user/sign", Fixtures.load("netease/yunbei_ok.json"))

        val result = client(fake).runDaily(cookies, PlatformOptions(autoRenew = false)) {}

        assertTrue(result.success)
        assertEquals(2L, result.rewards["point"])
        assertEquals(5L, result.rewards["yunbei"])
        assertEquals("成长值 +2 · 云贝 +5", result.summary)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `今天已签仍然算成功`() {
        val fake = FakeTransport()
        fake.on("point/dailyTask", Fixtures.load("netease/daily_task_already.json"))
        fake.on("pointmall/user/sign", Fixtures.load("netease/yunbei_already.json"))

        val result = client(fake).runDaily(cookies, PlatformOptions(autoRenew = false)) {}

        assertTrue(result.success)
        assertEquals("今天已签 · 云贝已领", result.summary)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `301 明确报登录过期`() {
        val fake = FakeTransport()
        fake.on("point/dailyTask", Fixtures.load("netease/daily_task_expired.json"))

        val result = client(fake).runDaily(cookies, PlatformOptions(autoRenew = false)) {}

        assertTrue(result.sessionExpired)
        assertEquals(FailureKind.SESSION, result.errorKind)
        fake.assertAllRequestsMatched()
    }
}
