package com.heybox.checkin

import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.Platform
import com.heybox.checkin.work.RunLock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 执行锁与等待队列：所有账号串行执行，后来者排队而不是随机推迟。
 *
 * RunLock 是进程级 object，测试之间会残留状态，每个用例后都要清干净。
 *
 * 租约那部分针对的是「持有者被系统冻结、永远不释放」的场景：
 * 锁必须能被抢占，而且原持有者恢复后不能把新持有者的锁误清掉。
 */
class RunLockTest {

    private val heybox0 = AccountRef.heybox(0)
    private val heybox1 = AccountRef.heybox(1)
    private val bilibili0 = AccountRef(Platform.BILIBILI, 0)

    /** 假时钟：手动往前拨，模拟进程被冻结。 */
    private var now = 1_000_000L

    @After
    fun cleanUp() {
        RunLock.useClock { now }
        now = 1_000_000L
    }

    private fun useFakeClock() {
        RunLock.useClock { now }
    }

    @Test
    fun `同一时刻只有一个账号能拿到锁`() {
        assertTrue(RunLock.tryAcquire(heybox0))
        assertFalse(RunLock.tryAcquire(heybox1))
    }

    @Test
    fun `拿到锁后显示为忙`() {
        RunLock.tryAcquire(heybox0)
        assertTrue(RunLock.isBusy())
        assertTrue(RunLock.isBusy(heybox0))
        // 别的账号不算自己正在跑
        assertFalse(RunLock.isBusy(heybox1))
    }

    @Test
    fun `释放后可以拿到锁`() {
        RunLock.tryAcquire(heybox0)
        RunLock.release()
        assertFalse(RunLock.isBusy())
        assertTrue(RunLock.tryAcquire(heybox1))
    }

    @Test
    fun `第二个账号被拒后入队`() {
        RunLock.tryAcquire(heybox0)
        assertTrue(RunLock.enqueue(heybox1))
        assertEquals(1, RunLock.waitingCount())
    }

    @Test
    fun `队列里同一个账号不重复入队`() {
        RunLock.tryAcquire(heybox0)
        assertTrue(RunLock.enqueue(heybox1))
        assertFalse(RunLock.enqueue(heybox1))
        assertEquals(1, RunLock.waitingCount())
    }

    @Test
    fun `释放后取出的是最早入队的账号`() {
        RunLock.tryAcquire(heybox0)
        RunLock.enqueue(heybox1)
        RunLock.enqueue(bilibili0)
        RunLock.release()

        assertEquals(heybox1, RunLock.pollNext())
        assertEquals(bilibili0, RunLock.pollNext())
    }

    @Test
    fun `取完队列为空`() {
        RunLock.tryAcquire(heybox0)
        RunLock.enqueue(heybox1)
        RunLock.release()

        assertEquals(heybox1, RunLock.pollNext())
        assertNull(RunLock.pollNext())
        assertEquals(0, RunLock.waitingCount())
    }

    @Test
    fun `排队时手动执行的标记要一起带出去`() {
        // 手动补跑的账号失败后不该再自动排重试；标记丢了就会变回自动语义
        RunLock.tryAcquire(heybox0)
        RunLock.enqueue(heybox1, force = true)
        RunLock.enqueue(bilibili0)
        RunLock.release()

        val first = RunLock.pollNextRequest()
        assertEquals(heybox1, first?.ref)
        assertTrue(first?.force == true)
        assertFalse(RunLock.pollNextRequest()?.force == true)
    }

    @Test
    fun `已在队列的账号后来变成手动执行时标记升级`() {
        RunLock.tryAcquire(heybox0)
        RunLock.enqueue(heybox1) // 先被闹钟自动排进来
        assertFalse(RunLock.enqueue(heybox1, force = true))
        RunLock.release()
        assertTrue("后一次手动执行不能丢掉 force 标记", RunLock.pollNextRequest()?.force == true)
    }

    @Test
    fun `移除后不再从队列取到`() {
        RunLock.tryAcquire(heybox0)
        RunLock.enqueue(heybox1)
        assertTrue(RunLock.remove(heybox1))
        assertFalse(RunLock.remove(heybox1))
        RunLock.release()
        assertNull(RunLock.pollNextRequest())
        assertEquals(0, RunLock.waitingCount())
    }

    @Test
    fun `清空队列后没有等待的账号`() {
        RunLock.tryAcquire(heybox0)
        RunLock.enqueue(heybox1)
        RunLock.clearQueue()

        assertEquals(0, RunLock.waitingCount())
        assertNull(RunLock.pollNext())
    }

    /* ------------------------------------------------------ 租约 */

    @Test
    fun `拿到锁会返回一个令牌`() {
        val lease = RunLock.acquire(heybox0)
        assertNotNull(lease)
    }

    @Test
    fun `拿着令牌才能释放`() {
        val lease = RunLock.acquire(heybox0)
        assertNotNull(lease)
        assertTrue(RunLock.release(lease))
        assertFalse(RunLock.isBusy())
    }

    @Test
    fun `租约过期后不再算忙`() {
        useFakeClock()
        RunLock.acquire(heybox0)
        assertTrue(RunLock.isBusy())
        // 进程被冻结，租约没人续
        now += RunLock.LEASE_MS + 1
        assertFalse(RunLock.isBusy())
    }

    @Test
    fun `租约过期后可以被抢占`() {
        useFakeClock()
        RunLock.acquire(heybox0)
        now += RunLock.LEASE_MS + 1
        // 卡死的持有者挡着路时，别的账号要能接管
        assertTrue(RunLock.tryAcquire(heybox1))
        assertTrue(RunLock.isBusy(heybox1))
    }

    @Test
    fun `心跳能让租约续命`() {
        useFakeClock()
        RunLock.acquire(heybox0)
        now += RunLock.LEASE_MS - 1_000L
        RunLock.heartbeat()
        now += 2_000L
        // 续过租约，还差一点点才到期，所以仍然算忙
        assertTrue(RunLock.isBusy())
    }

    @Test
    fun `租约没过期时抢不走`() {
        useFakeClock()
        RunLock.acquire(heybox0)
        now += RunLock.LEASE_MS - 1
        assertFalse(RunLock.tryAcquire(heybox1))
    }

    @Test
    fun `原持有者恢复后不能清掉新持有者的锁`() {
        useFakeClock()
        val stale = RunLock.acquire(heybox0)
        assertNotNull(stale)
        // 冻结 → 租约过期 → 别人接管
        now += RunLock.LEASE_MS + 1
        val fresh = RunLock.acquire(heybox1)
        assertNotNull(fresh)
        // 原持有者这时才恢复并走 finally：它的令牌已经过期，不能动新持有者的锁
        assertFalse(RunLock.release(stale))
        assertTrue(RunLock.isBusy(heybox1))
    }

    @Test
    fun `租约过期后原令牌释放无效但新令牌有效`() {
        useFakeClock()
        val stale = RunLock.acquire(heybox0)
        now += RunLock.LEASE_MS + 1
        val fresh = RunLock.acquire(heybox1)
        assertFalse(RunLock.release(stale))
        assertTrue(RunLock.release(fresh))
        assertFalse(RunLock.isBusy())
    }

    @Test
    fun `有持有者但租约已过期时仍有持有者`() {
        useFakeClock()
        RunLock.acquire(heybox0)
        assertTrue(RunLock.hasHolder())
        now += RunLock.LEASE_MS + 1
        // 持有者还在（只是卡死了），但不算忙
        assertTrue(RunLock.hasHolder())
        assertFalse(RunLock.isBusy())
        assertEquals(0L, RunLock.leaseRemainingMs())
    }

    @Test
    fun `没人持有时剩余租约为零`() {
        assertEquals(0L, RunLock.leaseRemainingMs())
        assertFalse(RunLock.hasHolder())
    }

    @Test
    fun `释放空令牌不报错也不动状态`() {
        RunLock.acquire(heybox0)
        assertFalse(RunLock.release(null))
        assertTrue(RunLock.isBusy())
    }
}
