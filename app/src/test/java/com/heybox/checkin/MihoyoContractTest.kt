package com.heybox.checkin

import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.mihoyo.MihoyoClient
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.testing.FakeTransport
import com.heybox.checkin.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 米游社：角色签到与社区打卡的固定响应契约。 */
class MihoyoContractTest {

    private val cookies = mapOf(
        "ltoken" to "lt",
        "ltuid" to "aid",
        "stoken" to "st",
        "stuid" to "aid",
    )

    private fun client(fake: FakeTransport) =
        MihoyoClient(PlatformHttp(fake), deviceId = "device-1", sleep = {})

    @Test
    fun `角色签到和社区打卡成功时分别记账`() {
        val fake = FakeTransport()
        fake.on("getUserGameRolesByCookie", Fixtures.load("mihoyo/roles_ok.json"))
        fake.on("luna/hk4e/info", Fixtures.load("mihoyo/luna_info_unsigned.json"))
        fake.on("luna/hk4e/sign", Fixtures.load("mihoyo/luna_sign_ok.json"))
        fake.on("apihub/app/api/signIn", Fixtures.load("mihoyo/bbs_sign_ok.json"))

        val result = client(fake).runDaily(
            cookies,
            PlatformOptions(games = setOf("genshin"), bbsSign = true),
        ) {}

        assertTrue(result.success)
        assertEquals(1L, result.rewards["signed"])
        assertEquals(1L, result.rewards["roles"])
        assertEquals(1L, result.rewards["bbs"])
        assertEquals(50L, result.rewards["bbs_points"])
        assertTrue(result.summary.contains("社区打卡 成功"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `星布谷地签到走 hyg 路径`() {
        val fake = FakeTransport()
        // 角色路由要写具体的 game_biz：通用片段会先命中所有游戏的角色请求
        fake.on("game_biz=hyg_cn", Fixtures.load("mihoyo/roles_hyg_ok.json"))
        fake.on("luna/hyg/info", Fixtures.load("mihoyo/luna_hyg_info_unsigned.json"))
        fake.on("luna/hyg/sign", Fixtures.load("mihoyo/luna_hyg_sign_ok.json"))

        val result = client(fake).runDaily(
            cookies,
            PlatformOptions(games = setOf("hyg")),
        ) {}

        assertTrue(result.success)
        assertEquals(1L, result.rewards["signed"])
        assertEquals(1L, result.rewards["roles"])
        assertEquals("星布谷地 1/1", result.summary)
        assertEquals("finish", result.tasks["hyg"])
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `社区打卡 1034 是人机验证不是掉登录`() {
        val fake = FakeTransport()
        fake.on("apihub/app/api/signIn", Fixtures.load("mihoyo/bbs_sign_captcha.json"))

        val result = client(fake).runDaily(
            cookies,
            PlatformOptions(games = emptySet(), bbsSign = true),
        ) {}

        assertEquals(false, result.success)
        assertEquals(FailureKind.CAPTCHA, result.errorKind)
        assertEquals(false, result.sessionExpired)
        fake.assertAllRequestsMatched()
    }
}
