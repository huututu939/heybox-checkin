package com.heybox.checkin.work

import com.heybox.checkin.data.AccountRef
import java.util.concurrent.atomic.AtomicInteger

/**
 * 进程内互斥：闹钟、前台服务兜底、界面「立即执行一次」可能同时发起，
 * 不加锁会出现两次签到请求叠加（对官方来说就是异常高频行为）。
 *
 * 所有账号共用一把锁、串行执行；锁里记着当前是谁，方便区分「自己重复 start」和「另一个账号在跑」。
 *
 * 等待的账号排成 FIFO 队列，不随机推迟：随机推迟在账号多时会互相推挤，
 * 最后几个可能被推到窗口外面。队列只在进程内——进程被杀就丢了，
 * 兜底靠看门狗（4 小时）与截止闹钟。
 */
object RunLock {
    private val running = AtomicInteger(-1)

    /** 等待中的账号，按入队顺序。锁外的对象 synchronized 保护。 */
    private val waiting = ArrayDeque<AccountRef>()
    private val queueLock = Any()

    fun tryAcquire(ref: AccountRef): Boolean = running.compareAndSet(-1, ref.lockCode)

    fun isBusy(): Boolean = running.get() >= 0

    /** 这个账号是否正在跑。 */
    fun isBusy(ref: AccountRef): Boolean = running.get() == ref.lockCode

    /** 等待中的账号数。 */
    fun waitingCount(): Int = synchronized(queueLock) { waiting.size }

    /**
     * 把账号排进等待队列。已经在队里就不重复排。
     *
     * @return true 表示新排进去的，false 表示队列里已经有了。
     */
    fun enqueue(ref: AccountRef): Boolean = synchronized(queueLock) {
        if (waiting.any { it == ref }) return false
        waiting.addLast(ref)
        true
    }

    /**
     * 取出队首等待的账号。
     *
     * 调用方负责起服务——队列只管顺序，不碰 Android 的东西。
     */
    fun pollNext(): AccountRef? = synchronized(queueLock) {
        if (waiting.isEmpty()) null else waiting.removeFirst()
    }

    /** 清空等待队列。账号被删或被暂停时用得上。 */
    fun clearQueue() = synchronized(queueLock) { waiting.clear() }

    fun release() {
        running.set(-1)
    }
}
