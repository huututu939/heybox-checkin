package com.heybox.checkin

import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AchievementFacts
import com.heybox.checkin.data.MAX_ACCOUNTS_TOTAL
import com.heybox.checkin.data.MAX_CUSTOM_SLOTS
import com.heybox.checkin.data.MonthlyReport
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.buildAchievementFacts
import com.heybox.checkin.data.buildAnnualReport
import com.heybox.checkin.data.buildMonthlyReport
import com.heybox.checkin.data.maxSlots
import com.heybox.checkin.data.rewardAuditReport
import com.heybox.checkin.ui.DayState
import com.heybox.checkin.ui.RewardRows
import com.heybox.checkin.ui.WeekCell
import com.heybox.checkin.ui.todayGains
import com.heybox.checkin.work.platformExecutionReady
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class CustomPlatformTest {

    private fun dayStart(offsetDays: Int = 0): Long = Calendar.getInstance().apply {
        add(Calendar.DAY_OF_YEAR, offsetDays)
        set(Calendar.HOUR_OF_DAY, 9)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun `槽位数与锁码`() {
        assertEquals(20, maxSlots(Platform.CUSTOM))
        assertEquals(2, maxSlots(Platform.BILIBILI))
        assertEquals(MAX_CUSTOM_SLOTS, 20)
        assertEquals(56, MAX_ACCOUNTS_TOTAL)
        assertEquals(Platform.CUSTOM, Platform.fromId("custom"))

        val custom0 = AccountRef(Platform.CUSTOM, 0)
        val custom19 = AccountRef(Platform.CUSTOM, 19)
        assertEquals(6810, custom0.lockCode)
        assertEquals(7000, custom19.lockCode)
        assertEquals(6840, AccountRef(Platform.CUSTOM, 3).lockCode)
        // 内置平台锁码不变
        assertEquals(0, AccountRef(Platform.HEYBOX, 0).lockCode)
        assertEquals(171, AccountRef(Platform.OPPO, 1).lockCode)
    }

    @Test
    fun `解析槽位范围按平台不同`() {
        assertEquals(AccountRef(Platform.CUSTOM, 0), AccountRef.parse("custom:0"))
        assertEquals(AccountRef(Platform.CUSTOM, 19), AccountRef.parse("custom:19"))
        assertNull(AccountRef.parse("custom:20"))
        assertNull(AccountRef.parse("custom:-1"))
        assertEquals(AccountRef(Platform.BILIBILI, 1), AccountRef.parse("bilibili:1"))
        assertNull(AccountRef.parse("bilibili:2"))
    }

    @Test
    fun `不用凭据的自定义配方也能通过执行前检查`() {
        // 公开接口配方没有声明任何凭据：Cookie 为空不算未登录
        assertTrue(platformExecutionReady(Platform.CUSTOM, null, hasCredentials = true))
        assertTrue(platformExecutionReady(Platform.CUSTOM, emptyMap(), hasCredentials = true))
        // 声明了凭据却没填齐：还是要拦住
        assertFalse(platformExecutionReady(Platform.CUSTOM, null, hasCredentials = false))
        assertFalse(platformExecutionReady(Platform.CUSTOM, mapOf("session" to ""), hasCredentials = false))
        // 内置平台规则不变：没有 Cookie 就是未登录
        assertFalse(platformExecutionReady(Platform.BILIBILI, null, hasCredentials = false))
        assertFalse(platformExecutionReady(Platform.BILIBILI, emptyMap(), hasCredentials = true))
        assertTrue(platformExecutionReady(Platform.BILIBILI, mapOf("SESSDATA" to "x"), hasCredentials = true))
    }

    @Test
    fun `自定义配方的记录只展示摘要`() {
        val cell = WeekCell(
            monthDay = "12/31",
            monthLabel = "12月",
            weekday = "四",
            state = DayState.DONE,
            today = true,
            time = "09:00",
            executed = true,
            expDelta = null,
            coinDelta = 0L,
            batteryDelta = null,
            platform = Platform.CUSTOM,
            rewards = mapOf("points" to 10L),
            summary = "积分 +10",
        )
        assertTrue(RewardRows.rows(Platform.CUSTOM, cell).isEmpty())
        val lines = RewardRows.lines(Platform.CUSTOM, cell)
        assertEquals(listOf("积分 +10"), lines.map { it.text })
        assertFalse(lines.first().detail)
    }

    @Test
    fun `自定义收益不进入今日收益卡`() {
        val record = RunRecord.fromPlatform(
            at = dayStart(),
            platform = Platform.CUSTOM,
            success = true,
            summary = "积分 +10",
            rewards = mapOf("points" to 10L),
        )
        val gains = todayGains(mapOf(AccountRef(Platform.CUSTOM, 0) to record))
        assertTrue(gains.isEmpty())
    }

    private fun entry(platform: Platform, slot: Int = 0): AccountEntry = AccountEntry(
        ref = AccountRef(platform, slot),
        label = "账号",
        platform = platform,
        slot = slot,
        expired = false,
        paused = false,
        hasCredentials = true,
    )

    private fun customRecord(offsetDays: Int = 0): RunRecord = RunRecord.fromPlatform(
        at = dayStart(offsetDays),
        platform = Platform.CUSTOM,
        success = true,
        summary = "积分 +10",
        rewards = mapOf("points" to 10L),
    )

    private fun builtinRecord(platform: Platform, offsetDays: Int = 0): RunRecord = RunRecord.fromPlatform(
        at = dayStart(offsetDays),
        platform = platform,
        success = true,
        summary = "经验 +15",
        rewards = mapOf("exp" to 15L),
    )

    @Test
    fun `成就的平台类统计排除自定义配方`() {
        val customRef = AccountRef(Platform.CUSTOM, 0)
        val facts: AchievementFacts = buildAchievementFacts(
            accounts = listOf(entry(Platform.CUSTOM)),
            histories = mapOf(customRef to listOf(customRecord())),
            now = dayStart(),
        )
        assertTrue("自定义账号不应计入平台集合", facts.platforms.isEmpty())
        assertEquals(0, facts.maxSignedPlatformsPerDay)
        assertTrue(facts.signedDays.isNotEmpty())
        assertFalse(facts.monthAllPlatforms)
        assertTrue(facts.rewardDays.isEmpty())

        val biliRef = AccountRef(Platform.BILIBILI, 0)
        val mixed = buildAchievementFacts(
            accounts = listOf(entry(Platform.CUSTOM), entry(Platform.BILIBILI)),
            histories = mapOf(
                customRef to listOf(customRecord()),
                biliRef to listOf(builtinRecord(Platform.BILIBILI)),
            ),
            now = dayStart(),
        )
        assertEquals(setOf("bilibili"), mixed.platforms)
        assertEquals(1, mixed.maxSignedPlatformsPerDay)
    }

    @Test
    fun `月报与年报排除自定义账号`() {
        val now = dayStart()
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        val customRef = AccountRef(Platform.CUSTOM, 0)
        val report: MonthlyReport = buildMonthlyReport(
            accounts = listOf(entry(Platform.CUSTOM)),
            histories = mapOf(customRef to listOf(customRecord())),
            year = year,
            month = month,
            now = now,
        )
        assertTrue(report.accounts.isEmpty())
        assertTrue(report.platforms.isEmpty())

        val annual = buildAnnualReport(
            accounts = listOf(entry(Platform.CUSTOM)),
            histories = mapOf(customRef to listOf(customRecord())),
            year = year,
            now = now,
        )
        assertEquals(0, annual.platforms)
        assertTrue(annual.topPlatforms.isEmpty())
        assertEquals(1, annual.signedDays)

        val biliRef = AccountRef(Platform.BILIBILI, 0)
        val mixed = buildMonthlyReport(
            accounts = listOf(entry(Platform.CUSTOM), entry(Platform.BILIBILI)),
            histories = mapOf(
                customRef to listOf(customRecord()),
                biliRef to listOf(builtinRecord(Platform.BILIBILI)),
            ),
            year = year,
            month = month,
            now = now,
        )
        assertEquals(1, mixed.accounts.size)
        assertEquals(listOf(Platform.BILIBILI), mixed.platforms.map { it.platform })
    }

    @Test
    fun `奖励对账排除自定义账号`() {
        val customRef = AccountRef(Platform.CUSTOM, 0)
        val report = rewardAuditReport(
            accounts = listOf(entry(Platform.CUSTOM)),
            histories = mapOf(customRef to listOf(customRecord())),
            now = dayStart(),
        )
        assertTrue(report.accounts.isEmpty())
    }

    @Test
    fun `内置平台总账号数仍是平台数乘二加二十`() {
        // 防止以后有人改回 2 * 平台数 的写法
        val total = Platform.entries.sumOf { maxSlots(it) }
        assertEquals(56, total)
        assertEquals(18 * 2 + 20, total)
    }
}
