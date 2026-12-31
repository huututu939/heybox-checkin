package com.heybox.checkin

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.core.platform.workbuddy.WorkBuddyClient
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.runRecordFromJson
import com.heybox.checkin.data.toJsonObject
import com.heybox.checkin.testing.FakeTransport
import com.heybox.checkin.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * WorkBuddy 契约：官方插件授权登录、每日签到、续期与探测。
 *
 * 这里只测签到那条线，成长中心领奖有自己的一份契约测试（[WorkBuddyGrowthContractTest]）。
 *
 * 夹具按 L0NE-6/WorkBuddy-Daily 与 88lin/workbuddy-auto-signin 的公开响应形状构造；
 * accessToken、uid、积分全是测试假值，真实响应要等真机验证后再补。
 */
class WorkBuddyContractTest {

    private fun cookies(): Map<String, String> = mapOf(
        "accessToken" to "test-access-token",
        "refreshToken" to "test-refresh-token",
        "uid" to "test-uid-001",
        "domain" to "www.workbuddy.cn",
        "nickname" to "测试用户",
    )

    private fun client(fake: FakeTransport) =
        WorkBuddyClient(PlatformHttp(fake), sleep = {})

    private fun FakeTransport.checkinRoutes(
        status: String = "workbuddy/status_unsigned.json",
        claim: String = "workbuddy/claim_ok.json",
    ): FakeTransport {
        on("checkin-activity-status", Fixtures.load(status))
        on("daily-checkin", Fixtures.load(claim))
        on("get-user-resource-summary", Fixtures.load("workbuddy/balance_summary.json"))
        return this
    }

    @Test
    fun `签到成功并读到连签与积分余额`() {
        val fake = FakeTransport().apply { checkinRoutes() }

        val result = client(fake).runDaily(cookies(), PlatformOptions(growth = false)) {}

        assertTrue(result.success)
        assertEquals("WorkBuddy 签到成功 · +100 积分 · 连签 3 天 · 积分余额 531", result.summary)
        assertEquals("finish", result.tasks["checkin"])
        assertEquals(100L, result.rewards["credit"])
        assertEquals(3L, result.rewards["days"])
        assertEquals(531L, result.balance)
        assertTrue(fake.requests.any { it.url.contains("daily-checkin") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `今日已签不重复领取`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status", Fixtures.load("workbuddy/status_signed.json"))
            on("get-user-resource-summary", Fixtures.load("workbuddy/balance_summary.json"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions(growth = false)) {}

        assertTrue(result.success)
        assertEquals("WorkBuddy 今日已签到 · 连签 3 天 · 积分余额 531", result.summary)
        assertEquals("finish", result.tasks["checkin"])
        assertEquals(3L, result.rewards["days"])
        assertTrue(fake.requests.none { it.url.contains("daily-checkin") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `没有签到活动按跳过处理而不是失败`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status", Fixtures.load("workbuddy/status_no_activity.json"))
            on("get-user-resource-summary", Fixtures.load("workbuddy/balance_summary.json"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions(growth = false)) {}

        assertTrue(result.success)
        assertEquals("skipped", result.tasks["checkin"])
        assertTrue(result.summary.contains("当前没有签到活动"))
        assertEquals(531L, result.balance)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `状态接口没有活动 data 也按跳过处理`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status", Fixtures.load("workbuddy/status_no_data.json"))
            on("get-user-resource-summary", Fixtures.load("workbuddy/balance_summary.json"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions(growth = false)) {}

        assertTrue(result.success)
        assertEquals("skipped", result.tasks["checkin"])
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `企业账号不支持签到按跳过处理`() {
        val fake = FakeTransport().apply {
            checkinRoutes(claim = "workbuddy/claim_enterprise.json")
            on("get-user-resource-summary", Fixtures.load("workbuddy/balance_summary.json"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions(growth = false)) {}

        assertTrue(result.success)
        assertEquals("skipped", result.tasks["checkin"])
        assertEquals("WorkBuddy 企业账号不支持个人签到 · 积分余额 531", result.summary)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `领取成功但积分延迟入账算成功`() {
        val fake = FakeTransport().apply {
            checkinRoutes(claim = "workbuddy/claim_delayed.json")
            on("get-user-resource-summary", Fixtures.load("workbuddy/balance_summary.json"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions(growth = false)) {}

        assertTrue(result.success)
        assertEquals("finish", result.tasks["checkin"])
        assertEquals("WorkBuddy 签到成功（积分稍后入账） · 连签 4 天 · 积分余额 531", result.summary)
        assertEquals(4L, result.rewards["days"])
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `领取已签到回执按完成处理`() {
        var calls = 0
        val fake = FakeTransport().apply {
            on("checkin-activity-status") {
                calls++
                TransportResponse(
                    Fixtures.load(
                        if (calls == 1) "workbuddy/status_unsigned.json"
                        else "workbuddy/status_signed.json",
                    ),
                )
            }
            on("daily-checkin", Fixtures.load("workbuddy/claim_already.json"))
            on("get-user-resource-summary", Fixtures.load("workbuddy/balance_summary.json"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions(growth = false)) {}

        assertTrue(result.success)
        assertEquals("finish", result.tasks["checkin"])
        assertEquals("WorkBuddy 今日已签到 · 连签 3 天 · 积分余额 531", result.summary)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `领取 429 处理中回查已签算成功`() {
        var calls = 0
        val fake = FakeTransport().apply {
            on("checkin-activity-status") { request ->
                if (calls++ == 0) {
                    TransportResponse(Fixtures.load("workbuddy/status_unsigned.json"))
                } else {
                    TransportResponse(Fixtures.load("workbuddy/status_signed.json"))
                }
            }
            on("daily-checkin") { throw HeyboxHttpException(429, Fixtures.load("workbuddy/claim_in_flight.json")) }
            on("get-user-resource-summary", Fixtures.load("workbuddy/balance_summary.json"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions(growth = false)) {}

        assertTrue(result.success)
        assertEquals("finish", result.tasks["checkin"])
        assertTrue(result.summary.startsWith("WorkBuddy 今日已签到"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `领取 429 处理中回查仍未签返回核对`() {
        var calls = 0
        val fake = FakeTransport().apply {
            on("checkin-activity-status") {
                calls++
                TransportResponse(Fixtures.load("workbuddy/status_unsigned.json"))
            }
            on("daily-checkin") { throw HeyboxHttpException(429, Fixtures.load("workbuddy/claim_in_flight.json")) }
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions(growth = false)) {}

        assertFalse(result.success)
        assertEquals(FailureKind.VERIFY, result.errorKind)
        assertTrue(result.error.orEmpty().contains("处理中"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `领取 500 稍后重试返回服务失败`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status", Fixtures.load("workbuddy/status_unsigned.json"))
            on("daily-checkin") { throw HeyboxHttpException(500, Fixtures.load("workbuddy/claim_retry.json")) }
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions(growth = false)) {}

        assertFalse(result.success)
        assertEquals(FailureKind.SERVER, result.errorKind)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `状态 401 自动续期后重试成功并带回新令牌`() {
        var first = true
        val fake = FakeTransport().apply {
            on("checkin-activity-status") {
                if (first) {
                    first = false
                    throw HeyboxHttpException(401, "Unauthorized")
                }
                TransportResponse(Fixtures.load("workbuddy/status_unsigned.json"))
            }
            on("daily-checkin", Fixtures.load("workbuddy/claim_ok.json"))
            on("get-user-resource-summary", Fixtures.load("workbuddy/balance_summary.json"))
            on("token/refresh", Fixtures.load("workbuddy/refresh_ok.json"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions(growth = false)) {}

        assertTrue(result.success)
        assertEquals("new-access-token", result.refreshedCookies?.get("accessToken"))
        assertEquals("new-refresh-token", result.refreshedCookies?.get("refreshToken"))
        assertEquals("www.workbuddy.cn", result.refreshedCookies?.get("domain"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `续期被拒返回登录过期`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status") { throw HeyboxHttpException(401, "Unauthorized") }
            on("token/refresh", Fixtures.load("workbuddy/refresh_rejected.json"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions(growth = false)) {}

        assertFalse(result.success)
        assertTrue(result.sessionExpired)
        assertEquals(FailureKind.SESSION, result.errorKind)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `没有 accessToken 直接判过期不发请求`() {
        val fake = FakeTransport()

        val result = client(fake).runDaily(emptyMap(), PlatformOptions(growth = false)) {}

        assertFalse(result.success)
        assertTrue(result.sessionExpired)
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `断网是网络失败不是掉登录`() {
        val fake = FakeTransport().apply {
            fail("checkin-activity-status", IOException("no network"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions(growth = false)) {}

        assertFalse(result.success)
        assertFalse(result.sessionExpired)
        assertEquals(FailureKind.NETWORK, result.errorKind)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `请求带 Bearer 与 WorkBuddy 身份头且不带 Cookie`() {
        val fake = FakeTransport().apply { checkinRoutes() }

        client(fake).runDaily(cookies(), PlatformOptions(growth = false)) {}

        val status = fake.requests.first { it.url.contains("checkin-activity-status") }
        assertEquals("Bearer test-access-token", status.headers["Authorization"])
        assertEquals("test-uid-001", status.headers["X-User-Id"])
        assertEquals("www.workbuddy.cn", status.headers["X-Domain"])
        assertEquals("1", status.headers["X-CodeBuddy-Request"])
        assertEquals("XMLHttpRequest", status.headers["X-Requested-With"])
        assertEquals("zh-CN", status.headers["Accept-Language"])
        assertEquals("WorkBuddy/5.11.3", status.headers["User-Agent"])
        assertEquals("https://www.workbuddy.cn", status.headers["Origin"])
        assertEquals("https://www.workbuddy.cn/", status.headers["Referer"])
        assertNull(status.headers["Cookie"])
        assertFalse(status.headers["X-Machine-ID"].orEmpty().isBlank())
        assertFalse(status.headers["X-Session-ID"].orEmpty().isBlank())
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `余额汇总失败时回退逐包求和`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status", Fixtures.load("workbuddy/status_signed.json"))
            on("get-user-resource-summary") { throw HeyboxHttpException(404, "not found") }
            on("get-user-resource", Fixtures.load("workbuddy/balance_resource.json"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions(growth = false)) {}

        assertTrue(result.success)
        // min(400.5, 300.2) + 100 = 400；向下取整
        assertEquals(400L, result.balance)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `余额接口全挂不影响签到成功`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status", Fixtures.load("workbuddy/status_unsigned.json"))
            on("daily-checkin", Fixtures.load("workbuddy/claim_ok.json"))
            fail("get-user-resource-summary", IOException("no network"))
            fail("get-user-resource", IOException("no network"))
        }

        val result = client(fake).runDaily(cookies(), PlatformOptions(growth = false)) {}

        assertTrue(result.success)
        assertNull(result.balance)
        assertEquals("WorkBuddy 签到成功 · +100 积分 · 连签 3 天", result.summary)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `登录 start 返回 state 与 authUrl`() {
        val fake = FakeTransport().apply {
            on("plugin/auth/state", Fixtures.load("workbuddy/login_state_ok.json"))
        }

        val start = client(fake).startLogin()

        assertEquals("test-state", start?.state)
        assertEquals(
            "https://www.codebuddy.cn/login?platform=workbuddy&state=test-state",
            start?.authUrl,
        )
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `登录轮询未授权返回 null`() {
        val fake = FakeTransport().apply {
            on("plugin/auth/token", Fixtures.load("workbuddy/login_token_pending.json"))
        }

        assertNull(client(fake).pollLogin("test-state"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `登录轮询拿到令牌后在账号信息接口取 uid 与昵称`() {
        val fake = FakeTransport().apply {
            on("plugin/auth/token", Fixtures.load("workbuddy/login_token_ok.json"))
            on("plugin/login/account", Fixtures.load("workbuddy/login_account_ok.json"))
        }

        val c = client(fake)
        val token = c.pollLogin("test-state")
        val auth = c.finishLogin("test-state", token!!)

        assertEquals("test-access-token", auth?.cookies?.get("accessToken"))
        assertEquals("test-refresh-token", auth?.cookies?.get("refreshToken"))
        assertEquals("test-uid-001", auth?.accountId)
        assertEquals("测试用户", auth?.displayName)
        assertEquals("www.workbuddy.cn", auth?.cookies?.get("domain"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `账号信息接口挂了用 JWT 兜底`() {
        val payload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
            """{"sub":"jwt-uid-9","iss":"https://www.codebuddy.cn/auth/realms/copilot","nickname":"JWT 用户","exp":4102444800}"""
                .toByteArray(),
        )
        val jwt = "eyJhbGciOiJSUzI1NiJ9.$payload.signature"
        val fake = FakeTransport().apply {
            on("plugin/login/account") { throw IOException("boom") }
        }

        val auth = client(fake).finishLogin(
            "test-state",
            WorkBuddyClient.LoginToken(jwt, "rt", "", 3600),
        )

        assertEquals("jwt-uid-9", auth?.accountId)
        assertEquals("JWT 用户", auth?.displayName)
        assertEquals("www.codebuddy.cn", auth?.cookies?.get("domain"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `probeSession 登录有效`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status", Fixtures.load("workbuddy/status_signed.json"))
        }

        assertTrue(client(fake).probeSession(cookies()) is SessionProbeResult.Ok)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `probeSession 401 续期成功后返回新凭据`() {
        var first = true
        val fake = FakeTransport().apply {
            on("checkin-activity-status") {
                if (first) {
                    first = false
                    throw HeyboxHttpException(401, "Unauthorized")
                }
                TransportResponse(Fixtures.load("workbuddy/status_signed.json"))
            }
            on("token/refresh", Fixtures.load("workbuddy/refresh_ok.json"))
        }

        val result = client(fake).probeSession(cookies())

        assertTrue(result is SessionProbeResult.Ok)
        assertEquals(
            "new-access-token",
            (result as SessionProbeResult.Ok).refreshedCookies?.get("accessToken"),
        )
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `probeSession 续期被拒判过期`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status") { throw HeyboxHttpException(401, "Unauthorized") }
            on("token/refresh", Fixtures.load("workbuddy/refresh_rejected.json"))
        }

        assertTrue(client(fake).probeSession(cookies()) is SessionProbeResult.Expired)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `probeSession 断网不算过期`() {
        val fake = FakeTransport().apply {
            fail("checkin-activity-status", IOException("no network"))
        }

        val result = client(fake).probeSession(cookies())

        assertTrue(result is SessionProbeResult.Unavailable)
        assertEquals(FailureKind.NETWORK, (result as SessionProbeResult.Unavailable).kind)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `任务状态写进历史再读回来不丢`() {
        val record = RunRecord.fromPlatform(
            at = 1_700_000_000_000L,
            platform = Platform.WORKBUDDY,
            success = true,
            summary = "WorkBuddy 当前没有签到活动",
            tasks = mapOf("checkin" to "skipped"),
            balance = 531L,
        )

        val restored = runRecordFromJson(record.toJsonObject())

        assertEquals("skipped", restored?.taskStates?.get("checkin"))
        assertEquals("workbuddy", restored?.platform)
        assertEquals(531L, restored?.balance)
    }

    private fun intlCookies(): Map<String, String> = mapOf(
        "accessToken" to "test-intl-access-token",
        "refreshToken" to "test-intl-refresh-token",
        "uid" to "test-intl-uid-001",
        "domain" to "www.workbuddy.ai",
        "nickname" to "Intl User",
        "region" to "intl",
    )

    @Test
    fun `区域可从旧凭据域名推断`() {
        assertEquals(WorkBuddyClient.Region.CN, WorkBuddyClient.regionOf(cookies()))
        assertEquals(WorkBuddyClient.Region.INTL, WorkBuddyClient.regionOf(mapOf("domain" to "workbuddy.ai")))
        assertEquals(WorkBuddyClient.Region.INTL, WorkBuddyClient.regionOf(intlCookies()))
        assertEquals("test-uid-001", WorkBuddyClient.accountIdOf(cookies()))
        assertEquals("intl:test-intl-uid-001", WorkBuddyClient.accountIdOf(intlCookies().minus("region")))
    }

    @Test
    fun `国际版登录走 workbuddy-ai 并写入 region 与账号前缀`() {
        val fake = FakeTransport().apply {
            on("plugin/auth/state", Fixtures.load("workbuddy/intl_login_state_ok.json"))
            on("plugin/auth/token", Fixtures.load("workbuddy/intl_login_token_ok.json"))
            on("plugin/login/account", Fixtures.load("workbuddy/intl_login_account_ok.json"))
        }
        val c = client(fake)
        val start = c.startLogin(WorkBuddyClient.Region.INTL)
        assertEquals("intl-state-001", start?.state)
        assertEquals(
            "https://www.workbuddy.ai/login?platform=workbuddy-ai&state=intl-state-001",
            start?.authUrl,
        )
        val stateReq = fake.requests.first()
        assertTrue(stateReq.url, stateReq.url.startsWith("https://www.workbuddy.ai/"))
        assertTrue(stateReq.url, stateReq.url.contains("platform=workbuddy-ai"))
        assertEquals("www.workbuddy.ai", stateReq.headers["X-Domain"])
        assertEquals("true", stateReq.headers["X-No-Authorization"])

        val token = c.pollLogin("intl-state-001", WorkBuddyClient.Region.INTL)
        val auth = c.finishLogin("intl-state-001", token!!, WorkBuddyClient.Region.INTL)
        assertEquals("intl:intl-uid-001", auth?.accountId)
        assertEquals("intl", auth?.cookies?.get("region"))
        assertEquals("www.workbuddy.ai", auth?.cookies?.get("domain"))
        assertEquals("Intl User", auth?.displayName)
        assertTrue(fake.requests.none { it.url.contains("codebuddy.cn") || it.url.contains("workbuddy.cn") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `国际版账号信息接口失败回退 plugin account`() {
        val fake = FakeTransport().apply {
            on("/v2/plugin/login/account") { TransportResponse("{\"code\":500,\"msg\":\"err\"}", status = 500) }
            on("/v2/plugin/account", Fixtures.load("workbuddy/intl_login_account_ok.json"))
        }
        val auth = client(fake).finishLogin(
            "intl-state-001",
            WorkBuddyClient.LoginToken(
                "test-intl-access-token",
                "test-intl-refresh-token",
                "www.workbuddy.ai",
                3600,
            ),
            WorkBuddyClient.Region.INTL,
        )
        assertEquals("intl:intl-uid-001", auth?.accountId)
        assertEquals("Intl User", auth?.displayName)
        assertEquals("intl", auth?.cookies?.get("region"))
        assertTrue(fake.requests.any { it.url.endsWith("/v2/plugin/account?state=intl-state-001") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `国际版签到成功并解析月度累计与奖励`() {
        val fake = FakeTransport().apply {
            on("/v2/billing/meter/checkin-activity-status", Fixtures.load("workbuddy/intl_status_unsigned.json"))
            on("/v2/billing/meter/daily-checkin", Fixtures.load("workbuddy/intl_claim_bonus.json"))
            on("get-user-resource-summary", Fixtures.load("workbuddy/intl_balance_summary.json"))
        }
        val result = client(fake).runDaily(intlCookies(), PlatformOptions(growth = true)) {}

        assertTrue(result.error ?: "", result.success)
        assertEquals(
            "WorkBuddy 签到成功 · +75 积分（含月度奖励 +50） · 本月累计 3 天 · 积分余额 19",
            result.summary,
        )
        assertEquals(mapOf("checkin" to "finish"), result.tasks)
        assertEquals(75L, result.rewards["credit"])
        assertEquals(3L, result.rewards["month_days"])
        assertEquals(50L, result.rewards["bonus"])
        assertNull(result.rewards["growth"])
        assertNull(result.rewards["days"])
        assertEquals(19L, result.balance)
        assertTrue(
            fake.requests.none {
                it.url.contains("growth") || it.url.contains("workbuddy.cn") || it.url.contains("codebuddy.cn")
            },
        )
        val statusReq = fake.requests.first()
        assertTrue(statusReq.url, statusReq.url.startsWith("https://www.workbuddy.ai/"))
        assertEquals("Bearer test-intl-access-token", statusReq.headers["Authorization"])
        assertEquals("test-intl-uid-001", statusReq.headers["X-User-Id"])
        assertEquals("www.workbuddy.ai", statusReq.headers["X-Domain"])
        assertEquals(
            "WorkBuddyAI/5.12.5 workbuddy-ai/5.12.5 Chrome/138.0.7204.251 Electron/37.10.3",
            statusReq.headers["User-Agent"],
        )
        assertEquals("5.12.5", statusReq.headers["X-Client-Version"])
        assertEquals("windows", statusReq.headers["X-Client-Platform"])
        assertEquals("workbuddy-ai", statusReq.headers["X-Client-Product"])
        assertEquals(32, statusReq.headers["X-Request-ID"]?.length)
        assertNull(statusReq.headers["Cookie"])
        assertNull(statusReq.headers["X-Device-Token"])
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `国际版状态和领取在 v2 404 时回退无 v2 路径`() {
        val fake = FakeTransport().apply {
            on("/v2/billing/meter/checkin-activity-status") { throw HeyboxHttpException(404, "{}") }
            on("/billing/meter/checkin-activity-status", Fixtures.load("workbuddy/intl_status_unsigned.json"))
            on("/v2/billing/meter/daily-checkin") { throw HeyboxHttpException(404, "{}") }
            on("/billing/meter/daily-checkin", Fixtures.load("workbuddy/intl_claim_ok.json"))
            on("get-user-resource-summary", Fixtures.load("workbuddy/intl_balance_summary.json"))
        }
        val result = client(fake).runDaily(intlCookies(), PlatformOptions(growth = false)) {}

        assertTrue(result.error ?: "", result.success)
        assertEquals("WorkBuddy 签到成功 · +25 积分 · 本月累计 1 天 · 积分余额 19", result.summary)
        assertTrue(fake.requests.any { it.url.endsWith("/v2/billing/meter/checkin-activity-status") })
        assertTrue(fake.requests.any { it.url.endsWith("/billing/meter/checkin-activity-status") })
        assertTrue(fake.requests.any { it.url.endsWith("/billing/meter/daily-checkin") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `国际版今日已签不重复领取`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status", Fixtures.load("workbuddy/intl_status_signed.json"))
            on("get-user-resource-summary", Fixtures.load("workbuddy/intl_balance_summary.json"))
        }
        val result = client(fake).runDaily(intlCookies(), PlatformOptions(growth = true)) {}

        assertTrue(result.error ?: "", result.success)
        assertEquals("WorkBuddy 今日已签到 · 本月累计 3 天 · 积分余额 19", result.summary)
        assertEquals("finish", result.tasks["checkin"])
        assertEquals(75L, result.rewards["credit"])
        assertEquals(3L, result.rewards["month_days"])
        assertEquals(50L, result.rewards["bonus"])
        assertTrue(fake.requests.none { it.url.contains("daily-checkin") || it.url.contains("growth") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `国际版领取返回 1001 按已签处理`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status", Fixtures.load("workbuddy/intl_status_unsigned.json"))
            on("daily-checkin") {
                TransportResponse(Fixtures.load("workbuddy/intl_claim_already.json"), status = 400)
            }
            on("get-user-resource-summary", Fixtures.load("workbuddy/intl_balance_summary.json"))
        }
        val result = client(fake).runDaily(intlCookies(), PlatformOptions(growth = false)) {}

        assertTrue(result.error ?: "", result.success)
        assertEquals("finish", result.tasks["checkin"])
        assertTrue(result.summary, result.summary.contains("今日已签到"))
        assertEquals(1, fake.requests.count { it.url.contains("daily-checkin") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `国际版活动未开按跳过处理`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status", Fixtures.load("workbuddy/intl_status_no_activity.json"))
            on("get-user-resource-summary", Fixtures.load("workbuddy/intl_balance_summary.json"))
        }
        val result = client(fake).runDaily(intlCookies(), PlatformOptions(growth = false)) {}

        assertTrue(result.error ?: "", result.success)
        assertEquals("skipped", result.tasks["checkin"])
        assertTrue(result.summary.contains("当前没有签到活动"))
        assertTrue(fake.requests.none { it.url.contains("daily-checkin") })
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `国际版风控码 11140 判失败`() {
        val fake = FakeTransport().apply {
            on("checkin-activity-status") {
                TransportResponse("{\"code\":11140,\"msg\":\"risk\"}", status = 200)
            }
        }
        val result = client(fake).runDaily(intlCookies(), PlatformOptions(growth = false)) {}

        assertFalse(result.success)
        assertEquals(FailureKind.RATE_LIMIT, result.errorKind)
        assertTrue(result.error.orEmpty().contains("风控"))
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `国际版探测 401 续期走国际主机并写回`() {
        var first = true
        val fake = FakeTransport().apply {
            on("checkin-activity-status") {
                if (first) {
                    first = false
                    throw HeyboxHttpException(401, "Unauthorized")
                }
                TransportResponse(Fixtures.load("workbuddy/intl_status_signed.json"))
            }
            on("token/refresh", Fixtures.load("workbuddy/intl_refresh_ok.json"))
        }
        val result = client(fake).probeSession(intlCookies())

        assertTrue(result is SessionProbeResult.Ok)
        val refreshed = (result as SessionProbeResult.Ok).refreshedCookies
        assertEquals("new-intl-access-token", refreshed?.get("accessToken"))
        assertEquals("new-intl-refresh-token", refreshed?.get("refreshToken"))
        assertEquals("intl", refreshed?.get("region"))
        val refreshReq = fake.requests.first { it.url.contains("token/refresh") }
        assertTrue(refreshReq.url, refreshReq.url.startsWith("https://www.workbuddy.ai/"))
        assertEquals("test-intl-refresh-token", refreshReq.headers["X-Refresh-Token"])
        assertEquals("www.workbuddy.ai", refreshReq.headers["X-Domain"])
        fake.assertAllRequestsMatched()
    }
}
