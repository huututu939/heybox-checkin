package com.heybox.checkin

import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.recentActivity
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Test

class RunStatusTest {

    private fun at(year: Int, month: Int, day: Int, hour: Int = 12): Long =
        Calendar.getInstance().apply {
            clear()
            set(year, month - 1, day, hour, 0)
        }.timeInMillis

    private fun done(at: Long) = RunRecord.failure(at, "").copy(
        signed = true,
        error = null,
        errorKind = null,
    )

    private fun failed(at: Long) = RunRecord.failure(at, "连接超时", FailureKind.NETWORK)

    @Test
    fun `近七天按账号统计完成与失败`() {
        val now = at(2026, 12, 23)
        val a = listOf(done(at(2026, 12, 23)), done(at(2026, 12, 22)), failed(at(2026, 12, 21)))
        val b = listOf(done(at(2026, 12, 23)), done(at(2026, 12, 21)))
        val result = recentActivity(listOf(a, b), now, days = 7)
        assertEquals(4, result.done)
        assertEquals(1, result.failed)
        assertEquals(0, result.missedDays)
        assertEquals(80, result.successRate)
    }

    @Test
    fun `一整天没有任何账号记录才算完全没跑`() {
        val now = at(2026, 12, 23)
        val a = listOf(done(at(2026, 12, 23)), done(at(2026, 12, 20)))
        val b = listOf(done(at(2026, 12, 23)))
        val result = recentActivity(listOf(a, b), now, days = 7)
        // 12-22 和 12-21 没有任何记录
        assertEquals(2, result.missedDays)
    }

    @Test
    fun `装 App 之前的天不算漏跑`() {
        val now = at(2026, 12, 23)
        val first = listOf(done(at(2026, 12, 22)), done(at(2026, 12, 23)))
        val result = recentActivity(listOf(first), now, days = 7)
        assertEquals(2, result.done)
        assertEquals(0, result.missedDays)
    }

    @Test
    fun `没有历史时返回空统计而不是除零`() {
        val result = recentActivity(emptyList(), at(2026, 12, 23), days = 7)
        assertEquals(0, result.done)
        assertEquals(0, result.failed)
        assertEquals(0, result.missedDays)
        assertEquals(null, result.successRate)
    }
}
