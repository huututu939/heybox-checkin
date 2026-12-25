package com.heybox.checkin

import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.ui.rewardTrend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 记录页的走势图。
 *
 * 小黑盒原来就有「H 币余额」那条线，其它平台没有——
 * 数据其实早就在 `rewards` 里，只是没人去画。
 */
class RewardTrendTest {

    private fun record(
        at: Long,
        platform: Platform = Platform.HEYBOX,
        coin: Long = 0L,
        balance: Long? = null,
        rewards: Map<String, Long> = emptyMap(),
    ) = RunRecord.fromPlatform(
        at = at,
        platform = platform,
        success = true,
        summary = "摘要",
        rewards = rewards,
        balance = balance,
    ).copy(coin = coin, platform = platform.id)

    private val day = 86_400_000L
    private val now = 1_797_000_000_000L

    @Test
    fun `小黑盒画 H 币余额折线`() {
        val history = (0 until 10).map { i -> record(at = now - (9 - i) * day, coin = 100L + i * 10) }

        val trend = rewardTrend(Platform.HEYBOX, history)

        assertNotNull(trend)
        assertTrue(trend!!.title.contains("H 币余额"))
        assertEquals(190L, trend.value)
        assertEquals(90L, trend.delta)
        assertTrue(!trend.asBars)
        assertEquals(10, trend.points.size)
    }

    @Test
    fun `B 站画 B 币余额折线`() {
        val history = (0 until 5).map { i ->
            record(at = now - (4 - i) * day, platform = Platform.BILIBILI, balance = 400L + i * 5)
        }

        val trend = rewardTrend(Platform.BILIBILI, history)

        assertNotNull(trend)
        assertTrue(trend!!.title.contains("B 币余额"))
        assertEquals(420L, trend.value)
        assertEquals(20L, trend.delta)
        assertTrue(!trend.asBars)
    }

    @Test
    fun `B 站没有余额数据时不画折线`() {
        val history = (0 until 5).map { i ->
            record(at = now - (4 - i) * day, platform = Platform.BILIBILI, rewards = mapOf("exp" to 10L))
        }

        // 没有余额就退回每日收益
        val trend = rewardTrend(Platform.BILIBILI, history)

        assertNotNull(trend)
        assertTrue(trend!!.asBars)
    }

    @Test
    fun `贴吧画每天签了几个吧`() {
        val today = java.time.LocalDate.now()
        val history = (0 until 3).map { i ->
            val at = today.minusDays(i.toLong()).atStartOfDay(java.time.ZoneId.systemDefault())
                .toInstant().toEpochMilli()
            record(at = at, platform = Platform.TIEBA, rewards = mapOf("forums" to 28L))
        }

        val trend = rewardTrend(Platform.TIEBA, history)

        assertNotNull(trend)
        assertTrue(trend!!.asBars)
        assertEquals(30, trend.points.size)
        assertEquals(84L, trend.value)
        assertEquals("签了 3 天", trend.note)
        // 每日趋势带日期文案：和柱子一一对应，最后一天是今天
        assertEquals(30, trend.labels?.size)
        assertTrue(trend.labels!!.last().contains("月"))
    }

    @Test
    fun `网易云画每天的成长值`() {
        val today = java.time.LocalDate.now()
        val history = (0 until 4).map { i ->
            val at = today.minusDays(i.toLong()).atStartOfDay(java.time.ZoneId.systemDefault())
                .toInstant().toEpochMilli()
            record(at = at, platform = Platform.NETEASE, rewards = mapOf("point" to 2L))
        }

        val trend = rewardTrend(Platform.NETEASE, history)

        assertNotNull(trend)
        assertTrue(trend!!.title.contains("每日成长值"))
        assertEquals(8L, trend.value)
    }

    @Test
    fun `天翼云盘画每天领到的空间`() {
        val today = java.time.LocalDate.now()
        val history = (0 until 3).map { i ->
            val at = today.minusDays(i.toLong()).atStartOfDay(java.time.ZoneId.systemDefault())
                .toInstant().toEpochMilli()
            // 已签过的那天没有 bonus，只有标记；不能把那天算成 0 以外的任何数
            val rewards = if (i == 0) mapOf("signed" to 1L) else mapOf("signed" to 1L, "bonus" to 30L)
            record(at = at, platform = Platform.CLOUD189, rewards = rewards)
        }

        val trend = rewardTrend(Platform.CLOUD189, history)

        assertNotNull(trend)
        assertTrue(trend!!.asBars)
        assertTrue(trend.title.contains("每日签到空间"))
        assertEquals(60L, trend.value)
        assertEquals("签了 2 天", trend.note)
    }

    @Test
    fun `什么值得买画金币余额折线`() {
        val history = (0 until 5).map { i ->
            record(at = now - (4 - i) * day, platform = Platform.SMZDM, balance = 1_200L + i * 3)
        }

        val trend = rewardTrend(Platform.SMZDM, history)

        assertNotNull(trend)
        assertTrue(trend!!.title.contains("金币余额"))
        assertEquals(1_212L, trend.value)
        assertEquals(12L, trend.delta)
        assertTrue(!trend.asBars)
    }

    @Test
    fun `什么数据都没有就不画`() {
        assertNull(rewardTrend(Platform.WEIBO, emptyList()))
        // 只有签到标记、没有空间奖励：没有可画的东西
        assertNull(
            rewardTrend(
                Platform.CLOUD189,
                listOf(record(at = now, platform = Platform.CLOUD189, rewards = mapOf("signed" to 1L))),
            ),
        )
    }
}
