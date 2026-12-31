package com.heybox.checkin

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.Platforms
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.Platform
import com.heybox.checkin.testing.FakeTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * 各平台的登录态探测。
 *
 * 最要紧的是把「凭据失效」和「问不到」分开：
 * 断网时不能报成登录过期，否则用户会被平白要求重登，当天的签到也跟着丢了。
 */
class SessionProbeTest {

    private fun probe(
        platform: Platform,
        fake: FakeTransport,
        cookies: Map<String, String> = emptyMap(),
    ): SessionProbeResult =
        Platforms.probeSessionWith(PlatformHttp(fake), platform, cookies)

    @Test
    fun `贴吧登录有效`() {
        val fake = FakeTransport()
        fake.on("dc/common/tbs", """{"is_login":1,"tbs":"tbs-value"}""")

        val result = probe(Platform.TIEBA, fake, mapOf("BDUSS" to "bduss"))

        assertTrue(result is SessionProbeResult.Ok)
    }

    @Test
    fun `贴吧未登录时判定为失效`() {
        val fake = FakeTransport()
        fake.on("dc/common/tbs", """{"is_login":0}""")

        val result = probe(Platform.TIEBA, fake, mapOf("BDUSS" to "bduss"))

        assertTrue(result is SessionProbeResult.Expired)
    }

    @Test
    fun `断网时只是问不到`() {
        val fake = FakeTransport()
        fake.fail("dc/common/tbs", IOException("连接被重置"))

        val result = probe(Platform.TIEBA, fake, mapOf("BDUSS" to "bduss"))

        val unavailable = result as SessionProbeResult.Unavailable
        assertEquals(FailureKind.NETWORK, unavailable.kind)
    }

    @Test
    fun `B 站按 nav 的登录态判断`() {
        val loggedIn = FakeTransport()
        loggedIn.on("web-interface/nav", """{"code":0,"data":{"isLogin":true,"mid":123}}""")
        assertTrue(probe(Platform.BILIBILI, loggedIn, mapOf("SESSDATA" to "s")) is SessionProbeResult.Ok)

        val guest = FakeTransport()
        guest.on("web-interface/nav", """{"code":0,"data":{"isLogin":false}}""")
        assertTrue(probe(Platform.BILIBILI, guest, mapOf("SESSDATA" to "s")) is SessionProbeResult.Expired)
    }

    @Test
    fun `网易云账号接口回 301 就是掉登录`() {
        val fake = FakeTransport()
        fake.on("nuser/account/get", """{"code":301,"message":"未登录"}""")

        val result = probe(Platform.NETEASE, fake, mapOf("MUSIC_U" to "m", "__csrf" to "c"))

        assertTrue(result is SessionProbeResult.Expired)
    }

    @Test
    fun `网易云能查到账号就是有效`() {
        val fake = FakeTransport()
        fake.on("nuser/account/get", """{"account":{"id":"123"},"profile":{"nickname":"n"}}""")

        val result = probe(Platform.NETEASE, fake, mapOf("MUSIC_U" to "m", "__csrf" to "c"))

        assertTrue(result is SessionProbeResult.Ok)
    }

    @Test
    fun `微博私有接口回 -100 就是掉登录`() {
        val fake = FakeTransport()
        fake.on("getPrivacy", """{"ok":-100}""")

        val result = probe(Platform.WEIBO, fake, mapOf("SUB" to "s"))

        assertTrue(result is SessionProbeResult.Expired)
    }

    @Test
    fun `杉果签到记录接口正常就是有效`() {
        val fake = FakeTransport()
        fake.on("clockIn/clockInfo", """{"success":true,"data":{"lastClockInAt":1}}""")

        val result = probe(Platform.SONKWO, fake, mapOf("access_token" to "t", "id" to "1"))

        assertTrue(result is SessionProbeResult.Ok)
    }

    @Test
    fun `杉果提示今天已签过时不算掉登录`() {
        val fake = FakeTransport()
        fake.on(
            "clockIn/clockInfo",
            """{"success":false,"messages":{"operation":"greater_than"},"errorMsg":"今天已经签到"}""",
        )

        val result = probe(Platform.SONKWO, fake, mapOf("access_token" to "t", "id" to "1"))

        assertTrue(result is SessionProbeResult.Ok)
    }

    @Test
    fun `天翼换会话被拒就是掉登录`() {
        val fake = FakeTransport()
        fake.fail(
            "getSessionForPC.action",
            HeyboxHttpException(400, """{"res_code":"UserInvalidOpenToken","res_message":"x"}"""),
        )

        val result = probe(
            Platform.CLOUD189,
            fake,
            mapOf("accessToken" to "A", "refreshToken" to "R"),
        )

        assertTrue(result is SessionProbeResult.Expired)
    }

    @Test
    fun `什么值得买能查到账号就是有效`() {
        val fake = FakeTransport()
        fake.on(
            "user-api.smzdm.com/vip",
            """{"error_code":"0","smzdm_id":"123","data":{"base":{"user_smzdm_id":"123","display_name":"n"}}}""",
        )

        val result = probe(Platform.SMZDM, fake, mapOf("sess" to "S"))

        assertTrue(result is SessionProbeResult.Ok)
    }

    @Test
    fun `什么值得买账号为 0 时判定为失效`() {
        val fake = FakeTransport()
        fake.on(
            "user-api.smzdm.com/vip",
            """{"error_code":"0","smzdm_id":"0","data":{"base":{"user_smzdm_id":"0"}}}""",
        )

        val result = probe(Platform.SMZDM, fake, mapOf("sess" to "S"))

        assertTrue(result is SessionProbeResult.Expired)
    }

    @Test
    fun `每个新平台都有探测入口`() {
        // 加平台时漏了 probe 分支，这里就会漏出来
        for (platform in Platform.entries) {
            // 小黑盒与自定义配方不走通用探测通道：小黑盒在 SessionHealth 单独探测，
            // 自定义配方没有固定的会话探测接口（在配方里用 TEST_RECIPE 试运行）
            if (platform == Platform.HEYBOX || platform == Platform.CUSTOM) continue
            val result = probe(platform, FakeTransport())
            assertTrue("$platform 没有探测入口", result !is SessionProbeResult.Unsupported)
        }
    }
}
