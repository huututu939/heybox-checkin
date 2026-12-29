package com.heybox.checkin

import com.heybox.checkin.data.AchievementCodec
import com.heybox.checkin.data.AchievementStored
import com.heybox.checkin.data.AnnualSummary
import com.heybox.checkin.data.AnnualTier
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.PlatformDays
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AchievementCodecTest {

    @Test
    fun `成就状态 JSON 往返保留解锁时间和已读`() {
        val data = AchievementStored(
            unlockedAt = mapOf("first" to 1767000000000L, "streak7" to 1767000001000L),
            seen = setOf("first"),
            annual = mapOf(
                2026 to AnnualSummary(
                    year = 2026,
                    signedDays = 361,
                    longestStreak = 88,
                    platforms = 18,
                    rewardDays = 301,
                    topPlatforms = listOf(PlatformDays(Platform.HEYBOX, 361), PlatformDays(Platform.BILIBILI, 320)),
                    tier = AnnualTier.GOLD,
                ),
            ),
        )
        val decoded = AchievementCodec.decode(AchievementCodec.encode(data))
        assertEquals(data.unlockedAt, decoded.unlockedAt)
        assertEquals(data.seen, decoded.seen)
        assertEquals(data.annual[2026], decoded.annual[2026])
    }

    @Test
    fun `坏 JSON 按空数据处理`() {
        assertTrue(AchievementCodec.decode("not json").unlockedAt.isEmpty())
        assertTrue(AchievementCodec.decode("").seen.isEmpty())
    }

    @Test
    fun `年度等级按签到天数分档`() {
        assertEquals(AnnualTier.NONE, AnnualTier.fromDays(0))
        assertEquals(AnnualTier.BRONZE, AnnualTier.fromDays(100))
        assertEquals(AnnualTier.SILVER, AnnualTier.fromDays(250))
        assertEquals(AnnualTier.GOLD, AnnualTier.fromDays(365))
    }

    @Test
    fun `未知平台在年度归档里退回小黑盒`() {
        val raw = """{"schema":1,"annual":{"2026":{"year":2026,"signed_days":100,"longest_streak":10,"platforms":2,"reward_days":5,"tier":"BRONZE","top_platforms":[{"platform":"unknown","days":3}]}}}"""
        val decoded = AchievementCodec.decode(raw)
        assertEquals(Platform.HEYBOX, decoded.annual[2026]?.topPlatforms?.first()?.platform)
    }
}
