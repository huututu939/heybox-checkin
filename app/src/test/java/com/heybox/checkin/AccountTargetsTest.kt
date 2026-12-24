package com.heybox.checkin

import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AccountTarget
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.isRunnable
import com.heybox.checkin.data.pendingTargets
import com.heybox.checkin.data.progressOf
import com.heybox.checkin.data.runnableTargets
import com.heybox.checkin.data.targets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「今天该签谁」的口径。
 *
 * 首页、桌面小组件、快捷设置磁贴、执行中通知都从这里取，
 * 这套判断散开就容易两处显示得不一样，所以钉死在这里。
 */
class AccountTargetsTest {

    private fun entry(
        platform: Platform = Platform.HEYBOX,
        slot: Int = 0,
        hasCredentials: Boolean = true,
        expired: Boolean = false,
        paused: Boolean = false,
    ) = AccountEntry(
        ref = AccountRef(platform, slot),
        label = "${platform.id}:$slot",
        platform = platform,
        slot = slot,
        expired = expired,
        paused = paused,
        hasCredentials = hasCredentials,
    )

    private fun record(signed: Boolean, error: String? = null) = RunRecord(
        at = 0L,
        executed = true,
        expDelta = null,
        coinDelta = 0L,
        batteryDelta = null,
        exp = 0,
        coin = 0,
        battery = null,
        level = null,
        maxExp = null,
        signed = signed,
        taskStates = emptyMap(),
        error = error,
    )

    @Test
    fun `有凭据没暂停没过期才算能跑`() {
        assertTrue(isRunnable(entry()))
        assertFalse(isRunnable(entry(hasCredentials = false)))
        assertFalse(isRunnable(entry(expired = true)))
        assertFalse(isRunnable(entry(paused = true)))
    }

    @Test
    fun `失败也算跑过了但没签成`() {
        val list = targets(
            listOf(entry()),
        ) { record(signed = false, error = "网络失败") }
        assertFalse(list.first().done)
        assertTrue(list.first().pending)
    }

    @Test
    fun `签成且没报错才算完成`() {
        val list = targets(listOf(entry())) { record(signed = true) }
        assertTrue(list.first().done)
        assertFalse(list.first().pending)
    }

    @Test
    fun `今天还没签成的才是待执行`() {
        val entries = listOf(
            entry(Platform.HEYBOX, 0),
            entry(Platform.BILIBILI, 0),
            entry(Platform.TIEBA, 0),
        )
        val done = setOf(AccountRef(Platform.BILIBILI, 0).id)
        val list = targets(entries) { ref ->
            if (ref.id in done) record(signed = true) else null
        }
        val pending = pendingTargets(list)
        assertEquals(2, pending.size)
        assertFalse(pending.any { it.ref == AccountRef(Platform.BILIBILI, 0) })
    }

    @Test
    fun `暂停和过期的账号不进待执行`() {
        val entries = listOf(
            entry(Platform.HEYBOX, 0),
            entry(Platform.BILIBILI, 0, paused = true),
            entry(Platform.TIEBA, 0, expired = true),
        )
        val pending = pendingTargets(targets(entries) { null })
        assertEquals(1, pending.size)
        assertEquals(AccountRef(Platform.HEYBOX, 0), pending.first().ref)
    }

    @Test
    fun `一键执行跑的是所有能跑的`() {
        val entries = listOf(
            entry(Platform.HEYBOX, 0),
            entry(Platform.BILIBILI, 0, paused = true),
        )
        val runnable = runnableTargets(targets(entries) { null })
        assertEquals(1, runnable.size)
        assertEquals(AccountRef(Platform.HEYBOX, 0), runnable.first().ref)
    }

    @Test
    fun `进度是已完成几个除以总共几个`() {
        val entries = listOf(
            entry(Platform.HEYBOX, 0),
            entry(Platform.BILIBILI, 0),
            entry(Platform.TIEBA, 0),
        )
        val done = setOf(AccountRef(Platform.HEYBOX, 0).id)
        val progress = progressOf(targets(entries) { ref ->
            if (ref.id in done) record(signed = true) else null
        })
        assertEquals(1, progress.done)
        assertEquals(3, progress.total)
        assertEquals(2, progress.pending)
        assertFalse(progress.allDone)
        assertFalse(progress.empty)
    }

    @Test
    fun `全部签完时进度是完成态`() {
        val entries = listOf(entry(Platform.HEYBOX, 0), entry(Platform.BILIBILI, 0))
        val progress = progressOf(targets(entries) { record(signed = true) })
        assertTrue(progress.allDone)
        assertEquals(0, progress.pending)
    }

    @Test
    fun `一个能跑的账号都没有时进度是空的`() {
        val progress = progressOf(targets(emptyList()) { null })
        assertTrue(progress.empty)
        assertEquals(0, progress.total)
        assertFalse(progress.allDone)
    }
}
