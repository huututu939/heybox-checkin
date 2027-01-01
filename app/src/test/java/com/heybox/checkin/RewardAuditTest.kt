package com.heybox.checkin

import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.canAuditReward
import com.heybox.checkin.data.reconcileRecord
import com.heybox.checkin.data.rewardAuditReport
import com.heybox.checkin.data.unpaidStreak
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class RewardAuditTest {

    private fun at(daysAgo: Int, hour: Int = 9): Long = Calendar.getInstance().apply {
        add(Calendar.DAY_OF_YEAR, -daysAgo)
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, 10)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun record(
        daysAgo: Int,
        platform: Platform,
        rewards: Map<String, Long>,
        signed: Boolean = true,
        unpaid: Boolean = false,
        summary: String = "签到成功",
    ) = recordAt(at(daysAgo), platform, rewards, signed, unpaid, summary)

    private fun recordAt(
        at: Long,
        platform: Platform,
        rewards: Map<String, Long>,
        signed: Boolean = true,
        unpaid: Boolean = false,
        summary: String = "签到成功",
    ) = RunRecord.fromPlatform(
        at = at,
        platform = platform,
        success = signed,
        summary = summary,
        rewards = rewards,
        signUnpaid = unpaid,
    )

    /** 固定到月中，避免每月 1 号跑测试时「昨天」落到上个月。 */
    private fun noon(year: Int, month: Int, day: Int): Long = Calendar.getInstance().apply {
        set(year, month - 1, day, 12, 10, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun account(ref: AccountRef, label: String) = AccountEntry(
        ref = ref,
        label = label,
        platform = ref.platform,
        slot = ref.slot,
        expired = false,
        paused = false,
        hasCredentials = true,
    )

    @Test
    fun `只有四个平台能自动核对奖励`() {
        assertTrue(Platform.HEYBOX.canAuditReward())
        assertTrue(Platform.BILIBILI.canAuditReward())
        assertTrue(Platform.CLOUD189.canAuditReward())
        assertTrue(Platform.SMZDM.canAuditReward())
        assertFalse(Platform.TIEBA.canAuditReward())
        assertFalse(Platform.NETEASE.canAuditReward())
        assertFalse(Platform.SONKWO.canAuditReward())
    }

    @Test
    fun `天翼容量没有增加时标记未入账`() {
        val previous = record(1, Platform.CLOUD189, mapOf("capacity" to 10_000L), summary = "签到成功 +30 MB")
        val today = record(0, Platform.CLOUD189, mapOf("bonus" to 30L, "capacity" to 10_000L))

        val audited = reconcileRecord(Platform.CLOUD189, today, listOf(previous, today), at(0, 12))

        assertTrue(audited.signUnpaid)
        assertTrue(audited.summary.orEmpty().contains("容量未增加"))
    }

    @Test
    fun `天翼容量增加时不算未入账`() {
        val previous = record(1, Platform.CLOUD189, mapOf("capacity" to 10_000L))
        val today = record(0, Platform.CLOUD189, mapOf("bonus" to 30L, "capacity" to 10_030L))

        val audited = reconcileRecord(Platform.CLOUD189, today, listOf(previous, today), at(0, 12))

        assertFalse(audited.signUnpaid)
    }

    @Test
    fun `什么值得买积分没有增加时标记未入账`() {
        val previous = record(1, Platform.SMZDM, mapOf("points" to 100L), summary = "签到成功 · 积分 +5")
        val today = record(0, Platform.SMZDM, mapOf("points_add" to 5L, "points" to 100L))

        val audited = reconcileRecord(Platform.SMZDM, today, listOf(previous, today), at(0, 12))

        assertTrue(audited.signUnpaid)
        assertTrue(audited.summary.orEmpty().contains("积分未入账"))
    }

    @Test
    fun `没有前一日基线时不判未入账`() {
        val today = record(0, Platform.SMZDM, mapOf("points_add" to 5L, "points" to 100L))
        val audited = reconcileRecord(Platform.SMZDM, today, listOf(today), at(0, 12))
        assertFalse(audited.signUnpaid)
    }

    @Test
    fun `余额后来补上时撤销未入账`() {
        val previous = record(1, Platform.SMZDM, mapOf("points" to 100L))
        val today = record(
            0,
            Platform.SMZDM,
            mapOf("points_add" to 5L, "points" to 105L),
            unpaid = true,
            summary = "签到成功 · 积分 +5 · 积分未入账",
        )

        val audited = reconcileRecord(Platform.SMZDM, today, listOf(previous, today), at(0, 12))

        assertFalse(audited.signUnpaid)
        assertFalse(audited.summary.orEmpty().contains("积分未入账"))
    }

    @Test
    fun `连续未入账天数从最近一天往前数`() {
        val history = listOf(
            record(3, Platform.HEYBOX, emptyMap(), unpaid = true),
            record(2, Platform.HEYBOX, emptyMap(), unpaid = true),
            record(1, Platform.HEYBOX, emptyMap(), unpaid = true),
            record(0, Platform.HEYBOX, emptyMap(), unpaid = true),
        )
        assertEquals(4, unpaidStreak(history, at(0, 12)))
    }

    @Test
    fun `今天还没记录时不打断连续未入账`() {
        val history = listOf(
            record(2, Platform.HEYBOX, emptyMap(), unpaid = true),
            record(1, Platform.HEYBOX, emptyMap(), unpaid = true),
        )
        assertEquals(2, unpaidStreak(history, at(0, 12)))
    }

    @Test
    fun `中间缺记录就中断连续`() {
        val history = listOf(
            record(3, Platform.HEYBOX, emptyMap(), unpaid = true),
            record(1, Platform.HEYBOX, emptyMap(), unpaid = true),
        )
        assertEquals(1, unpaidStreak(history, at(0, 12)))
    }

    @Test
    fun `对账报告按账号汇总本月未入账与可核对账号`() {
        val now = noon(2026, 12, 16)
        val yesterday = noon(2026, 12, 15)
        val heybox = account(AccountRef.heybox(0), "夜航")
        val tieba = account(AccountRef(Platform.TIEBA, 0), "贴吧号")
        val histories = mapOf(
            heybox.ref to listOf(
                recordAt(yesterday, Platform.HEYBOX, emptyMap(), unpaid = true),
                recordAt(now, Platform.HEYBOX, emptyMap()),
            ),
            tieba.ref to listOf(recordAt(now, Platform.TIEBA, mapOf("forums" to 3L))),
        )

        val report = rewardAuditReport(listOf(heybox, tieba), histories, now)

        assertEquals(3, report.signedDays)
        assertEquals(1, report.unpaidDays)
        assertEquals(1, report.auditableAccounts)
        assertEquals(1, report.issueAccounts)
        assertTrue(report.hasIssue)
    }

    @Test
    fun `对账报告只统计本月记录`() {
        val now = noon(2027, 1, 1)
        val lastMonth = noon(2026, 12, 31)
        val heybox = account(AccountRef.heybox(0), "夜航")
        val histories = mapOf(
            heybox.ref to listOf(
                recordAt(lastMonth, Platform.HEYBOX, emptyMap(), unpaid = true),
                recordAt(now, Platform.HEYBOX, emptyMap()),
            ),
        )

        val report = rewardAuditReport(listOf(heybox), histories, now)

        assertEquals(1, report.signedDays)
        assertEquals(0, report.unpaidDays)
        assertFalse(report.hasIssue)
    }
}
