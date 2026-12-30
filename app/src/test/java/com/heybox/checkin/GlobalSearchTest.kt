package com.heybox.checkin

import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.Platform
import com.heybox.checkin.ui.AccountCardState
import com.heybox.checkin.ui.AccountSearchFilter
import com.heybox.checkin.ui.AccountState
import com.heybox.checkin.ui.BoardGroup
import com.heybox.checkin.ui.GlobalSearchAction
import com.heybox.checkin.ui.LoginFilter
import com.heybox.checkin.ui.filterSearchAccounts
import com.heybox.checkin.ui.searchActions
import com.heybox.checkin.ui.searchPlatforms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全局搜索的匹配与筛选。
 *
 * 这里保护的是「账号多起来以后还能不能找到」：
 * 备注、平台昵称、账号 id、平台英文 id 都要能搜；筛选必须是交集，不能一个条件命中就放行。
 */
class GlobalSearchTest {

    private fun entry(
        platform: Platform,
        slot: Int = 0,
        label: String = "${platform.label}${slot + 1}",
        alias: String = "",
        displayName: String? = null,
        accountId: String? = null,
        expired: Boolean = false,
        paused: Boolean = false,
        hasCredentials: Boolean = true,
    ) = AccountEntry(
        ref = AccountRef(platform, slot),
        label = label,
        platform = platform,
        slot = slot,
        expired = expired,
        paused = paused,
        hasCredentials = hasCredentials,
        alias = alias,
        displayName = displayName,
        accountId = accountId,
    )

    private fun state(kind: AccountState) = AccountCardState(kind, "")

    private val accounts = listOf(
        entry(Platform.HEYBOX, 0, label = "大号", alias = "夜航", accountId = "hx8821"),
        entry(Platform.BILIBILI, 0, label = "追番号", alias = "追番号", displayName = "阿追", accountId = "bili_5421"),
        entry(Platform.BILIBILI, 1, label = "学习号", alias = "学习号", displayName = "自习室", accountId = "bili_7788"),
        entry(Platform.TIEBA, 0, label = "老号", alias = "老号", accountId = "tb_3090", expired = true),
        entry(Platform.NETEASE, 0, label = "音乐号", alias = "音乐号", displayName = "听歌的人", accountId = "ne_2241"),
    )

    @Test
    fun `备注、平台昵称和账号 id 都能搜到`() {
        val states = accounts.associate { it.ref to state(AccountState.DONE) }
        fun search(query: String) = filterSearchAccounts(
            accounts = accounts,
            states = states,
            query = query,
            filter = AccountSearchFilter(),
            gainRefs = emptySet(),
        ).map { it.ref }

        assertEquals(listOf(AccountRef(Platform.HEYBOX, 0)), search("夜航"))
        assertEquals(listOf(AccountRef(Platform.BILIBILI, 0)), search("阿追"))
        assertEquals(listOf(AccountRef(Platform.TIEBA, 0)), search("tb_3090"))
    }

    @Test
    fun `平台中文名和英文 id 都能搜`() {
        val states = accounts.associate { it.ref to state(AccountState.DONE) }
        assertEquals(
            listOf(AccountRef(Platform.BILIBILI, 0), AccountRef(Platform.BILIBILI, 1)),
            filterSearchAccounts(accounts, states, "bilibili", AccountSearchFilter(), emptySet()).map { it.ref },
        )
        assertEquals(
            listOf(AccountRef(Platform.BILIBILI, 0), AccountRef(Platform.BILIBILI, 1)),
            filterSearchAccounts(accounts, states, "B站", AccountSearchFilter(), emptySet()).map { it.ref },
        )
    }

    @Test
    fun `空格分词后每个词都要命中`() {
        val states = accounts.associate { it.ref to state(AccountState.DONE) }
        assertEquals(
            listOf(AccountRef(Platform.BILIBILI, 0)),
            filterSearchAccounts(accounts, states, "bili 追番", AccountSearchFilter(), emptySet()).map { it.ref },
        )
        assertEquals(
            emptyList<AccountRef>(),
            filterSearchAccounts(accounts, states, "bili 老号", AccountSearchFilter(), emptySet()).map { it.ref },
        )
    }

    @Test
    fun `平台多选是并集`() {
        val states = accounts.associate { it.ref to state(AccountState.DONE) }
        val filter = AccountSearchFilter(platforms = setOf(Platform.BILIBILI, Platform.TIEBA))
        assertEquals(
            listOf(
                AccountRef(Platform.BILIBILI, 0),
                AccountRef(Platform.BILIBILI, 1),
                AccountRef(Platform.TIEBA, 0),
            ),
            filterSearchAccounts(accounts, states, "", filter, emptySet()).map { it.ref },
        )
    }

    @Test
    fun `今日状态按分组筛`() {
        val states = mapOf(
            accounts[0].ref to state(AccountState.PENDING),
            accounts[1].ref to state(AccountState.DONE),
            accounts[2].ref to state(AccountState.PENDING),
            accounts[3].ref to state(AccountState.EXPIRED),
            accounts[4].ref to state(AccountState.PAUSED),
        )
        assertEquals(
            listOf(AccountRef(Platform.HEYBOX, 0), AccountRef(Platform.BILIBILI, 1)),
            filterSearchAccounts(accounts, states, "", AccountSearchFilter(group = BoardGroup.PENDING), emptySet()).map { it.ref },
        )
        assertEquals(
            listOf(AccountRef(Platform.TIEBA, 0)),
            filterSearchAccounts(accounts, states, "", AccountSearchFilter(group = BoardGroup.PROBLEM), emptySet()).map { it.ref },
        )
    }

    @Test
    fun `登录状态筛`() {
        val states = accounts.associate { it.ref to state(AccountState.DONE) }
        assertEquals(
            listOf(AccountRef(Platform.TIEBA, 0)),
            filterSearchAccounts(accounts, states, "", AccountSearchFilter(login = LoginFilter.EXPIRED), emptySet()).map { it.ref },
        )
        val normal = accounts.map { it.ref } - AccountRef(Platform.TIEBA, 0)
        assertEquals(
            normal,
            filterSearchAccounts(accounts, states, "", AccountSearchFilter(login = LoginFilter.NORMAL), emptySet()).map { it.ref },
        )
    }

    @Test
    fun `只看今天有收益按账号判断`() {
        val states = accounts.associate { it.ref to state(AccountState.DONE) }
        val gainRefs = setOf(AccountRef(Platform.HEYBOX, 0), AccountRef(Platform.BILIBILI, 1))
        assertEquals(
            listOf(AccountRef(Platform.HEYBOX, 0), AccountRef(Platform.BILIBILI, 1)),
            filterSearchAccounts(accounts, states, "", AccountSearchFilter(onlyGain = true), gainRefs).map { it.ref },
        )
    }

    @Test
    fun `筛选条件叠加是交集`() {
        val states = accounts.associate { it.ref to state(AccountState.PENDING) }
        val filter = AccountSearchFilter(
            platforms = setOf(Platform.BILIBILI),
            group = BoardGroup.PENDING,
            login = LoginFilter.NORMAL,
            onlyGain = true,
        )
        assertEquals(
            listOf(AccountRef(Platform.BILIBILI, 1)),
            filterSearchAccounts(accounts, states, "学习", filter, setOf(AccountRef(Platform.BILIBILI, 1))).map { it.ref },
        )
    }

    @Test
    fun `平台搜索命中中文名和英文 id`() {
        assertEquals(listOf(Platform.BILIBILI), searchPlatforms("B站"))
        assertEquals(listOf(Platform.BILIBILI), searchPlatforms("bilibili"))
        assertEquals(emptyList<Platform>(), searchPlatforms("小红书"))
    }

    @Test
    fun `功能入口能按关键词搜到`() {
        assertEquals(listOf(GlobalSearchAction.DATA), searchActions("备份").filter { it == GlobalSearchAction.DATA })
        assertEquals(listOf(GlobalSearchAction.ACHIEVEMENTS), searchActions("勋章"))
        assertTrue(searchActions("报告").containsAll(listOf(GlobalSearchAction.ANNUAL, GlobalSearchAction.MONTHLY)))
        assertEquals(emptyList<GlobalSearchAction>(), searchActions("小红书"))
    }

    @Test
    fun `空查询没有筛选时返回全部有筛选才收窄`() {
        val states = accounts.associate { it.ref to state(AccountState.DONE) }
        assertEquals(
            accounts.map { it.ref },
            filterSearchAccounts(accounts, states, "", AccountSearchFilter(), emptySet()).map { it.ref },
        )
        assertEquals(
            listOf(AccountRef(Platform.NETEASE, 0)),
            filterSearchAccounts(accounts, states, "", AccountSearchFilter(platforms = setOf(Platform.NETEASE)), emptySet()).map { it.ref },
        )
    }
}
