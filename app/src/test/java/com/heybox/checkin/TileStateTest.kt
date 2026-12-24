package com.heybox.checkin

import com.heybox.checkin.data.TodayProgress
import com.heybox.checkin.work.describeTile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 磁贴上显示什么。
 *
 * 磁贴在系统面板里，没有盒签的界面；文案错一个字用户就不知道今天还剩几个。
 */
class TileStateTest {

    @Test
    fun `没登录时磁贴说还没有账号`() {
        val state = describeTile(TodayProgress(done = 0, total = 0), running = false)
        assertEquals("还没有账号", state.subtitle)
    }

    @Test
    fun `还有没签的时显示进度`() {
        val state = describeTile(TodayProgress(done = 2, total = 5), running = false)
        assertEquals("已完成 2/5", state.subtitle)
    }

    @Test
    fun `全签完时磁贴说今天全部完成`() {
        val state = describeTile(TodayProgress(done = 3, total = 3), running = false)
        assertEquals("今天全部完成", state.subtitle)
    }

    @Test
    fun `执行中时磁贴说签到中`() {
        val state = describeTile(TodayProgress(done = 1, total = 3), running = true)
        assertEquals("签到中…", state.subtitle)
    }

    @Test
    fun `磁贴状态与系统常量对应`() {
        // 三个状态要能区分：不可用 / 未激活 / 激活
        val empty = describeTile(TodayProgress(done = 0, total = 0), running = false)
        val idle = describeTile(TodayProgress(done = 1, total = 3), running = false)
        val active = describeTile(TodayProgress(done = 1, total = 3), running = true)
        assertTrue("状态不能都相同", empty.state != idle.state)
        assertTrue("执行中与空闲的状态应该不同", idle.state != active.state)
    }
}
