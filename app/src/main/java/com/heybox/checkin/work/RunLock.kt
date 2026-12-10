package com.heybox.checkin.work

import com.heybox.checkin.data.AccountRef
import java.util.concurrent.atomic.AtomicInteger

/**
 * 进程内互斥：闹钟、前台服务兜底、界面「立即执行一次」可能同时发起，
 * 不加锁会出现两次签到请求叠加（对官方来说就是异常高频行为）。
 *
 * 所有账号共用一把锁、串行执行；锁里记着当前是谁，方便区分「自己重复 start」和「另一个账号在跑」。
 */
object RunLock {
    private val running = AtomicInteger(-1)

    fun tryAcquire(ref: AccountRef): Boolean = running.compareAndSet(-1, ref.lockCode)

    fun isBusy(): Boolean = running.get() >= 0

    /** 这个账号是否正在跑。 */
    fun isBusy(ref: AccountRef): Boolean = running.get() == ref.lockCode

    fun release() {
        running.set(-1)
    }
}
