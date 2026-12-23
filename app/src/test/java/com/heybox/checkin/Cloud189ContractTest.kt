package com.heybox.checkin

import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.core.platform.cloud189.Cloud189Client
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.testing.FakeTransport
import com.heybox.checkin.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 天翼云盘契约：换会话、isSign 语义、刷新失败与业务繁忙。 */
class Cloud189ContractTest {

    private fun client(fake: FakeTransport) = Cloud189Client(PlatformHttp(fake))

    @Test
    fun `换会话成功并签到带回空间`() {
        val fake = FakeTransport().apply {
            on("getSessionForPC.action", Fixtures.load("cloud189/session_ok.json"))
            on("userSign.action", Fixtures.load("cloud189/sign_ok.json"))
            on("getUserSizeInfo.action", Fixtures.load("cloud189/size_ok.json"))
        }

        val result = client(fake).runDaily(
            mapOf("accessToken" to "ACCESS-OLD", "refreshToken" to "REFRESH-OLD"),
            PlatformOptions(),
            {},
        )

        assertTrue(result.success)
        assertEquals(1L, result.rewards["signed"])
        assertEquals(30L, result.rewards["bonus"])
        assertEquals("finish", result.tasks["sign"])
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `isSign 为 true 表示今天已签过`() {
        val fake = FakeTransport().apply {
            on("getSessionForPC.action", Fixtures.load("cloud189/session_ok.json"))
            on("userSign.action", Fixtures.load("cloud189/sign_already.json"))
            on("getUserSizeInfo.action", Fixtures.load("cloud189/size_ok.json"))
        }

        val result = client(fake).runDaily(
            mapOf("accessToken" to "ACCESS-OLD"),
            PlatformOptions(),
            {},
        )

        assertTrue(result.success)
        assertEquals("天翼云盘 今日已签到", result.summary)
        assertFalse(result.rewards.containsKey("bonus"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `会话被拒判为登录过期`() {
        val fake = FakeTransport().apply {
            on("getSessionForPC.action", Fixtures.load("cloud189/session_rejected.json"))
        }

        val result = client(fake).probeSession(mapOf("accessToken" to "ACCESS-OLD"))

        assertTrue(result is SessionProbeResult.Expired)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `系统繁忙是暂时问不到不是掉登录`() {
        val fake = FakeTransport().apply {
            on("getSessionForPC.action", """{"res_code":"SystemBusy","res_message":"系统繁忙"}""")
        }

        val result = client(fake).probeSession(mapOf("accessToken" to "ACCESS-OLD"))

        val unavailable = result as SessionProbeResult.Unavailable
        // 系统繁忙不是 SESSION；具体归 SERVER 还是 OTHER 不改变「不许要求重登」的结论
        assertFalse(unavailable.kind == FailureKind.SESSION)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `refresh token 被拒时判为登录过期`() {
        val fake = FakeTransport().apply {
            on("getSessionForPC.action", Fixtures.load("cloud189/session_rejected.json"))
            on("refreshToken.do", """{"result":-117,"msg":"refresh token expired"}""")
        }

        val result = client(fake).probeSession(
            mapOf("accessToken" to "ACCESS-OLD", "refreshToken" to "REFRESH-OLD"),
        )

        assertTrue(result is SessionProbeResult.Expired)
        fake.assertAllRequestsMatched()
    }
}
