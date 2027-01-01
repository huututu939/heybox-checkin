package com.heybox.checkin

import com.heybox.checkin.ui.todayActionLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 今天页唯一的主动作：有待执行跑待执行（单击），全完成给「重跑全部」（长按）。 */
class TodayActionTest {

    @Test
    fun `有待执行时显示执行数量`() {
        assertEquals("执行 2 个待签到", todayActionLabel(running = false, pendingCount = 2, runnable = 3))
    }

    @Test
    fun `全部完成后显示重跑全部`() {
        assertEquals("重跑全部", todayActionLabel(running = false, pendingCount = 0, runnable = 3))
    }

    @Test
    fun `执行中不给按钮`() {
        assertNull(todayActionLabel(running = true, pendingCount = 2, runnable = 3))
        assertNull(todayActionLabel(running = true, pendingCount = 0, runnable = 3))
    }

    @Test
    fun `没有可运行账号时不给按钮`() {
        assertNull(todayActionLabel(running = false, pendingCount = 0, runnable = 0))
    }
}