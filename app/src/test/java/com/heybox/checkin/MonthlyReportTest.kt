package com.heybox.checkin

import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.buildMonthlyReport
import com.heybox.checkin.data.monthlyReportMessage
import com.heybox.checkin.data.reportMonths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class MonthlyReportTest {

    private val zone = ZoneId.systemDefault()

    private fun at(year: Int, month: Int, day: Int, hour: Int = 9): Long =
        LocalDate.of(year, month, day).atTime(hour, 10).atZone(zone).toInstant().toEpochMilli()

    private fun done(year: Int, month: Int, day: Int, platform: Platform = Platform.HEYBOX) =
        RunRecord.fromPlatform(
            at = at(year, month, day),
            platform = platform,
            success = true,
            summary = "签到成功",
            rewards = if (platform == Platform.HEYBOX) emptyMap() else mapOf("forums" to 1L),
        )

    private fun failed(year: Int, month: Int, day: Int, platform: Platform = Platform.HEYBOX) =
        RunRecord.failure(at(year, month, day), "网络没接通").copy(platform = platform.id)

    private fun skipped(year: Int, month: Int, day: Int) = done(year, month, day).copy(
        executed = false,
        summary = null,
    )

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
    fun `月报按账号统计完成失败漏跑并未入账`() {
        val heybox = account(AccountRef.heybox(0), "夜航")
        val tieba = account(AccountRef(Platform.TIEBA, 0), "贴吧号")
        val histories = mapOf(
            heybox.ref to listOf(
                done(2026, 11, 1),
                done(2026, 11, 2).copy(signUnpaid = true),
                skipped(2026, 11, 3),
                failed(2026, 11, 4),
                // 11 月 5 日之后没有记录：从 5 日到 30 日应算漏跑
            ),
            tieba.ref to listOf(
                // 11 月 10 日才开始用：10 日之前不计漏跑
                done(2026, 11, 10, Platform.TIEBA),
                done(2026, 11, 11, Platform.TIEBA),
            ),
        )

        val report = buildMonthlyReport(
            accounts = listOf(heybox, tieba),
            histories = histories,
            year = 2026,
            month = 11,
            now = at(2026, 12, 15),
        )

        assertEquals(2, report.accounts.size)
        assertEquals(4, report.done)
        assertEquals(1, report.skipped)
        assertEquals(1, report.failed)
        assertEquals(1, report.unpaid)
        assertEquals(51, report.expected) // 小黑盒 30 天 + 贴吧从 10 日起 21 天
        assertEquals(45, report.missed)
        assertEquals(5, report.completed)
        assertEquals(2, report.platforms.size)
    }

    @Test
    fun `月报平台汇总按各自收益口径分组`() {
        val heybox = account(AccountRef.heybox(0), "夜航")
        val tieba = account(AccountRef(Platform.TIEBA, 0), "贴吧号")
        val histories = mapOf(
            heybox.ref to listOf(done(2026, 11, 1)),
            tieba.ref to listOf(done(2026, 11, 1, Platform.TIEBA)),
        )

        val report = buildMonthlyReport(
            listOf(heybox, tieba),
            histories,
            2026,
            11,
            at(2026, 12, 1),
        )

        assertEquals(2, report.platforms.size)
        assertEquals(Platform.HEYBOX, report.platforms[0].platform)
        assertEquals(Platform.TIEBA, report.platforms[1].platform)
        assertEquals(1, report.platforms[0].done)
        assertEquals(1, report.platforms[1].done)
    }

    @Test
    fun `当前月只统计到今天`() {
        val heybox = account(AccountRef.heybox(0), "夜航")
        val report = buildMonthlyReport(
            listOf(heybox),
            mapOf(heybox.ref to listOf(done(2026, 11, 1))),
            2026,
            11,
            at(2026, 11, 10),
        )

        assertEquals(10, report.expected)
        assertEquals(1, report.done)
        assertEquals(9, report.missed)
    }

    @Test
    fun `没有记录的账号不进月报`() {
        val heybox = account(AccountRef.heybox(0), "夜航")
        val tieba = account(AccountRef(Platform.TIEBA, 0), "贴吧号")
        val report = buildMonthlyReport(
            listOf(heybox, tieba),
            mapOf(heybox.ref to listOf(done(2026, 11, 1))),
            2026,
            11,
            at(2026, 12, 1),
        )

        assertEquals(1, report.accounts.size)
        assertEquals("夜航", report.accounts.first().label)
    }

    @Test
    fun `月报文本包含完成率和未到账`() {
        val heybox = account(AccountRef.heybox(0), "夜航")
        val report = buildMonthlyReport(
            listOf(heybox),
            mapOf(heybox.ref to listOf(done(2026, 11, 1).copy(signUnpaid = true))),
            2026,
            11,
            at(2026, 12, 1),
        )

        val message = monthlyReportMessage(report)

        assertTrue(message.title.contains("11月"))
        assertTrue(message.lines.any { it.contains("完成") })
        assertTrue(message.lines.any { it.contains("未到账") })
    }

    @Test
    fun `可选月份从当前月往前排`() {
        val months = reportMonths(at(2026, 12, 23), count = 12)
        assertEquals(12, months.size)
        assertEquals(2026, months.first().year)
        assertEquals(12, months.first().monthValue)
        assertEquals(2026, months.last().year)
        assertEquals(1, months.last().monthValue)
    }
}
