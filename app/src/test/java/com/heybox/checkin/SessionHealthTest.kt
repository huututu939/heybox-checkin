package com.heybox.checkin

import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.HealthState
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.SessionHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 登录态体检的判定逻辑。
 *
 * 最要紧的一条：断网、限流、服务端故障只能算「问不到」，不能算登录失效——
 * 一次断网就把账号说成过期，用户会被平白要求重登，还会丢掉当天的签到。
 */
class SessionHealthTest {

    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun entry(
        platform: Platform = Platform.NETEASE,
        slot: Int = 0,
        expired: Boolean = false,
        hasCredentials: Boolean = true,
        expiresAt: Long? = null,
    ) = AccountEntry(
        ref = AccountRef(platform, slot),
        label = "${platform.label}·账号",
        platform = platform,
        slot = slot,
        expired = expired,
        paused = false,
        hasCredentials = hasCredentials,
        expiresAt = expiresAt,
    )

    @Test
    fun `凭据有效时状态是正常`() {
        val health = SessionHealth.evaluate(
            listOf(entry()),
            mapOf(AccountRef(Platform.NETEASE, 0) to SessionProbeResult.Ok()),
            now,
        )

        assertEquals(HealthState.OK, health.single().state)
        assertEquals("正常", health.single().detail)
    }

    @Test
    fun `网络不通时不能判成登录过期`() {
        val health = SessionHealth.evaluate(
            listOf(entry()),
            mapOf(
                AccountRef(Platform.NETEASE, 0) to
                    SessionProbeResult.Unavailable(FailureKind.NETWORK, "网络不通"),
            ),
            now,
        )

        assertEquals(HealthState.UNKNOWN, health.single().state)
        assertEquals("网络不通", health.single().detail)
    }

    @Test
    fun `限流与服务端故障同样只是问不到`() {
        val refs = listOf(AccountRef(Platform.NETEASE, 0), AccountRef(Platform.NETEASE, 1))
        val health = SessionHealth.evaluate(
            listOf(entry(slot = 0), entry(slot = 1)),
            mapOf(
                refs[0] to SessionProbeResult.Unavailable(FailureKind.RATE_LIMIT, "太频繁"),
                refs[1] to SessionProbeResult.Unavailable(FailureKind.SERVER, "服务异常"),
            ),
            now,
        )

        assertEquals(listOf(HealthState.UNKNOWN, HealthState.UNKNOWN), health.map { it.state })
    }

    @Test
    fun `服务端明确说失效才标过期`() {
        val health = SessionHealth.evaluate(
            listOf(entry()),
            mapOf(
                AccountRef(Platform.NETEASE, 0) to
                    SessionProbeResult.Expired("登录已过期"),
            ),
            now,
        )

        assertEquals(HealthState.EXPIRED, health.single().state)
        assertEquals("登录已过期", health.single().detail)
    }

    @Test
    fun `快到期时提示还剩几天`() {
        val health = SessionHealth.evaluate(
            listOf(entry(expiresAt = now + 2 * day)),
            mapOf(AccountRef(Platform.NETEASE, 0) to SessionProbeResult.Ok()),
            now,
        )

        assertEquals(HealthState.EXPIRING, health.single().state)
        assertEquals("登录 2 天后到期", health.single().detail)
    }

    @Test
    fun `超过三天的到期时间不算快到期`() {
        val health = SessionHealth.evaluate(
            listOf(entry(expiresAt = now + 10 * day)),
            mapOf(AccountRef(Platform.NETEASE, 0) to SessionProbeResult.Ok()),
            now,
        )

        assertEquals(HealthState.OK, health.single().state)
    }

    @Test
    fun `没有探测入口时如实说不支持`() {
        val health = SessionHealth.evaluate(
            listOf(entry()),
            mapOf(AccountRef(Platform.NETEASE, 0) to SessionProbeResult.Unsupported),
            now,
        )

        assertEquals(HealthState.UNSUPPORTED, health.single().state)
    }

    @Test
    fun `本地已标过期时即使这次没探测也仍然是过期`() {
        val health = SessionHealth.evaluate(listOf(entry(expired = true)), emptyMap(), now)

        assertEquals(HealthState.EXPIRED, health.single().state)
    }

    @Test
    fun `没到期就没有剩余天数`() {
        assertNull(SessionHealth.daysLeft(null, now))
        assertEquals(3, SessionHealth.daysLeft(now + 3 * day + 1000L, now))
    }

    @Test
    fun `探测换到的新凭据不管结论是什么都要交出去写回`() {
        val fresh = mapOf(
            "access_token" to "tok-2",
            "refresh_token" to "rt-2",
            "access_token_expires_in" to "1800000000000",
        )
        assertEquals(fresh, SessionHealth.refreshedOf(SessionProbeResult.Ok(fresh)))
        assertEquals(fresh, SessionHealth.refreshedOf(SessionProbeResult.Expired("过期", fresh)))
        assertEquals(
            fresh,
            SessionHealth.refreshedOf(
                SessionProbeResult.Unavailable(FailureKind.NETWORK, "断网", fresh),
            ),
        )
        assertNull(SessionHealth.refreshedOf(SessionProbeResult.Ok()))
        assertNull(SessionHealth.refreshedOf(SessionProbeResult.Unsupported))
    }
}
