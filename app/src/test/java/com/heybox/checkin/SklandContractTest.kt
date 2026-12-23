package com.heybox.checkin

import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.Platforms
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.core.platform.skland.SklandClient
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.Platform
import com.heybox.checkin.testing.FakeTransport
import com.heybox.checkin.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** 森空岛契约：Zonai 的 code 信封、过期与“问不到”的分界、oauth 自动换证。 */
class SklandContractTest {

    private fun client(fake: FakeTransport) = SklandClient(PlatformHttp(fake), "device-1", sleep = {})

    @Test
    fun `绑定角色成功响应判为有效`() {
        val fake = FakeTransport().apply {
            on("player/binding", Fixtures.load("skland/binding_ok.json"))
        }

        val result = client(fake).probeSession(mapOf("cred" to "cred-1", "token" to "token-1"))

        assertTrue(result is SessionProbeResult.Ok)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `code 401 且未登录判为过期`() {
        val fake = FakeTransport().apply {
            on("player/binding", Fixtures.load("skland/binding_expired.json"))
        }

        val result = client(fake).probeSession(mapOf("cred" to "cred-1", "token" to "token-1"))

        assertTrue(result is SessionProbeResult.Expired)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `断网是问不到不是掉登录`() {
        val fake = FakeTransport().apply {
            fail("player/binding", IOException("连接被重置"))
        }

        val result = Platforms.probeSessionWith(
            PlatformHttp(fake),
            Platform.SKLAND,
            mapOf("cred" to "cred-1", "token" to "token-1"),
            sklandDeviceId = "device-1",
        )

        val unavailable = result as SessionProbeResult.Unavailable
        assertEquals(FailureKind.NETWORK, unavailable.kind)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `cred 过期时用 oauth 换新并带回新凭据`() {
        var bindingCalls = 0
        val fake = FakeTransport().apply {
            on("player/binding") {
                bindingCalls++
                if (bindingCalls == 1) {
                    TransportResponse(Fixtures.load("skland/binding_expired.json"))
                } else {
                    TransportResponse(Fixtures.load("skland/binding_ok.json"))
                }
            }
            on("oauth2/v2/grant", Fixtures.load("skland/grant_ok.json"))
            on("generate_cred_by_code", Fixtures.load("skland/cred_ok.json"))
        }

        val result = client(fake).probeSession(
            mapOf("cred" to "stale", "token" to "stale", "oauth_token" to "oauth-1"),
        )

        assertTrue(result is SessionProbeResult.Ok)
        assertEquals("cred-2", (result as SessionProbeResult.Ok).refreshedCookies?.get("cred"))
        assertEquals("sign-2", result.refreshedCookies?.get("token"))
        fake.assertAllRequestsMatched()
    }
}
