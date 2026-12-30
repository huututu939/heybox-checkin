package com.heybox.checkin

import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.ui.RewardRows
import com.heybox.checkin.ui.TodayGain
import com.heybox.checkin.ui.splitGains
import com.heybox.checkin.ui.todayGains
import com.heybox.checkin.ui.todayGainRefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 今日收益汇总。
 *
 * 三条规矩：
 * - **按平台一行**：积分在什么值得买和 OPPO 是两种币，加起来是假的；
 * - **同平台多账号合并**：它们是同一种币，可以相加；
 * - **只算今天拿到的增量**：余额、连签天数、签到计数都不是今天赚的。
 */
class TodayGainsTest {

    private fun platformRecord(
        platform: Platform,
        rewards: Map<String, Long> = emptyMap(),
        summary: String = "",
        at: Long = 1_797_000_000_000L,
    ) = RunRecord.fromPlatform(
        at = at,
        platform = platform,
        success = true,
        summary = summary,
        rewards = rewards,
    )

    @Test
    fun `同平台的两个账号合并成一行`() {
        val gains = todayGains(
            mapOf(
                AccountRef(Platform.BILIBILI, 0) to
                    platformRecord(Platform.BILIBILI, mapOf("exp" to 15L)),
                AccountRef(Platform.BILIBILI, 1) to
                    platformRecord(Platform.BILIBILI, mapOf("exp" to 5L)),
            ),
        )
        assertEquals(1, gains.size)
        assertEquals(listOf("经验 +20"), gains[0].lines)
    }

    @Test
    fun `不同平台不合并`() {
        val gains = todayGains(
            mapOf(
                AccountRef(Platform.BILIBILI, 0) to
                    platformRecord(Platform.BILIBILI, mapOf("exp" to 15L)),
                AccountRef(Platform.SMZDM, 0) to
                    platformRecord(Platform.SMZDM, mapOf("points_add" to 128L)),
            ),
        )
        assertEquals(2, gains.size)
        assertEquals(Platform.BILIBILI, gains[0].platform)
        assertEquals(listOf("经验 +15"), gains[0].lines)
        assertEquals(Platform.SMZDM, gains[1].platform)
        assertEquals(listOf("积分 +128"), gains[1].lines)
    }

    @Test
    fun `余额不算今天的收益`() {
        // 金币余额、碎银余额、补签卡都是账户里有多少，不是今天赚到的
        val gains = todayGains(
            mapOf(
                AccountRef(Platform.SMZDM, 0) to platformRecord(
                    Platform.SMZDM,
                    mapOf(
                        "signed" to 1L,
                        "days" to 6L,
                        "points_add" to 5L,
                        "gold" to 1234L,
                        "silver" to 56L,
                        "cards" to 1L,
                    ),
                ),
            ),
        )
        assertEquals(listOf("积分 +5"), gains[0].lines)
    }

    @Test
    fun `连签天数与签到计数不算今天的收益`() {
        val gains = todayGains(
            mapOf(
                AccountRef(Platform.TIEBA, 0) to
                    platformRecord(Platform.TIEBA, mapOf("forums" to 28L)),
                AccountRef(Platform.OPPO, 0) to
                    platformRecord(Platform.OPPO, mapOf("signed" to 1L, "points" to 5L, "days" to 12L)),
            ),
        )
        // 贴吧没有可计量的收益，不该出现在收益卡里
        assertEquals(1, gains.size)
        assertEquals(Platform.OPPO, gains[0].platform)
        assertEquals(listOf("积分 +5"), gains[0].lines)
    }

    @Test
    fun `没有可计量收益的平台不出现`() {
        val gains = todayGains(
            mapOf(
                AccountRef(Platform.TIEBA, 0) to
                    platformRecord(Platform.TIEBA, mapOf("forums" to 28L)),
            ),
        )
        assertTrue(gains.isEmpty())
    }

    @Test
    fun `投币是花出去的币不算收益`() {
        val gains = todayGains(
            mapOf(
                AccountRef(Platform.BILIBILI, 0) to
                    platformRecord(Platform.BILIBILI, mapOf("exp" to 15L, "coin" to 2L)),
            ),
        )
        assertEquals(listOf("经验 +15"), gains[0].lines)
    }

    @Test
    fun `空间按平台分列不合并`() {
        // 天翼云盘和夸克的空间不是一回事
        val gains = todayGains(
            mapOf(
                AccountRef(Platform.CLOUD189, 0) to
                    platformRecord(Platform.CLOUD189, mapOf("bonus" to 1024L)),
                AccountRef(Platform.QUARK, 0) to
                    platformRecord(Platform.QUARK, mapOf("bonus" to 30L)),
            ),
        )
        assertEquals(2, gains.size)
        assertEquals(listOf("空间 +1024 MB"), gains[0].lines)
        assertEquals(listOf("空间 +30 MB"), gains[1].lines)
    }

    @Test
    fun `小黑盒走顶层 delta`() {
        val record = RunRecord.from(
            snapshot = com.heybox.checkin.core.TaskSnapshot(
                tasks = emptyList(),
                exp = 100L,
                coin = 500L,
                battery = 10L,
                level = 1L,
                maxExp = 100L,
            ),
            signed = true,
        ).copy(expDelta = 90L, coinDelta = 300L, batteryDelta = 1L)
        val gains = todayGains(mapOf(AccountRef(Platform.HEYBOX, 0) to record))
        assertEquals(1, gains.size)
        assertEquals(listOf("经验 +90", "H币 +300", "电池 +1"), gains[0].lines)
    }

    @Test
    fun `经验算不准时不报数`() {
        // 小黑盒跨多级升级时 expDelta 是 null：宁可不说，也不要说错
        val record = RunRecord.from(
            snapshot = com.heybox.checkin.core.TaskSnapshot(
                tasks = emptyList(),
                exp = 100L,
                coin = 500L,
                battery = 10L,
                level = 1L,
                maxExp = 100L,
            ),
            signed = true,
        ).copy(expDelta = null, coinDelta = 300L)
        val gains = todayGains(mapOf(AccountRef(Platform.HEYBOX, 0) to record))
        assertEquals(1, gains.size)
        assertEquals(listOf("H币 +300"), gains[0].lines)
    }

    @Test
    fun `零增量不占一行也不出平台`() {
        // 经验还没结算时 B 站会给出 exp = 0；不能显示「经验 +0」或把平台算进收益卡
        val records = mapOf(
            AccountRef(Platform.BILIBILI, 0) to platformRecord(Platform.BILIBILI, mapOf("exp" to 0L)),
        )
        assertTrue(todayGains(records).isEmpty())
        assertTrue(todayGainRefs(records).isEmpty())
    }

    @Test
    fun `记录页的明细文案没有变`() {
        // 收益卡只收增量，但记录页日历要照旧显示余额与连签天数
        val rows = RewardRows.rows(
            Platform.SMZDM,
            com.heybox.checkin.ui.WeekCell(
                monthDay = "12/29",
                monthLabel = "12月",
                weekday = "二",
                state = com.heybox.checkin.ui.DayState.DONE,
                today = true,
                time = "09:10",
                executed = true,
                expDelta = null,
                coinDelta = 0L,
                batteryDelta = null,
                platform = Platform.SMZDM,
                rewards = mapOf(
                    "points_add" to 5L,
                    "days" to 6L,
                    "gold" to 1234L,
                    "silver" to 56L,
                    "cards" to 1L,
                ),
            ),
        )
        assertEquals(
            listOf("积分 +5", "连签 6 天", "金币余额 1234", "碎银余额 56", "补签卡 1"),
            rows,
        )
    }

    @Test
    fun `卡上只放得下几个平台其余收着`() {
        val gains = (1..9).map {
            TodayGain(Platform.BILIBILI, listOf("经验 +$it"))
        }
        val (shown, rest) = splitGains(gains, 5)
        assertEquals(5, shown.size)
        assertEquals(4, rest)
        val (all, none) = splitGains(gains.take(3), 5)
        assertEquals(3, all.size)
        assertEquals(0, none)
    }

    @Test
    fun `搜索的只看有收益按账号判断`() {
        val refs = mapOf(
            AccountRef(Platform.BILIBILI, 0) to platformRecord(Platform.BILIBILI, mapOf("exp" to 15L)),
            AccountRef(Platform.BILIBILI, 1) to platformRecord(Platform.BILIBILI, mapOf("exp" to 0L)),
            AccountRef(Platform.TIEBA, 0) to platformRecord(Platform.TIEBA, mapOf("forums" to 28L)),
        )
        assertEquals(setOf(AccountRef(Platform.BILIBILI, 0)), todayGainRefs(refs))
    }
}
