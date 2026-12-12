package com.heybox.checkin

import com.heybox.checkin.core.BudgetTransport
import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.RunBudget
import com.heybox.checkin.core.RunTimeoutException
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 空闲预算：被系统挂起后，卡住必须能被察觉。
 *
 * 这个类的全部意义在于「墙钟照走、协程不走」——所以单测必须用假时钟，
 * 手动把墙钟往前拨，模拟进程被冻结了很久之后才恢复。
 */
class RunBudgetTest {

    /** 假时钟：可以手动往前拨。 */
    private class Clock(var now: Long = 1_000_000L) {
        fun advance(ms: Long) {
            now += ms
        }
    }

    @Test
    fun `刚创建时没有空闲`() {
        val clock = Clock()
        val budget = RunBudget(idleLimitMs = 60_000L, now = { clock.now })
        assertEquals(0L, budget.idleMs())
    }

    @Test
    fun `有进展后空闲时间归零`() {
        val clock = Clock()
        val budget = RunBudget(idleLimitMs = 60_000L, now = { clock.now })
        clock.advance(30_000L)
        budget.touch()
        assertEquals(0L, budget.idleMs())
    }

    @Test
    fun `空闲没超过上限时检查通过`() {
        val clock = Clock()
        val budget = RunBudget(idleLimitMs = 60_000L, now = { clock.now })
        clock.advance(30_000L)
        budget.check("签到")
    }

    @Test
    fun `空闲超过上限时抛异常`() {
        val clock = Clock()
        val budget = RunBudget(idleLimitMs = 60_000L, now = { clock.now })
        clock.advance(61_000L)
        val error = assertThrows(RunTimeoutException::class.java) {
            budget.check("分享帖子")
        }
        assertEquals("分享帖子", error.step)
        assertEquals(61_000L, error.idleMs)
        assertEquals(60_000L, error.limitMs)
    }

    @Test
    fun `模拟被冻结一整天后恢复会被判定超时`() {
        val clock = Clock()
        val budget = RunBudget(idleLimitMs = 3 * 60_000L, now = { clock.now })
        // 进程被冻结：协程停在 delay 里，墙钟却走了一整天
        clock.advance(24 * 3600_000L)
        assertThrows(RunTimeoutException::class.java) { budget.check("分享游戏评价") }
    }

    @Test
    fun `正常流程里的长间隔不会误判`() {
        val clock = Clock()
        // B 站「等待经验结算」约 40 秒，3 分钟的上限不该误伤
        val budget = RunBudget(idleLimitMs = 3 * 60_000L, now = { clock.now })
        clock.advance(40_000L)
        budget.check("等待经验结算")
    }

    @Test
    fun `超时消息里带上步骤和时长`() {
        val clock = Clock()
        val budget = RunBudget(idleLimitMs = 60_000L, now = { clock.now })
        clock.advance(90_000L)
        val text = budget.expiredMessage("分享帖子")
        assertTrue(text.contains("分享帖子"))
        assertTrue(text.contains("90"))
    }

    @Test
    fun `摘要给出空闲时间与上限`() {
        val clock = Clock()
        val budget = RunBudget(idleLimitMs = 120_000L, now = { clock.now })
        clock.advance(30_000L)
        val text = budget.summary()
        assertTrue(text.contains("30"))
        assertTrue(text.contains("120"))
    }

    /* ------------------------------------------------------ 传输层 */

    @Test
    fun `请求前发现卡死就不该发出`() {
        val clock = Clock()
        val budget = RunBudget(idleLimitMs = 60_000L, now = { clock.now })
        var called = false
        val inner = object : Transport {
            override fun execute(request: PreparedRequest): String {
                called = true
                return "{}"
            }
        }
        val transport = BudgetTransport(budget, inner)
        clock.advance(120_000L)
        assertThrows(RunTimeoutException::class.java) {
            transport.execute(PreparedRequest("https://example.com/", emptyMap()))
        }
        assertFalse("卡住后不该再发请求", called)
    }

    @Test
    fun `请求完成后空闲时间归零`() {
        val clock = Clock()
        val budget = RunBudget(idleLimitMs = 60_000L, now = { clock.now })
        val inner = object : Transport {
            override fun execute(request: PreparedRequest): String = "{}"
        }
        val transport = BudgetTransport(budget, inner)
        clock.advance(30_000L)
        transport.execute(PreparedRequest("https://example.com/", emptyMap()))
        assertEquals(0L, budget.idleMs())
    }

    @Test
    fun `请求失败也算一次尝试结束`() {
        val clock = Clock()
        val budget = RunBudget(idleLimitMs = 60_000L, now = { clock.now })
        val inner = object : Transport {
            override fun execute(request: PreparedRequest): String = throw java.io.IOException("断了")
        }
        val transport = BudgetTransport(budget, inner)
        clock.advance(30_000L)
        assertThrows(java.io.IOException::class.java) {
            transport.execute(PreparedRequest("https://example.com/", emptyMap()))
        }
        // 失败后不该把空闲计时一直挂着，否则重试会被误判成卡死
        assertEquals(0L, budget.idleMs())
    }

    @Test
    fun `恢复后第一次请求就会发现卡死`() {
        val clock = Clock()
        val budget = RunBudget(idleLimitMs = 60_000L, now = { clock.now })
        val inner = object : Transport {
            override fun execute(request: PreparedRequest): String = "{}"
        }
        val transport = BudgetTransport(budget, inner)
        // 冻结期间：什么也没发生
        clock.advance(600_000L)
        // 恢复后的第一个请求
        assertThrows(RunTimeoutException::class.java) {
            transport.execute(PreparedRequest("https://example.com/", emptyMap()))
        }
    }
}
