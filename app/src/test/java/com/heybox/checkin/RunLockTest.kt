package com.heybox.checkin

import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.Platform
import com.heybox.checkin.work.RunLock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 执行锁与等待队列：所有账号串行执行，后来者排队而不是随机推迟。
 *
 * RunLock 是进程级 object，测试之间会残留状态，每个用例后都要清干净。
 */
class RunLockTest {

    private val heybox0 = AccountRef.heybox(0)
    private val heybox1 = AccountRef.heybox(1)
    private val bilibili0 = AccountRef(Platform.BILIBILI, 0)

    @After
    fun cleanUp() {
        RunLock.release()
        RunLock.clearQueue()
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
    fun `清空队列后没有等待的账号`() {
        RunLock.tryAcquire(heybox0)
        RunLock.enqueue(heybox1)
        RunLock.clearQueue()

        assertEquals(0, RunLock.waitingCount())
        assertNull(RunLock.pollNext())
    }
}
