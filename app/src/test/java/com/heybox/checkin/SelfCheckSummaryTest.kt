package com.heybox.checkin

import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountHealth
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.HealthState
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.summarizeAccounts
import com.heybox.checkin.data.summarizeHealth
import com.heybox.checkin.data.summarizeSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自检里「账号」「自动签到」两行是纯函数，能直接单测。
 *
 * 这两个函数以前只读小黑盒槽位 0：多平台之后，B 站/贴米游社的账号
 * 登录过期或没排上闹钟，自检里完全看不见。
 */
class SelfCheckSummaryTest {

    private fun entry(
        platform: Platform,
        slot: Int = 0,
        label: String = "${platform.label} ${slot + 1}",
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
    )

    @Test
    fun `没有账号时提示先添加`() {
        val item = summarizeAccounts(emptyList())
        assertFalse(item.ok)
        assertTrue(item.detail, item.detail.contains("还没有账号"))
    }

    @Test
    fun `多平台账号都算进登录状态`() {
        val accounts = listOf(
            entry(Platform.HEYBOX, 0, "账号 1"),
            entry(Platform.BILIBILI, 0, "B站 1", expired = true),
            entry(Platform.MIHOYO, 0),
        )
        val item = summarizeAccounts(accounts)
        assertFalse("有账号过期就该报出来", item.ok)
        assertTrue("过期的平台名要念出来", item.detail.contains("过期 1"))
        assertTrue("B 站要出现在详情里", item.detail.contains("B站"))
    }

    @Test
    fun `全部正常时通过并报出正常数`() {
        val item = summarizeAccounts(
            listOf(entry(Platform.HEYBOX, 0), entry(Platform.TIEBA, 0), entry(Platform.SONKWO, 1)),
        )
        assertTrue(item.ok)
        assertTrue(item.detail, item.detail.contains("正常 3"))
    }

    @Test
    fun `缺凭据的账号要让登录状态不过`() {
        val item = summarizeAccounts(listOf(entry(Platform.HEYBOX, 0, hasCredentials = false)))
        assertFalse(item.ok)
        assertTrue(item.detail, item.detail.contains("缺凭据 1"))
    }

    @Test
    fun `自动签到关闭时直接报关闭`() {
        val item = summarizeSchedule(listOf(entry(Platform.HEYBOX)), scheduled = false, now = 1000L) { 0L }
        assertFalse(item.ok)
        assertEquals("已关闭", item.detail)
    }

    @Test
    fun `任一账号没排上就要报出来并点名`() {
        val accounts = listOf(
            entry(Platform.HEYBOX, 0, "账号 1"),
            entry(Platform.BILIBILI, 1, "B站 2"),
        )
        val item = summarizeSchedule(accounts, scheduled = true, now = 1_000L) { ref ->
            if (ref.platform == Platform.HEYBOX) 2_000L else 0L
        }
        assertFalse(item.ok)
        assertTrue(item.detail, item.detail.contains("1/2"))
        assertTrue("要点名是哪个账号没排上", item.detail.contains("B站 2"))
    }

    @Test
    fun `暂停和过期的账号不算没排上`() {
        val accounts = listOf(
            entry(Platform.HEYBOX, 0, paused = true),
            entry(Platform.BILIBILI, 0, expired = true),
            entry(Platform.TIEBA, 0),
        )
        val item = summarizeSchedule(accounts, scheduled = true, now = 1_000L) { ref ->
            if (ref.platform == Platform.TIEBA) 2_000L else 0L
        }
        assertTrue(item.ok)
        assertTrue(item.detail, item.detail.contains("1/1"))
    }

    @Test
    fun `可执行账号全被暂停时说明情况而不是报错`() {
        val item = summarizeSchedule(
            listOf(entry(Platform.HEYBOX, 0, paused = true)),
            scheduled = true,
            now = 1_000L,
        ) { 0L }
        assertTrue(item.ok)
        assertTrue(item.detail, item.detail.contains("都已暂停或过期"))
    }

    @Test
    fun `平台登录态把失效与问不到分开说`() {
        val health = listOf(
            health(Platform.NETEASE, HealthState.OK),
            health(Platform.BILIBILI, HealthState.EXPIRED),
            health(Platform.WEIBO, HealthState.UNKNOWN),
        )
        val item = summarizeHealth(health)

        assertFalse("有账号登录失效就该报出来", item.ok)
        assertTrue(item.detail, item.detail.contains("正常 1"))
        assertTrue(item.detail, item.detail.contains("登录失效 1（B站）"))
        assertTrue(item.detail, item.detail.contains("暂时无法确认 1（微博）"))
    }

    @Test
    fun `没有可检查的账号时不算失败`() {
        val item = summarizeHealth(emptyList())
        assertTrue(item.ok)
        assertTrue(item.detail, item.detail.contains("没有可检查的账号"))
    }

    private fun health(platform: Platform, state: HealthState) = AccountHealth(
        ref = AccountRef(platform, 0),
        label = platform.label,
        platform = platform,
        state = state,
        detail = "",
    )
}
