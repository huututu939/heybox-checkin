package com.heybox.checkin.work

import com.heybox.checkin.data.AccountRef
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 进程内互斥：闹钟、前台服务兜底、界面「立即执行一次」可能同时发起，
 * 不加锁会出现两次签到请求叠加（对官方来说就是异常高频行为）。
 *
 * 所有账号共用一把锁、串行执行；锁里记着当前是谁，方便区分「自己重复 start」和「另一个账号在跑」。
 *
 * 等待的账号排成 FIFO 队列，不随机推迟：随机推迟在账号多时会互相推挤，
 * 最后几个可能被推到窗口外面。队列只在进程内——进程被杀就丢了，
 * 兜底靠看门狗（4 小时）与截止闹钟。
 *
 * ## 租约
 *
 * 这把锁原本只有「持有 / 释放」两态。问题在于：持有者如果被系统挂起（进程冻结），
 * 它就永远走不到 `finally` 里的释放，锁会被一直占着——其它所有账号从此全部堵死，
 * 看门狗也因为「有账号在跑」而一步都不动。
 *
 * 现在锁带一个**租约**：持有者要定期续租（心跳），超过 [LEASE_MS] 没续就视为已经死了，
 * 任何人都能抢占。抢占时把原持有者从「正在跑」里摘掉，让看门狗重新判定、让排队中的账号接上。
 *
 * 心跳由持有者自己打点——正常执行时每一步都会续；被冻结时打不了点，租约自然过期。
 * 这是**用墙钟判定的超时**，不依赖协程定时器，所以冻结期间也照样生效。
 *
 * ## 为什么用令牌释放
 *
 * 锁被抢占后，原持有者可能过一会儿才恢复并走到 `finally`。如果那时它无条件释放，
 * 就会把**新持有者**的锁也清掉，两个账号同时在跑——比卡死更糟。
 * 所以每次获取返回一个 [Lease] 令牌（带代次号），释放时必须交回同一个令牌才生效。
 */
object RunLock {

    /** 租约时长：多久没续租就认为持有者已经死了。 */
    const val LEASE_MS = 10 * 60_000L

    /** 当前持有者；null 表示没人持有。 */
    private data class Holder(val ref: AccountRef, val epoch: Long, val leaseUntil: Long)

    /** 获取锁的凭证。释放时必须交回同一个对象。 */
    class Lease internal constructor(internal val epoch: Long, internal val ref: AccountRef)

    private val holder = AtomicReference<Holder?>(null)

    /** 代次号：每次获取都自增，用来区分「同一个账号的两次获取」。 */
    private val epochSeq = AtomicLong(0)

    /** 等待中的账号，按入队顺序。锁外的对象 synchronized 保护。 */
    private val waiting = ArrayDeque<QueuedRun>()

    /**
     * 队列里的一项：账号 + 这次是不是「手动执行」。
     *
     * 手动执行（force）失败后不该再自动排重试——人就在旁边看着。
     * 以前队列只存账号，排队的那几个会丢掉这个标记，补跑时又变回自动语义。
     */
    data class QueuedRun(val ref: AccountRef, val force: Boolean)
    private val queueLock = Any()

    /** 取当前墙钟的接口，单测可注入假时钟。 */
    private var clock: () -> Long = { System.currentTimeMillis() }

    /**
     * 拿锁。拿不到返回 null。
     *
     * 租约已过期时直接接管——原持有者多半被系统冻结了，等它自己释放要等到天亮。
     */
    fun acquire(ref: AccountRef): Lease? {
        while (true) {
            val current = holder.get()
            val now = clock()
            if (current == null) {
                val epoch = epochSeq.incrementAndGet()
                if (holder.compareAndSet(null, Holder(ref, epoch, now + LEASE_MS))) {
                    return Lease(epoch, ref)
                }
                continue
            }
            if (current.leaseUntil > now) return null
            // 租约过期：接管。用 CAS 保证只有一个调用方抢到。
            val epoch = epochSeq.incrementAndGet()
            if (holder.compareAndSet(current, Holder(ref, epoch, now + LEASE_MS))) {
                return Lease(epoch, ref)
            }
        }
    }

    /** 只关心成不成功的版本；拿不到就是 false。 */
    fun tryAcquire(ref: AccountRef): Boolean = acquire(ref) != null

    /**
     * 续租：持有者在每一步之后调用，表示「我还活着」。
     *
     * 被冻结时这个方法调不到——租约自然过期，这正是我们要的行为。
     * 传入 [lease] 时只续自己那一代；锁被抢占后原持有者恢复继续跑，
     * 它的心跳不能给新持有者续命。
     */
    fun heartbeat(lease: Lease? = null) {
        while (true) {
            val current = holder.get() ?: return
            if (lease != null && current.epoch != lease.epoch) return
            val renewed = current.copy(leaseUntil = clock() + LEASE_MS)
            if (holder.compareAndSet(current, renewed)) return
        }
    }

    /**
     * 释放锁。必须交回当初拿到的 [Lease]，否则不动。
     *
     * 交错令牌（锁已被抢占）时返回 false，不碰当前状态。
     */
    fun release(lease: Lease?): Boolean {
        if (lease == null) return false
        while (true) {
            val current = holder.get() ?: return false
            if (current.epoch != lease.epoch) return false
            if (holder.compareAndSet(current, null)) return true
        }
    }

    /**
     * 是不是有人在跑。
     *
     * 租约过期 = 持有者已经卡死（多半被冻结），**不算**有人在跑——
     * 否则看门狗会因为一把死锁而永远不补签。
     */
    fun isBusy(): Boolean {
        val current = holder.get() ?: return false
        return current.leaseUntil > clock()
    }

    /** 这个账号是否正在跑。 */
    fun isBusy(ref: AccountRef): Boolean {
        val current = holder.get() ?: return false
        return current.ref == ref && current.leaseUntil > clock()
    }

    /** 当前持有者的租约还剩多少毫秒；没人持有时返回 0。 */
    fun leaseRemainingMs(): Long {
        val current = holder.get() ?: return 0L
        return (current.leaseUntil - clock()).coerceAtLeast(0L)
    }

    /** 有没有人持有锁（不管租约有没有过期）。 */
    fun hasHolder(): Boolean = holder.get() != null

    /** 等待中的账号数。 */
    fun waitingCount(): Int = synchronized(queueLock) { waiting.size }

    /**
     * 把账号排进等待队列。已经在队里就不重复排。
     *
     * @param force 这次是不是手动执行；排队后要保留这个语义。
     * @return true 表示新排进去的，false 表示队列里已经有了。
     */
    fun enqueue(ref: AccountRef): Boolean = enqueue(ref, force = false)

    fun enqueue(ref: AccountRef, force: Boolean): Boolean = synchronized(queueLock) {
        val index = waiting.indexOfFirst { it.ref == ref }
        if (index >= 0) {
            // 已在队里：后一次是手动执行（force）时把标记升上去，否则会被当成自动执行
            // 走失败重试预算，和「手动执行失败不再自动重试」的约定相悖。
            if (force && !waiting[index].force) waiting[index] = QueuedRun(ref, true)
            return false
        }
        waiting.addLast(QueuedRun(ref, force))
        true
    }

    /** 把某个账号从等待队列里拿走（直接启动它时），返回是否确实在队里。 */
    fun remove(ref: AccountRef): Boolean = synchronized(queueLock) {
        val index = waiting.indexOfFirst { it.ref == ref }
        if (index < 0) {
            false
        } else {
            waiting.removeAt(index)
            true
        }
    }

    /**
     * 取出队首等待的账号。
     *
     * 调用方负责起服务——队列只管顺序，不碰 Android 的东西。
     */
    fun pollNext(): AccountRef? = pollNextRequest()?.ref

    /** 取出队首，并保留「手动执行」的标记。 */
    fun pollNextRequest(): QueuedRun? = synchronized(queueLock) {
        if (waiting.isEmpty()) null else waiting.removeFirst()
    }

    /** 清空等待队列。账号被删或被暂停时用得上。 */
    fun clearQueue() {
        synchronized(queueLock) { waiting.clear() }
    }

    /** 强制清空（不含令牌校验）。单测与进程退出时用。 */
    fun release() {
        holder.set(null)
    }

    /** 单测用：换掉时钟，并把锁清干净。 */
    internal fun useClock(now: () -> Long) {
        clock = now
        release()
        clearQueue()
    }
}
