package com.heybox.checkin.work

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.SessionStore
import java.util.Calendar

/**
 * 值守看门狗：精确闹钟是主路径，但 force-stop、系统清理、部分 ROM 的后台管理会把
 * AlarmManager 里的闹钟直接扔掉，表现就是「整天没有记录」——而且要等用户下次打开 App
 * 才会被发现。这里补三层兜底：
 *
 * 1. 截止闹钟（[Scheduler.armDeadline]）：窗口结束后 10 分钟响一次，当天确实没跑就立刻补。
 *    它由精确闹钟广播触发，可以合法拉起前台服务（Android 12+ 的后台启动豁免）。
 * 2. 周期任务（[WatchdogJobService]，4 小时、可跨重启）：只负责把丢失的闹钟重新排上，
 *    不直接起服务——JobService 在后台没有拉起前台服务的豁免。
 * 3. 当晚补签：常规重试都用完、窗口也过了，但失败原因是网络/服务端/核对，且现在有网，
 *    再给一次机会。一天一次，避免把失败打成高频请求。
 *
 * 所有账号共用一个周期 Job，内部逐账号判断；一个账号在跑不影响另一个账号的补签判断
 * （服务会把自己的那次推迟，不会静默丢掉）。
 */
object Watchdog {

    internal const val JOB_ID = 7
    private const val INTERVAL_MS = 4 * 3600_000L
    private const val DAY_MS = 86_400_000L

    /** 常规重试排着时，截止检查往后挪到重试之后多久再看：够一次完整执行跑完。 */
    private const val RETRY_SETTLE_MS = 7 * 60_000L

    /**
     * 一次执行对应的执行窗口。`endHour = 24` 时窗口跨到次日 0 点，
     * 凌晨的迟到容差仍属于昨天那一轮，不能按「今天」的窗口算。
     */
    private data class WindowBounds(val start: Long, val end: Long, val anchor: Long)

    private fun windowBounds(now: Long, startHour: Int, endHour: Int): WindowBounds {
        val start = startHour.coerceIn(0, 23)
        val end = endHour.coerceIn(start + 1, 24)
        val todayStart = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, start)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        if (end == 24 && now < todayStart) {
            return WindowBounds(
                start = todayStart - DAY_MS,
                end = todayStart,
                anchor = todayStart - 1,
            )
        }
        return WindowBounds(
            start = todayStart,
            end = todayStart + (end - start) * 3600_000L,
            anchor = now,
        )
    }

    /**
     * 值得在当晚再试一次的失败：登录、验证码、限流再试也没用。
     *
     * [FailureKind.STALLED] 在列：被系统挂起导致超时不是账号的问题，
     * 换个时间再跑通常就能成，值得再给一次机会。
     */
    private val LATE_RETRY_KINDS = setOf(
        FailureKind.NETWORK,
        FailureKind.SERVER,
        FailureKind.VERIFY,
        FailureKind.STALLED,
    )

    fun schedule(context: Context) {
        // 同一个 JOB_ID 再 schedule 会替换旧任务，4 小时周期从「现在」重新计时。
        // 排闹钟和每次 resume 都会走到这里，用户常开 App 的话兜底任务就永远不会到点。
        if (runCatching { jobs(context).getPendingJob(JOB_ID) }.getOrNull() != null) return
        val info = JobInfo.Builder(JOB_ID, ComponentName(context, WatchdogJobService::class.java))
            .setPeriodic(INTERVAL_MS)
            .setPersisted(true)
            // 这个 Job 只做「把丢掉的闹钟重排上」和「当晚补签」，两件事都需要网络才成立：
            // 补签要发请求，重排也只是为了之后能跑。交给系统在无网时跳过，
            // 比醒过来、判一次 hasNetwork() 发现没网、再睡回去更省电。
            // Android 16 起 FGS 里起的 job 也要守运行配额，少醒一次就少一次消耗。
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .build()
        runCatching { jobs(context).schedule(info) }
    }

    fun cancel(context: Context) {
        runCatching { jobs(context).cancel(JOB_ID) }
    }

    /**
     * 该不该补签。它同时被截止闹钟和周期任务调用，所以只做判断、不产生副作用。
     *
     * 已经失败过的今天不再补：失败会写一条记录，剩下的交给服务自己的重试预算，
     * 否则看门狗每 4 小时重试一次，等于把「失败」打成高频请求。当晚补签走 [shouldLateRetry]。
     */
    fun shouldCatchUp(
        now: Long,
        nextTrigger: Long,
        ranToday: Boolean,
        hasRecordToday: Boolean,
        windowStartHour: Int,
        lateDeadline: Long = Long.MAX_VALUE,
        /** 窗口起点；跨午夜窗口在次日凌晨检查时传昨天窗口的起点，默认按 [now] 当天算。 */
        windowStartAt: Long? = null,
        /** 窗口终点；传了就用它判断「还有闹钟没到点」，跨午夜时排到下一轮的不算。 */
        windowEndAt: Long? = null,
    ): Boolean {
        if (ranToday || hasRecordToday) return false
        // 超过窗口结束 +2 小时的迟到容差就不再自动补：那个时间点应该由
        // 未执行提醒告诉用户，而不是在深夜突然跑一遍。
        if (now > lateDeadline) return false
        val start = windowStartAt ?: Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, windowStartHour.coerceIn(0, 23))
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        // 还没到窗口，不打扰用户设定的时段
        if (now < start) return false
        // 这轮窗口里还有闹钟没到点：别抢在随机时刻之前执行，否则随机窗口就白设了。
        // 跨午夜的窗口要拿本轮窗口的终点比；按「同一天」比会把下一轮 22:00 当成本轮未到点。
        val pending = if (windowEndAt != null) {
            nextTrigger > now && nextTrigger < windowEndAt
        } else {
            nextTrigger > now && Scheduler.isSameLocalDay(nextTrigger, now)
        }
        if (pending) return false
        return true
    }

    /**
     * 当晚补签的判定：今天失败过、失败类型值得再试、窗口已结束、现在有网，
     * 且没有一次常规重试正排着。只做判断，预算由调用方扣。
     *
     * @param pendingRetry 今天还有重试闹钟没到点。此时必须等它先跑：否则截止检查会在
     * 同一晚叠出第二次请求，正是常规重试预算想避免的事。
     * @param lateDeadline 允许补签的最晚时刻（窗口结束 + 迟到容差）。超过它就留到明天，
     * 不能让账号在深夜才跑完——用户设的执行时段必须真的算数。
     */
    fun shouldLateRetry(
        now: Long,
        record: RunRecord?,
        windowEnd: Long,
        hasNetwork: Boolean,
        pendingRetry: Boolean = false,
        lateDeadline: Long = Long.MAX_VALUE,
        /** 判断「这条记录属于今天」用的执行日锚点；跨午夜窗口在次日凌晨检查时传昨天。 */
        anchor: Long = now,
    ): Boolean {
        if (record == null || record.signed || !record.executed) return false
        if (!Scheduler.isSameLocalDay(record.at, anchor)) return false
        if (now < windowEnd) return false
        if (now > lateDeadline) return false
        if (!hasNetwork) return false
        if (pendingRetry) return false
        return FailureKind.from(record.errorKind) in LATE_RETRY_KINDS
    }

    /** 截止闹钟用：能补就当场拉起该账号的服务。 */
    fun catchUp(
        context: Context,
        ref: AccountRef = Scheduler.currentRef(context),
        now: Long = System.currentTimeMillis(),
    ): Boolean = when (decide(context, ref, now)) {
        Decision.CATCH_UP -> {
            AccountRegistry.setNextKind(context, ref, com.heybox.checkin.data.NextKind.CATCHUP)
            start(context, ref)
        }
        // 预算先扣再起服务：起服务失败也不该在下一个 4 小时窗口再打一次
        Decision.LATE_RETRY -> if (takeLateRetry(context, ref)) {
            AccountRegistry.setNextKind(context, ref, com.heybox.checkin.data.NextKind.CATCHUP)
            start(context, ref)
        } else false
        Decision.NONE -> false
    }

    /**
     * 周期任务用：不直接起服务，把下一次排到 1 分钟后，由闹钟去拉起。
     */
    fun repairAlarm(context: Context, now: Long = System.currentTimeMillis()) {
        SessionStore(context).setWatchdogLastAt(now)
        AccountRegistry.all(context).forEach { entry ->
            val ref = entry.ref
            when (decide(context, ref, now)) {
                Decision.CATCH_UP -> Scheduler.scheduleNext(context, ref, now = now)
                Decision.LATE_RETRY -> {
                    if (!takeLateRetry(context, ref)) return@forEach
                    // rearm 会把截止闹钟与看门狗一起补挂，幂等。
                    // rearm 失败时它已经把 nextKind 清成 NONE，不能再写回 CATCHUP。
                    val ok = Scheduler.rearm(context, now + 60_000L, ref)
                    if (ok) {
                        // 这次是当晚补签，界面上要能看出来不是正常窗口
                        AccountRegistry.setNextKind(context, ref, com.heybox.checkin.data.NextKind.CATCHUP)
                    }
                }
                Decision.NONE -> Unit
            }
        }
        // 汇总推送的兜底闹钟也可能被清掉：过了点还没发出去的，改排到一分钟后由闹钟拉起。
        // 跨天的残留（昨天的结果还没推出去）不等今天的兜底时刻，立刻补排。
        val store = SessionStore(context)
        if (store.pushDigest() && store.pushInbox().isNotEmpty()) {
            val today = AccountRegistry.todayKey(now)
            val hasOldDay = store.pushInbox().any { it.runDay != today }
            if (hasOldDay || now >= Scheduler.digestDeadline(context, now)) {
                Scheduler.armDigest(context, now + 60_000L)
            }
        }
        // 审计闹钟丢了也要补挂；计划时刻已过的由 MissedRun.checkDue 在 JobService 里补做。
        Scheduler.armNightAudit(context, now)
    }

    /**
     * 截止检查当时还有常规重试排着 / 正有账号在跑，所以没动手：在重试之后重挂一次检查。
     *
     * 截止闹钟是一次性的；不重挂的话，失败发生在窗口末尾时当晚补签就再也轮不到。
     * 只检查条件和排闹钟，不扣预算；超过迟到上界/已经是新一轮窗口时返回 false。
     */
    fun rearmAfterPendingRetry(
        context: Context,
        ref: AccountRef,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        val store = SessionStore(context)
        if (!store.scheduledEnabled() || !AccountRegistry.hasCredentials(context, ref)) return false
        if (AccountRegistry.paused(context, ref) || AccountRegistry.expired(context, ref)) return false
        val bounds = windowBounds(now, store.windowStart(), store.windowEnd())
        val lateDeadline = bounds.end + Scheduler.LATE_GRACE_MS
        val next = AccountRegistry.nextTrigger(context, ref)
        val checkAt = when {
            next > now && next <= lateDeadline -> minOf(next + RETRY_SETTLE_MS, lateDeadline)
            // 重试正在跑（或别的账号占着锁）：过两分钟再看一眼
            RunLock.isBusy() && now < lateDeadline -> minOf(now + 2 * 60_000L, lateDeadline)
            else -> return false
        }
        if (checkAt <= now) return false
        return Scheduler.armLateCheck(context, checkAt, ref)
    }

    /** 看门狗该做什么：正常补签 / 当晚补签 / 什么都不做。 */
    internal enum class Decision { NONE, CATCH_UP, LATE_RETRY }

    /**
     * 判定看门狗要不要动手，纯函数方便单测。
     *
     * 有任何账号正在执行时一律不动手：补签起的服务会被执行锁挡下来，
     * 白白消耗一次排队机会，还可能把「正在跑」这个账号的阶段提示刷掉。
     * 下个周期或截止闹钟会重新判定，漏掉一次不影响。
     */
    internal fun decide(
        anyBusy: Boolean,
        shouldRun: Boolean,
        shouldLateRetry: Boolean,
    ): Decision = when {
        anyBusy -> Decision.NONE
        shouldRun -> Decision.CATCH_UP
        shouldLateRetry -> Decision.LATE_RETRY
        else -> Decision.NONE
    }

    private fun decide(context: Context, ref: AccountRef, now: Long): Decision {
        // 有账号正在跑（包括这个账号自己）：跑完会自己排下一次，
        // 此刻再补只会白扣预算。别的账号在跑时同样要等。
        //
        // [RunLock.isBusy] 已经把「租约过期」算作不忙——持有者多半被系统冻结了，
        // 等它自己释放要等到天亮。这时必须让看门狗动手，不然所有账号一起卡死。
        val busy = RunLock.isBusy()
        if (!busy && RunLock.leaseRemainingMs() == 0L && RunLock.hasHolder()) {
            // 锁还在，但租约已经过期：持有者卡死了。
            AppLog.warn(context, "watchdog", "执行锁已过期（持有者可能已被系统挂起），不再阻塞补签")
        }
        val decision = decide(
            anyBusy = busy,
            shouldRun = shouldRun(context, ref, now),
            shouldLateRetry = shouldLateRetry(context, ref, now),
        )
        return decision
    }

    private fun start(context: Context, ref: AccountRef): Boolean = runCatching {
        CheckInService.start(context, ref)
        true
    }.getOrElse {
        val label = AccountRegistry.all(context).firstOrNull { it.ref == ref }?.label
        Notifications.result(
            context,
            ref = ref,
            accountLabel = label,
            success = false,
            text = "系统拒绝后台启动，补签没跑成；打开 App 手动执行一次",
        )
        false
    }

    private fun shouldRun(context: Context, ref: AccountRef, now: Long): Boolean {
        val store = SessionStore(context)
        if (!store.scheduledEnabled() || !AccountRegistry.hasCredentials(context, ref)) return false
        // 账号被暂停：不补签，避免「暂停了还在后台跑」
        if (AccountRegistry.paused(context, ref)) return false
        // 登录过期时补签也是空跑：等用户重新登录（首页会重排）
        if (AccountRegistry.expired(context, ref)) return false
        val startHour = store.windowStart()
        val bounds = windowBounds(now, startHour, store.windowEnd())
        val anchorDay = AccountRegistry.todayKey(bounds.anchor)
        val record = AccountRegistry.todayRecord(context, ref, bounds.anchor)
        return shouldCatchUp(
            now = now,
            nextTrigger = AccountRegistry.nextTrigger(context, ref),
            ranToday = AccountRegistry.ranToday(context, ref, anchorDay),
            hasRecordToday = record != null,
            windowStartHour = startHour,
            lateDeadline = bounds.end + Scheduler.LATE_GRACE_MS,
            windowStartAt = bounds.start,
            windowEndAt = bounds.end,
        )
    }

    private fun shouldLateRetry(context: Context, ref: AccountRef, now: Long): Boolean {
        val store = SessionStore(context)
        if (!store.scheduledEnabled() || !AccountRegistry.hasCredentials(context, ref)) return false
        if (AccountRegistry.paused(context, ref)) return false
        if (AccountRegistry.expired(context, ref)) return false
        val bounds = windowBounds(now, store.windowStart(), store.windowEnd())
        val record = AccountRegistry.history(context, ref).firstOrNull {
            Scheduler.isSameLocalDay(it.at, bounds.anchor)
        }
        val lateDeadline = bounds.end + Scheduler.LATE_GRACE_MS
        val next = AccountRegistry.nextTrigger(context, ref)
        return shouldLateRetry(
            now = now,
            record = record,
            windowEnd = bounds.end,
            hasNetwork = hasNetwork(context),
            // 重试还在迟到容差内也算「排着」；排到下一轮窗口的闹钟不算
            pendingRetry = next > now && next <= lateDeadline,
            lateDeadline = lateDeadline,
            anchor = bounds.anchor,
        )
    }

    /** 当晚补签的预算，一天一次；小黑盒用自己的那份，新平台用 PlatformStore 的。 */
    private fun takeLateRetry(context: Context, ref: AccountRef): Boolean {
        if (ref.platform == Platform.HEYBOX) return SessionStore(context, ref.slot).takeLateRetry()
        val store = com.heybox.checkin.data.PlatformStore(context)
        val day = AccountRegistry.todayKey()
        val used = store.lateRetryCount(ref, day)
        if (used >= 1) return false
        store.setLateRetryCount(ref, day, used + 1)
        return true
    }

    private fun hasNetwork(context: Context): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun jobs(context: Context) =
        context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
}
