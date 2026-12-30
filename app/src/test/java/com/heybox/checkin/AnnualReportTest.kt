package com.heybox.checkin

import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AnnualTier
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.buildAnnualReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AnnualReportTest {

    private val zone = ZoneId.systemDefault()

    private fun at(year: Int, month: Int, day: Int): Long =
        LocalDate.of(year, month, day).atTime(9, 10).atZone(zone).toInstant().toEpochMilli()

    private fun done(year: Int, month: Int, day: Int, platform: Platform = Platform.HEYBOX) =
        RunRecord.fromPlatform(
            at = at(year, month, day),
            platform = platform,
            success = true,
            summary = "签到成功",
            // 按平台真实的增量 key 造：B 站是 exp，其它平台用 points 代表有收益
            rewards = when (platform) {
                Platform.HEYBOX -> emptyMap()
                Platform.BILIBILI -> mapOf("exp" to 15)
                else -> mapOf("points" to 5)
            },
        )

    private fun account(ref: AccountRef) = AccountEntry(
        ref = ref,
        label = ref.id,
        platform = ref.platform,
        slot = ref.slot,
        expired = false,
        paused = false,
        hasCredentials = true,
    )

    @Test
    fun `年度摘要按天去重并统计平台和奖励`() {
        val heybox = account(AccountRef.heybox(0))
        val bili = account(AccountRef(Platform.BILIBILI, 0))
        val history = mapOf(
            heybox.ref to listOf(
                done(2026, 1, 1),
                done(2026, 1, 2),
                done(2026, 12, 31),
            ),
            bili.ref to listOf(
                done(2026, 1, 1, Platform.BILIBILI),
            ),
        )
        val summary = buildAnnualReport(listOf(heybox, bili), history, 2026, at(2027, 1, 2))
        assertEquals(3, summary.signedDays)
        assertEquals(2, summary.platforms)
        assertEquals(1, summary.rewardDays)
        assertEquals(3, summary.topPlatforms.first().days)
        assertTrue(summary.topPlatforms.any { it.platform == Platform.BILIBILI })
    }

    @Test
    fun `年度等级按整年签到天数`() {
        assertEquals(AnnualTier.BRONZE, AnnualTier.fromDays(100))
        assertEquals(AnnualTier.SILVER, AnnualTier.fromDays(250))
        assertEquals(AnnualTier.GOLD, AnnualTier.fromDays(365))
    }
}
