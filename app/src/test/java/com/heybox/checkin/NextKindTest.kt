package com.heybox.checkin

import com.heybox.checkin.data.NextKind
import com.heybox.checkin.data.NextKindText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「下次执行」的文案：界面要能说出这是主闹钟、重试、补签还是排队，
 * 也要能说出闹钟已经过期——只显示一个未来时间会让人以为还有一次在等着。
 */
class NextKindTest {

    @Test
    fun `主闹钟显示每天重新随机`() {
        assertEquals("每天重新随机", NextKindText.describe(NextKind.MAIN))
    }

    @Test
    fun `重试显示失败重试`() {
        assertEquals("失败重试", NextKindText.describe(NextKind.RETRY))
    }

    @Test
    fun `补签显示补签`() {
        assertEquals("补签", NextKindText.describe(NextKind.CATCHUP))
    }

    @Test
    fun `排队显示排队中`() {
        assertEquals("排队中", NextKindText.describe(NextKind.DEFERRED))
    }

    @Test
    fun `没排定显示尚未排定`() {
        assertEquals("尚未排定", NextKindText.describe(NextKind.NONE))
        assertEquals("尚未排定", NextKindText.describe("不认识的种类"))
    }

    @Test
    fun `过期时间算作过期`() {
        val now = 1_000_000L
        assertTrue(NextKindText.isExpired(now - 1, now))
    }

    @Test
    fun `未来时间不算过期`() {
        val now = 1_000_000L
        assertFalse(NextKindText.isExpired(now + 1, now))
    }

    @Test
    fun `没排定不算过期`() {
        // 0 表示没排过，不该说成「过期」——那是另一回事
        assertFalse(NextKindText.isExpired(0L, 1_000_000L))
    }

    @Test
    fun `未知的种类归一成未排定`() {
        assertEquals(NextKind.NONE, NextKind.normalize("乱写的"))
        assertEquals(NextKind.NONE, NextKind.normalize(null))
        assertEquals(NextKind.MAIN, NextKind.normalize(NextKind.MAIN))
        assertEquals(NextKind.RETRY, NextKind.normalize(NextKind.RETRY))
        assertEquals(NextKind.CATCHUP, NextKind.normalize(NextKind.CATCHUP))
        assertEquals(NextKind.DEFERRED, NextKind.normalize(NextKind.DEFERRED))
    }
}
