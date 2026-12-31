package com.heybox.checkin

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.workbuddy.WorkBuddyClient
import com.heybox.checkin.core.platform.workbuddy.WorkBuddyGrowthClient
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.testing.FakeTransport
import com.heybox.checkin.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * WorkBuddy 成长中心的契约：只领服务端已判定完成的奖励，不造事件。
 *
 * 夹具按 L0NE-6/WorkBuddy-Daily 与 88lin/workbuddy-auto-signin 的公开响应形状构造；
 * 令牌、uid、积分全是测试假值。
 *
 * 路由注册顺序有讲究：[FakeTransport] 是「先注册先匹配」，
 * 而 `/v2/activity/growth/tasks` 是 `/v2/activity/growth/tasks/{code}/claim` 的前缀，
 * 所以具体的先注册、通用的后注册。
 */
class WorkBuddyGrowthContractTest {

    private fun cookies(): Map<String, String> = mapOf(
        "accessToken" to "test-access-token",
        "refreshToken" to "test-refresh-token",
        "uid" to "test-uid-001",
        "domain" to "www.workbuddy.cn",
        "nickname" to "测试用户",
    )

    private fun growth(fake: FakeTransport) =
        WorkBuddyGrowthClient(PlatformHttp(fake))

    /**
     * 常规布景：任务表三处、礼包两处、活动页三处、补登两处、兑换两处、
     * 盲盒两处、Buddy 三处全都配好，每条路线都给「完成态」。
     */
    private fun FakeTransport.growthRoutes(
        streak: String = "workbuddy/growth_streak.json",
        travel: String = "workbuddy/growth_travel_arrived.json",
        claim: String = "workbuddy/growth_claim_ok.json",
    ): FakeTransport {
        // 领奖路径必须排在任务列表路径之前
        on("/tasks/accept", Fixtures.load(claim))
        on("/tasks/Design_Canvas/claim", Fixtures.load(claim))
        on("/tasks/Sequential_Tasks_1/claim", Fixtures.load(claim))
        on("/tasks/Level_Task_1/claim", Fixtures.load(claim))
        on("/portal/activity/tasks/Campaign_Task_1/claim") {
            TransportResponse(Fixtures.load("workbuddy/growth_campaign_claim.json"))
        }
        // 任务表：小程序口径要靠请求头区分，同一个地址回两份不同的数据
        on("/v2/activity/growth/tasks") { request ->
            TransportResponse(
                if (request.headers["X-Client-Platform"] == "miniprogram") {
                    Fixtures.load("workbuddy/growth_tasks_mp.json")
                } else {
                    Fixtures.load("workbuddy/growth_tasks.json")
                },
            )
        }
        on("/activity/growth/tasks", Fixtures.load("workbuddy/growth_tasks_level.json"))
        // 礼包与补偿
        on("/billing/meter/check-gift-claimed", Fixtures.load("workbuddy/growth_gift_status.json"))
        on("/billing/meter/claim-gift", Fixtures.load("workbuddy/growth_gift_claim_ok.json"))
        on("/billing/meter/compensation-status") {
            TransportResponse(Fixtures.load("workbuddy/growth_compensation_status.json"))
        }
        on("/billing/meter/claim-compensation") {
            TransportResponse(Fixtures.load("workbuddy/growth_compensation_claim_ok.json"))
        }
        // 活动页
        on("/v2/activity/workbuddy/banner", Fixtures.load("workbuddy/growth_banner.json"))
        on("/portal/activity/tasks", Fixtures.load("workbuddy/growth_campaign_tasks.json"))
        // 补登
        on("/v2/activity/growth/streak", Fixtures.load(streak))
        on("/v2/activity/growth/heatmap", Fixtures.load("workbuddy/growth_heatmap.json"))
        on("/v2/activity/growth/makeup-cards/use", Fixtures.load("workbuddy/growth_makeup_ok.json"))
        // 兑换
        on("/v2/activity/growth/redeem/summary", Fixtures.load("workbuddy/growth_redeem_summary.json"))
        on("/v2/activity/growth/redeem", Fixtures.load("workbuddy/growth_redeem_ok.json"))
        // 盲盒
        on("/v2/activity/growth/lottery/chances", Fixtures.load("workbuddy/growth_lottery_chances.json"))
        on("/v2/activity/growth/lottery/draw", Fixtures.load("workbuddy/growth_lottery_draw.json"))
        // Buddy
        on("/v2/activity/growth/buddy/travel/status", Fixtures.load(travel))
        on("/v2/activity/growth/buddy/travel/claim") {
            TransportResponse(Fixtures.load("workbuddy/growth_travel_claim.json"))
        }
        on("/v2/activity/growth/buddy/quota", Fixtures.load("workbuddy/growth_buddy_quota.json"))
        on("/v2/activity/growth/buddy/open", Fixtures.load("workbuddy/growth_buddy_open.json"))
        return this
    }

    @Test
    fun `领到已完成任务的奖励`() {
        val fake = FakeTransport().apply { growthRoutes() }

        val outcome = growth(fake).run(cookies()) {}

        assertEquals("finish", outcome.tasks["growth"])
        assertTrue("任务奖没领到：${outcome.details}", outcome.details.any { it.contains("设计创意模式") })
        // 只有真正完成的才领：接了单没做完的那个不能碰
        assertFalse(
            "不该去领没做完的任务",
            outcome.details.any { it.contains("和AI聊天5次") },
        )
        // 已经领过的也不再领一次
        assertFalse(
            "不该去领已经领过的任务",
            outcome.details.any { it.contains("领取Buddy") },
        )
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `等级任务也要领`() {
        val fake = FakeTransport().apply { growthRoutes() }

        val outcome = growth(fake).run(cookies()) {}

        assertTrue(
            "等级任务没领到：${outcome.details}",
            outcome.details.any { it.contains("等级任务一") },
        )
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `小程序口径的任务表也读`() {
        val fake = FakeTransport().apply { growthRoutes() }

        growth(fake).run(cookies()) {}

        assertTrue(
            "小程序口径的任务表没读",
            fake.requests.any {
                it.headers["X-Client-Platform"] == "miniprogram" &&
                    it.url.contains("/v2/activity/growth/tasks")
            },
        )
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `领新手礼包与一次性补偿`() {
        val fake = FakeTransport().apply { growthRoutes() }

        val outcome = growth(fake).run(cookies()) {}

        assertEquals("finish", outcome.tasks["gift"])
        assertTrue("礼包没领：${outcome.details}", outcome.details.any { it.contains("新手礼包") })
        assertTrue("补偿没领：${outcome.details}", outcome.details.any { it.contains("补偿积分") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `领活动页达标奖励`() {
        val fake = FakeTransport().apply { growthRoutes() }

        val outcome = growth(fake).run(cookies()) {}

        assertTrue("活动奖励没领：${outcome.details}", outcome.details.any { it.contains("活动奖励") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `断登时用补登卡补一天`() {
        val fake = FakeTransport().apply { growthRoutes() }

        val outcome = growth(fake).run(cookies()) {}

        assertEquals("finish", outcome.tasks["makeup"])
        assertTrue("补登没做：${outcome.details}", outcome.details.any { it.contains("补登 2026-12-27") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `没有补登卡就不补`() {
        val fake = FakeTransport().apply {
            growthRoutes(streak = "workbuddy/growth_streak_no_card.json")
        }

        val outcome = growth(fake).run(cookies()) {}

        assertEquals("skipped", outcome.tasks["makeup"])
        assertFalse(fake.requests.any { it.url.contains("makeup-cards/use") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `连登兑换只换解锁的档位`() {
        val fake = FakeTransport().apply { growthRoutes() }

        val outcome = growth(fake).run(cookies()) {}

        assertEquals("finish", outcome.tasks["redeem"])
        assertTrue("兑换没做：${outcome.details}", outcome.details.any { it.contains("入门") })
        // 进阶与巅峰没有解锁，不能去换
        assertFalse(outcome.details.any { it.contains("进阶") })
        assertFalse(outcome.details.any { it.contains("巅峰") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `兑换档位标识是七天不是数字`() {
        val fake = FakeTransport().apply { growthRoutes() }

        growth(fake).run(cookies()) {}

        val redeem = fake.requests.firstOrNull {
            it.url.contains("/v2/activity/growth/redeem") && it.body != null
        }
        assertTrue("没发兑换请求", redeem != null)
        assertTrue(
            "兑换的 tier 传错了：${redeem?.body}",
            redeem?.body?.contains("\"tier\":\"7d\"") == true,
        )
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `有抽奖机会就开一次盲盒`() {
        val fake = FakeTransport().apply { growthRoutes() }

        val outcome = growth(fake).run(cookies()) {}

        assertEquals("finish", outcome.tasks["lottery"])
        assertTrue("盲盒没开：${outcome.details}", outcome.details.any { it.contains("开盲盒") })
        // 一轮最多抽一次，剩下的机会留给下一轮
        assertEquals(1, fake.requests.count { it.url.contains("/lottery/draw") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `盲盒请求带防重放令牌`() {
        val fake = FakeTransport().apply { growthRoutes() }

        growth(fake).run(cookies()) {}

        val draw = fake.requests.first { it.url.contains("/lottery/draw") }
        assertTrue("抽奖请求没带 client_token：${draw.body}", draw.body?.contains("client_token") == true)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `领Buddy旅行礼物并开Buddy盲盒`() {
        val fake = FakeTransport().apply { growthRoutes() }

        val outcome = growth(fake).run(cookies()) {}

        assertEquals("finish", outcome.tasks["buddy"])
        assertTrue("旅行礼物没领：${outcome.details}", outcome.details.any { it.contains("旅行礼物") })
        assertTrue("Buddy 盲盒没开：${outcome.details}", outcome.details.any { it.contains("Buddy 盲盒") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `Buddy还在路上就不领礼物也不开盒`() {
        val fake = FakeTransport().apply {
            growthRoutes(travel = "workbuddy/growth_travel_traveling.json")
        }

        val outcome = growth(fake).run(cookies()) {}

        assertEquals("skipped", outcome.tasks["buddy"])
        assertFalse(fake.requests.any { it.url.contains("/buddy/travel/claim") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `已经领过的任务如实说已领过`() {
        val fake = FakeTransport().apply {
            growthRoutes(claim = "workbuddy/growth_claim_already.json")
        }

        val outcome = growth(fake).run(cookies()) {}

        assertTrue(
            "已领过要如实说：${outcome.details}",
            outcome.details.any { it.contains("已领过") },
        )
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `企业账号整个成长中心跳过`() {
        val fake = FakeTransport().apply {
            on("/v2/activity/growth/tasks") {
                throw HeyboxHttpException(403, Fixtures.load("workbuddy/growth_enterprise.json"))
            }
        }

        val outcome = growth(fake).run(cookies()) {}

        assertEquals("skipped", outcome.tasks["growth"])
        assertTrue("企业号要有说明：${outcome.note}", outcome.note?.contains("企业") == true)
        assertEquals(0L, outcome.credits)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `成长中心接口全都不通时不影响当天签到`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status", Fixtures.load("workbuddy/status_signed.json"))
            on("get-user-resource-summary", Fixtures.load("workbuddy/balance_summary.json"))
            on("/v2/activity/growth/tasks") { throw HeyboxHttpException(404, "{}") }
        }

        val result = WorkBuddyClient(PlatformHttp(fake), sleep = {})
            .runDaily(cookies(), PlatformOptions(growth = true)) {}

        assertTrue("签到不该被成长中心拖死", result.success)
        assertEquals("finish", result.tasks["checkin"])
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `关掉成长中心就只签到`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status", Fixtures.load("workbuddy/status_signed.json"))
            on("get-user-resource-summary", Fixtures.load("workbuddy/balance_summary.json"))
        }

        val result = WorkBuddyClient(PlatformHttp(fake), sleep = {})
            .runDaily(cookies(), PlatformOptions(growth = false)) {}

        assertTrue(result.success)
        assertFalse(
            "关掉后不该再打成长中心",
            fake.requests.any { it.url.contains("/activity/growth/") },
        )
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `成长中心的积分算进今日总账`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status", Fixtures.load("workbuddy/status_signed.json"))
            on("get-user-resource-summary", Fixtures.load("workbuddy/balance_summary.json"))
            growthRoutes()
        }

        val result = WorkBuddyClient(PlatformHttp(fake), sleep = {})
            .runDaily(cookies(), PlatformOptions(growth = true)) {}

        assertTrue(result.success)
        assertTrue("成长积分没记进总账：${result.rewards}", (result.rewards["growth"] ?: 0L) > 0L)
        assertTrue("摘要里要带上成长积分：${result.summary}", result.summary.contains("成长 +"))
        assertEquals(531L, result.balance)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `成长中心断网时签到照样算成功`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status", Fixtures.load("workbuddy/status_signed.json"))
            on("get-user-resource-summary", Fixtures.load("workbuddy/balance_summary.json"))
            fail("/v2/activity/growth/tasks", IOException("连接超时"))
        }

        val result = WorkBuddyClient(PlatformHttp(fake), sleep = {})
            .runDaily(cookies(), PlatformOptions(growth = true)) {}

        assertTrue("签到不该被断网拖死", result.success)
        assertEquals("finish", result.tasks["checkin"])
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `国际版即使开着成长选项也不请求成长中心`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status", Fixtures.load("workbuddy/intl_status_signed.json"))
            on("get-user-resource-summary", Fixtures.load("workbuddy/intl_balance_summary.json"))
        }
        val intl = mapOf(
            "accessToken" to "test-intl-access-token",
            "refreshToken" to "test-intl-refresh-token",
            "uid" to "test-intl-uid-001",
            "domain" to "www.workbuddy.ai",
            "nickname" to "Intl User",
            "region" to "intl",
        )

        val result = WorkBuddyClient(PlatformHttp(fake), sleep = {})
            .runDaily(intl, PlatformOptions(growth = true)) {}

        assertTrue(result.error ?: "", result.success)
        assertEquals(mapOf("checkin" to "finish"), result.tasks)
        assertNull(result.rewards["growth"])
        assertNull(result.rewards["energy"])
        assertTrue(fake.requests.none { it.url.contains("growth") })
        fake.assertAllRequestsMatched()
    }
}
