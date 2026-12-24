package com.heybox.checkin

import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 同一天「先失败、后核对成功」的合并规则。
 *
 * 签到请求可能已经成功，只是核对超时先写了一条失败记录；下一次进来看见
 * 今天已签到，必须把签到接口报的奖励补回增量，否则首页会一直显示 +0。
 */
class RunRecordTest {

    private val day = 1_793_000_000_000L

    private fun later(signed: Boolean = true, coinDelta: Long = 110, expDelta: Long? = 100) = RunRecord(
        at = day,
        executed = false,
        expDelta = expDelta,
        coinDelta = coinDelta,
        batteryDelta = null,
        exp = 1500,
        coin = 1010,
        battery = 5,
        level = 5,
        maxExp = 2000,
        signed = signed,
        taskStates = mapOf("sign" to "finish"),
    )

    @Test
    fun `失败记录被后续核对补上奖励`() {
        val failed = RunRecord.failure(day, "签到未确认到账", FailureKind.VERIFY)
        val merged = failed.withBalanceOnly(later())

        assertTrue(merged.executed)
        assertTrue(merged.signed)
        assertEquals(110L, merged.coinDelta)
        assertEquals(100L, merged.expDelta)
        assertNull(merged.error)
    }

    @Test
    fun `已有的正增量不会被后续刷新覆盖`() {
        val succeeded = later(signed = true, coinDelta = 300, expDelta = 90).copy(executed = true)
        val merged = succeeded.withBalanceOnly(later(coinDelta = 110, expDelta = 100))

        assertEquals(300L, merged.coinDelta)
        assertEquals(90L, merged.expDelta)
        assertTrue(merged.signed)
    }

    @Test
    fun `未知经验仍可由后续核对补齐`() {
        val upLevel = later(expDelta = null)
        val merged = upLevel.withBalanceOnly(later(expDelta = 100))

        assertEquals(100L, merged.expDelta)
    }

    @Test
    fun `后续核对不会抹掉当天的未入账结论`() {
        val unpaid = later(coinDelta = 0).copy(signUnpaid = true)
        // 当天再跑一次只刷新余额：未入账是签到那一次的结论，不能被后来的 0 覆盖
        assertTrue(unpaid.withBalanceOnly(later(coinDelta = 0)).signUnpaid)
        assertTrue(unpaid.withAnotherRun(later(coinDelta = 10)).signUnpaid)
        // 新的一天从未入账状态开始
        assertTrue(!later().signUnpaid)
    }

    /**
     * 平台账号每跑一次都会重做任务、重读账本：断网补跑把经验补上之后，
     * 不能还挂着第一次的「未入账」。
     */
    @Test
    fun `平台账号再跑一次时未入账以新结论为准`() {
        val unpaid = RunRecord.fromPlatform(
            at = day,
            platform = Platform.BILIBILI,
            success = true,
            summary = "经验 +0 · 经验未入账",
            rewards = mapOf("exp" to 0L),
            signUnpaid = true,
        )
        val paid = RunRecord.fromPlatform(
            at = day,
            platform = Platform.BILIBILI,
            success = true,
            summary = "经验 +10",
            rewards = mapOf("exp" to 10L),
        )

        assertFalse(unpaid.withAnotherRun(paid).signUnpaid)
        // 摘要也要跟着新的一次走，不能留着「· 经验未入账」
        assertEquals("经验 +10", unpaid.withAnotherRun(paid).summary)
        // 反过来也要能判上：这次读到 0，新结论就该是未入账
        assertTrue(paid.withAnotherRun(unpaid).signUnpaid)
    }

    @Test
    fun `同日重跑没有新余额时保留早上的余额快照`() {
        val first = RunRecord.fromPlatform(
            at = day,
            platform = Platform.SMZDM,
            success = true,
            summary = "签到成功 · 积分 +5",
            rewards = mapOf("points_add" to 5L, "points" to 100L),
            balance = 1234L,
        )
        val later = RunRecord.fromPlatform(
            at = day,
            platform = Platform.SMZDM,
            success = true,
            summary = "今日已签到",
            rewards = mapOf("signed" to 1L),
        )

        assertEquals(1234L, first.withAnotherRun(later).balance)
        assertEquals(1234L, first.withBalanceOnly(later).balance)
        assertEquals(100L, first.withAnotherRun(later).rewards["points"])
    }
}