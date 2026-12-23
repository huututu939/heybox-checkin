package com.heybox.checkin

import com.heybox.checkin.data.DigestAccount
import com.heybox.checkin.work.MissedRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MissedRunTest {

    private fun account(
        id: String,
        expected: Boolean = true,
        hasResult: Boolean = false,
        triggerPending: Boolean = false,
    ) = DigestAccount(
        id = id,
        label = id,
        expected = expected,
        hasResult = hasResult,
        triggerPending = triggerPending,
    )

    @Test
    fun `该跑但没有记录也没有待执行才算漏跑`() {
        val missing = MissedRun.missingAccounts(
            listOf(
                account("a"),
                account("b", hasResult = true),
                account("c", triggerPending = true),
                account("d", expected = false),
            ),
        )
        assertEquals(listOf("a"), missing.map { it.id })
    }

    @Test
    fun `所有账号都跑过就没有漏跑`() {
        val missing = MissedRun.missingAccounts(
            listOf(account("a", hasResult = true), account("b", hasResult = true)),
        )
        assertTrue(missing.isEmpty())
    }

    @Test
    fun `暂停或过期的账号不算该跑`() {
        val missing = MissedRun.missingAccounts(
            listOf(account("paused", expected = false), account("expired", expected = false)),
        )
        assertTrue(missing.isEmpty())
    }

    @Test
    fun `多个漏跑账号按原顺序返回`() {
        val missing = MissedRun.missingAccounts(
            listOf(account("a"), account("b"), account("c")),
        )
        assertEquals(listOf("a", "b", "c"), missing.map { it.id })
    }
}
