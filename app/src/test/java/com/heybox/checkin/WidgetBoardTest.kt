package com.heybox.checkin

import com.heybox.checkin.widget.WidgetAccount
import com.heybox.checkin.widget.WidgetTone
import com.heybox.checkin.widget.describeBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** 多平台小组件：进度、登录过期与按钮跳转。 */
class WidgetBoardTest {

    private fun account(
        refId: String,
        signed: Boolean = false,
        failed: Boolean = false,
        hasCredentials: Boolean = true,
        expired: Boolean = false,
        paused: Boolean = false,
        nextAt: Long = 0L,
    ) = WidgetAccount(
        refId = refId,
        signed = signed,
        failed = failed,
        hasCredentials = hasCredentials,
        expired = expired,
        paused = paused,
        nextAt = nextAt,
    )

    @Test
    fun `两个账号签了一个时显示进度并可直接补签`() {
        val board = describeBoard(
            listOf(
                account("heybox:0", signed = true, nextAt = 100),
                account("bilibili:0", nextAt = 200),
            ),
            scheduled = true,
            now = 0,
        )
        assertEquals("已完成 1/2", board.status)
        assertEquals("1/2", board.badge)
        assertEquals("立即补签", board.action)
        assertEquals("bilibili:0", board.runRefId)
        assertEquals(1, board.done)
        assertEquals(2, board.total)
        assertEquals(0, board.needsLogin)
        assertEquals(0, board.failed)
    }

    @Test
    fun `全部完成后按钮不再执行`() {
        val board = describeBoard(
            listOf(account("heybox:0", signed = true), account("tieba:0", signed = true)),
            scheduled = true,
            now = 0,
        )
        assertEquals("今天全部完成", board.status)
        assertEquals("已全部完成", board.action)
        assertNull(board.runRefId)
        assertEquals(WidgetTone.GOOD, board.tone)
    }

    @Test
    fun `有账号要重登时按钮只打开 App，不去跑另一个账号`() {
        // 一个登录过期、一个今天还没签：文案是「去登录」，点击必须打开 App，
        // 不能拿待执行账号的 runRefId 直接起签到服务
        val board = describeBoard(
            listOf(
                account("bilibili:0", expired = true),
                account("heybox:0"),
            ),
            scheduled = true,
            now = 0,
        )
        assertEquals("去登录", board.action)
        assertNull(board.runRefId)
    }

    @Test
    fun `多个待执行时按钮只打开 App`() {
        val board = describeBoard(
            listOf(account("heybox:0"), account("bilibili:0"), account("tieba:0", signed = true)),
            scheduled = true,
            now = 0,
        )
        assertEquals("打开执行", board.action)
        assertNull(board.runRefId)
    }

    @Test
    fun `登录过期优先提示去登录`() {
        val board = describeBoard(
            listOf(
                account("heybox:0", expired = true),
                account("bilibili:0", signed = true, nextAt = 100),
            ),
            scheduled = true,
            now = 0,
        )
        assertEquals("1 个登录过期", board.status)
        assertEquals("去登录", board.action)
        assertEquals(WidgetTone.BAD, board.tone)
        assertEquals(1, board.needsLogin)
        assertEquals("重新登录", board.brief)
        assertEquals("1 个账号需重登", board.delta)
        assertTrue(board.schedule.contains("重新登录"))
    }

    @Test
    fun `暂停的账号不算进度也不触发补签`() {
        val board = describeBoard(
            listOf(
                account("heybox:0", signed = true),
                account("tieba:0", hasCredentials = true, paused = true),
            ),
            scheduled = true,
            now = 0,
        )
        assertEquals("今天全部完成", board.status)
        assertEquals("已全部完成", board.action)
    }

    @Test
    fun `失败优先于待执行显示原因`() {
        val board = describeBoard(
            listOf(account("heybox:0", failed = true), account("bilibili:0")),
            scheduled = true,
            now = 0,
        )
        assertEquals("1 个失败，点开看", board.delta)
        assertEquals(WidgetTone.BAD, board.tone)
        assertEquals(1, board.failed)
    }

    @Test
    fun `窄卡片短文案只留下次时间，完整排班留给宽卡片`() {
        val now = Calendar.getInstance().apply {
            set(2026, 10, 24, 9, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val next = now + 5 * 3600_000 + 37 * 60_000
        val board = describeBoard(
            listOf(account("heybox:0", nextAt = next)),
            scheduled = true,
            now = now,
        )
        assertEquals("下次 14:37", board.brief)
        assertEquals("下次 14:37 · 尚未排定", board.schedule)
    }
}
