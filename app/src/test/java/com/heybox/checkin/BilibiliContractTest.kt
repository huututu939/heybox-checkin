package com.heybox.checkin

import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.Platforms
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.core.platform.bilibili.BilibiliClient
import com.heybox.checkin.data.Platform
import com.heybox.checkin.testing.FakeTransport
import com.heybox.checkin.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** B 站：nav 登录态与今日经验流水的固定响应契约。 */
class BilibiliContractTest {

    private fun probe(fake: FakeTransport): SessionProbeResult =
        Platforms.probeSessionWith(
            PlatformHttp(fake),
            Platform.BILIBILI,
            mapOf("SESSDATA" to "s"),
        )

    @Test
    fun `nav 正常时登录态为有效`() {
        val fake = FakeTransport()
        fake.on("web-interface/nav", Fixtures.load("bilibili/nav_ok.json"))

        assertTrue(probe(fake) is SessionProbeResult.Ok)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `nav 游客态判为失效`() {
        val fake = FakeTransport()
        fake.on("web-interface/nav", Fixtures.load("bilibili/nav_guest.json"))

        assertTrue(probe(fake) is SessionProbeResult.Expired)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `经验流水只统计当天并识别观看分享`() {
        val fake = FakeTransport()
        fake.on("exp/log", Fixtures.load("bilibili/exp_log_today.json"))

        val now = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai")).apply {
            set(2026, Calendar.JANUARY, 2, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val progress = BilibiliClient(PlatformHttp(fake)).todayProgress(mapOf("SESSDATA" to "s"), now)

        assertEquals(10L, progress?.exp)
        assertTrue(progress?.watched == true)
        assertTrue(progress?.shared == true)
        fake.assertAllRequestsMatched()
    }

    @Test
    fun `空经验流水不会当成错误`() {
        val fake = FakeTransport()
        fake.on("exp/log", Fixtures.load("bilibili/exp_log_empty.json"))

        val progress = BilibiliClient(PlatformHttp(fake)).todayProgress(mapOf("SESSDATA" to "s"))

        assertEquals(0L, progress?.exp)
        fake.assertAllRequestsMatched()
    }
}
