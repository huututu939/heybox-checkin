package com.heybox.checkin

import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.Platform
import com.heybox.checkin.ui.AccountState
import com.heybox.checkin.ui.BoardFilter
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 今天页的状态筛选。
 *
 * 判定必须和卡片状态一致：暂停的账号今天不跑，不该出现在「未完成」里，
 * 否则用户会以为漏签了。
 */
class BoardFilterTest {

    private fun entry(platform: Platform = Platform.NETEASE, slot: Int = 0) = AccountEntry(
        ref = AccountRef(platform, slot),
        label = platform.label,
        platform = platform,
        slot = slot,
        expired = false,
        paused = false,
        hasCredentials = true,
    )

    @Test
    fun `全部筛选放出所有账号`() {
        val account = entry()
        assertTrue(BoardFilter.matches(BoardFilter.ALL, account, AccountState.DONE))
        assertTrue(BoardFilter.matches(BoardFilter.ALL, account, AccountState.PAUSED))
    }

    @Test
    fun `未完成包含待执行失败与正在跑`() {
        val account = entry()
        assertTrue(BoardFilter.matches(BoardFilter.UNFINISHED, account, AccountState.PENDING))
        assertTrue(BoardFilter.matches(BoardFilter.UNFINISHED, account, AccountState.FAILED))
        assertTrue(BoardFilter.matches(BoardFilter.UNFINISHED, account, AccountState.RUNNING))
        assertFalse(BoardFilter.matches(BoardFilter.UNFINISHED, account, AccountState.DONE))
    }

    @Test
    fun `异常包含失败过期与未登录`() {
        val account = entry()
        assertTrue(BoardFilter.matches(BoardFilter.PROBLEM, account, AccountState.FAILED))
        assertTrue(BoardFilter.matches(BoardFilter.PROBLEM, account, AccountState.EXPIRED))
        assertTrue(BoardFilter.matches(BoardFilter.PROBLEM, account, AccountState.NONE))
        assertFalse(BoardFilter.matches(BoardFilter.PROBLEM, account, AccountState.DONE))
    }

    @Test
    fun `暂停的账号不进任何一类`() {
        val account = entry()
        assertFalse(BoardFilter.matches(BoardFilter.UNFINISHED, account, AccountState.PAUSED))
        assertFalse(BoardFilter.matches(BoardFilter.PROBLEM, account, AccountState.PAUSED))
    }
}
