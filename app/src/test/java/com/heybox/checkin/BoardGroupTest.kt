package com.heybox.checkin

import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.Platform
import com.heybox.checkin.ui.AccountCardState
import com.heybox.checkin.ui.AccountState
import com.heybox.checkin.ui.BoardGroup
import com.heybox.checkin.ui.groupAccounts
import com.heybox.checkin.ui.mergeGroupOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 今天页的账号分组。
 *
 * 账号多起来以后平铺会糊成一片白卡，分组是唯一的降噪手段，
 * 所以判定必须准：
 * - 暂停的账号今天不跑，不能混进「待签到」——那会让人以为漏签了；
 * - 刚签完的卡要在原地收窄一会儿，不能立刻被挪进「已完成」；
 * - 组的顺序固定，拖拽只能改组内的先后。
 */
class BoardGroupTest {

    private fun entry(platform: Platform = Platform.NETEASE, slot: Int = 0) = AccountEntry(
        ref = AccountRef(platform, slot),
        label = platform.label,
        platform = platform,
        slot = slot,
        expired = false,
        paused = false,
        hasCredentials = true,
    )

    private fun state(kind: AccountState) = AccountCardState(kind, "")

    @Test
    fun `出问题的归到要处理`() {
        assertEquals(BoardGroup.PROBLEM, BoardGroup.of(AccountState.FAILED))
        assertEquals(BoardGroup.PROBLEM, BoardGroup.of(AccountState.EXPIRED))
        assertEquals(BoardGroup.PROBLEM, BoardGroup.of(AccountState.NONE))
    }

    @Test
    fun `没签完的归到待签到`() {
        assertEquals(BoardGroup.PENDING, BoardGroup.of(AccountState.PENDING))
        assertEquals(BoardGroup.PENDING, BoardGroup.of(AccountState.RUNNING))
    }

    @Test
    fun `做完的归到已完成暂停的单独一组`() {
        assertEquals(BoardGroup.DONE, BoardGroup.of(AccountState.DONE))
        assertEquals(BoardGroup.PAUSED, BoardGroup.of(AccountState.PAUSED))
    }

    @Test
    fun `分组后每张卡都在且只在一个组里`() {
        val entries = listOf(
            entry(Platform.NETEASE, 0),
            entry(Platform.BILIBILI, 0),
            entry(Platform.TIEBA, 0),
            entry(Platform.MIHOYO, 0),
        )
        val states = mapOf(
            entries[0].ref to state(AccountState.PENDING),
            entries[1].ref to state(AccountState.DONE),
            entries[2].ref to state(AccountState.FAILED),
            entries[3].ref to state(AccountState.PAUSED),
        )

        val groups = groupAccounts(entries, states)

        assertEquals(1, groups[BoardGroup.PENDING]?.size)
        assertEquals(1, groups[BoardGroup.DONE]?.size)
        assertEquals(1, groups[BoardGroup.PROBLEM]?.size)
        assertEquals(1, groups[BoardGroup.PAUSED]?.size)
        assertEquals(entries.size, groups.values.sumOf { it.size })
    }

    @Test
    fun `组内保持用户排好的顺序`() {
        val a = entry(Platform.NETEASE, 0)
        val b = entry(Platform.BILIBILI, 0)
        val c = entry(Platform.TIEBA, 0)
        val states = mapOf(
            a.ref to state(AccountState.PENDING),
            b.ref to state(AccountState.PENDING),
            c.ref to state(AccountState.PENDING),
        )

        val groups = groupAccounts(listOf(c, a, b), states)

        assertEquals(listOf(c.ref, a.ref, b.ref), groups[BoardGroup.PENDING]?.map { it.ref })
    }

    @Test
    fun `刚签完的卡还留在待签到`() {
        val a = entry(Platform.NETEASE, 0)
        val states = mapOf(a.ref to state(AccountState.DONE))

        val groups = groupAccounts(listOf(a), states, recentDone = setOf(a.ref))

        assertEquals(1, groups[BoardGroup.PENDING]?.size)
        assertEquals(0, groups[BoardGroup.DONE]?.size)
    }

    @Test
    fun `空组不占位`() {
        val a = entry(Platform.NETEASE, 0)
        val states = mapOf(a.ref to state(AccountState.PENDING))

        val groups = groupAccounts(listOf(a), states)

        assertTrue(groups[BoardGroup.PROBLEM]?.isEmpty() == true)
        assertTrue(groups[BoardGroup.DONE]?.isEmpty() == true)
    }

    @Test
    fun `拖完只改组内先后组的顺序不动`() {
        val problem = entry(Platform.NETEASE, 0)
        val pendingA = entry(Platform.BILIBILI, 0)
        val pendingB = entry(Platform.TIEBA, 0)
        val done = entry(Platform.MIHOYO, 0)
        val current = listOf(problem.ref, pendingA.ref, pendingB.ref, done.ref)

        val merged = mergeGroupOrder(
            current = current,
            groupRefs = listOf(pendingA.ref, pendingB.ref),
            newGroupOrder = listOf(pendingB.ref, pendingA.ref),
        )

        assertEquals(listOf(problem.ref, pendingB.ref, pendingA.ref, done.ref), merged)
    }

    @Test
    fun `拖完长度对不上就不动`() {
        val a = entry(Platform.NETEASE, 0)
        val b = entry(Platform.BILIBILI, 0)
        val current = listOf(a.ref, b.ref)

        val merged = mergeGroupOrder(
            current = current,
            groupRefs = listOf(a.ref, b.ref),
            newGroupOrder = listOf(a.ref),
        )

        assertEquals(current, merged)
    }
}
