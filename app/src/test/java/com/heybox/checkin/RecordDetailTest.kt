package com.heybox.checkin

import com.heybox.checkin.ui.DayState
import com.heybox.checkin.ui.WeekCell
import com.heybox.checkin.ui.detailText
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 记录页那行摘要：签到成功但流水没有这一笔时要标出来，别让用户以为本机算错了。 */
class RecordDetailTest {

    private fun done(unpaid: Boolean) = WeekCell(
        monthDay = "12/5",
        monthLabel = "12月",
        weekday = "六",
        state = DayState.DONE,
        today = true,
        time = "08:10",
        executed = true,
        expDelta = 30,
        coinDelta = 100,
        batteryDelta = 1,
        signUnpaid = unpaid,
        year = 2026,
        month = 12,
        day = 5,
    )

    @Test
    fun unpaidSignAddsNote() {
        val text = detailText(done(unpaid = true))
        assertTrue(text, text.contains("签到奖励暂未入账"))
    }

    @Test
    fun paidSignHasNoNote() {
        val text = detailText(done(unpaid = false))
        assertFalse(text, text.contains("未入账"))
    }
}