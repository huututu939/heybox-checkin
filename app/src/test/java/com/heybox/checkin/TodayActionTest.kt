package com.heybox.checkin

import com.heybox.checkin.ui.todayActionLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 今天页唯一的主动作：有待执行跑待执行，全完成给一键重跑。 */
class TodayActionTest {

    @Test
    fun `有待执行时显示执行数量`() {
        assertEquals("执行 2", todayActionLabel(running = false, pendingCount = 2, runnable = 3))
    }

    @Test
    fun `全部完成后显示一键执行`() {
        assertEquals("一键执行", todayActionLabel(running = false, pendingCount = 0, runnable = 3))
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