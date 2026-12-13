package com.heybox.checkin

import com.heybox.checkin.ui.formatClock
import com.heybox.checkin.ui.pendingTimeText
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 卡片右上角的时刻怎么写字。
 *
 * 界面上「今天还没执行」必须带一个具体时间，用户才知道要不要等、等到几点。
 * 同一天只写时分；跨天要带日期，否则「09:12」会让人以为今天还有一次。
 */
class FormatTest {

    private fun local(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance().apply {
            clear()
            set(year, month - 1, day, hour, minute, 0)
        }.timeInMillis

    @Test
    fun `同一天只写时分`() {
        val now = local(2026, 12, 13, 9, 0)
        assertEquals("14:23", formatClock(local(2026, 12, 13, 14, 23), now))
    }

    @Test
    fun `跨天带上日期`() {
        val now = local(2026, 12, 13, 21, 0)
        assertEquals("12/14 09:12", formatClock(local(2026, 12, 14, 9, 12), now))
    }

    @Test
    fun `差一分钟过零点也算跨天`() {
        val now = local(2026, 12, 13, 23, 59)
        assertEquals("12/14 00:01", formatClock(local(2026, 12, 14, 0, 1), now))
    }

    @Test
    fun `没排上闹钟写未排定`() {
        assertEquals("未排定", pendingTimeText(0L, local(2026, 12, 13, 9, 0)))
    }

    @Test
    fun `该响没响写待补`() {
        val now = local(2026, 12, 13, 9, 0)
        assertEquals("待补", pendingTimeText(local(2026, 12, 13, 8, 59), now))
    }

    @Test
    fun `还没到点写具体时分`() {
        val now = local(2026, 12, 13, 9, 0)
        assertEquals("14:23", pendingTimeText(local(2026, 12, 13, 14, 23), now))
    }

    @Test
    fun `排到明天写明天几点`() {
        val now = local(2026, 12, 13, 23, 30)
        assertEquals("12/14 08:05", pendingTimeText(local(2026, 12, 14, 8, 5), now))
    }
}