package com.heybox.checkin

import com.heybox.checkin.ui.MaxForumSteps
import com.heybox.checkin.ui.maxForumStepIndex
import org.junit.Assert.assertEquals
import org.junit.Test

class MaxForumStepTest {

    @Test
    fun `每个档位都落在自己的下标上`() {
        assertEquals(0, maxForumStepIndex(10))
        assertEquals(1, maxForumStepIndex(30))
        assertEquals(2, maxForumStepIndex(50))
        assertEquals(3, maxForumStepIndex(100))
    }

    @Test
    fun `最小值十也能减回自己而不是被当成三十`() {
        // 回归：以前用 coerceAtLeast(1) 把 10 抬成了 30 的下标，
        // 减号点了没变化、加号直接跳到 50。
        val index = maxForumStepIndex(10)
        assertEquals(10, MaxForumSteps[index])
        assertEquals(30, MaxForumSteps[index + 1])
    }

    @Test
    fun `未知值回落到默认档三十`() {
        assertEquals(1, maxForumStepIndex(20))
        assertEquals(1, maxForumStepIndex(0))
        assertEquals(1, maxForumStepIndex(999))
    }
}
