package com.heybox.checkin.work

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.SessionStore
import java.util.Calendar
import kotlin.math.pow
import kotlin.random.Random

/**
 * 每天在随机时间窗口内挑一个时刻执行，避免「每天同一分钟」这种一眼能看出来的机器特征。
 * 默认窗口 08:00–20:00，可在 SessionStore 里改。每次跑完立刻按新随机时刻排下一次。
 *
 * 每个账号一套主闹钟 + 截止闹钟；PendingIntent 的相等性不看 extras，
 * 所以 requestCode 必须按账号区分，否则第二个账号会把第一个的闹钟覆盖掉。
 *
 * 账号身份是「平台 + 槽位」：小黑盒两个槽位照旧，B 站、贴吧各两个。
 * requestCode 用 [AccountRef.lockCode]（小黑盒 0/1、B 站 10/11、贴吧 20/21），互不覆盖。
 */
object Scheduler {

    const val ACTION_RUN = "com.heybox.checkin.RUN_DAILY"
    const val ACTION_DEADLINE = "com.heybox.checkin.DEADLINE_CHECK"
    const val EXTRA_SLOT = "slot"
    /** 新版闹钟带的是「平台:槽位」；旧闹钟只有 slot，落到小黑盒槽位 0。 */
    const val EXTRA_ACCOUNT = "account"

    /** 汇总推送的兜底时刻到了：把攒着的结果发出去。 */
    const val ACTION_DIGEST = "com.heybox.checkin.DIGEST_PUSH"

    /** 当晚未执行审计：执行时段结束一段时间后，检查今天到底有没有跑过。 */
    const val ACTION_NIGHT_AUDIT = "com.heybox.checkin.NIGHT_AUDIT"
    /** 审计通知携带的执行归属日（yyyyMMdd），跨午夜时不能按触发时刻的「今天」算。 */
    const val EXTRA_NIGHT_AUDIT_DAY = "night_audit_day"

    // 闹钟的 requestCode 统一在 [RequestCodes] 里分段，避免各处随手写数字撞上。

    /** 审计比迟到容差再晚 10 分钟：避开 22:00 的汇总兜底与当晚补签的收尾。 */
    private const val NIGHT_AUDIT_BUFFER_MS = 10 * 60_000L
    private const val DAY_MS = 24L * 3600 * 1000

    /** 窗口结束后再等 10 分钟：给当天最后一个随机点留出执行时间，再判定为漏签。 */
    private const val DEADLINE_GRACE_MS = 10 * 60_000L

    /**
     * 迟到容差：窗口结束后还允许补签多久。
     *
     * 失败重试间隔 10–25 分钟、预算两次，最坏能拖到窗口结束后一小时；
     * 再加上看门狗的补签判定没有上界，账号会被推到深夜才跑完——
     * 用户设的「08:00–20:00 执行时段」就形同虚设。两小时足够覆盖
     * 网络恢复、重试预算耗尽这些常见情况，又不会在半夜跑。
     */
    const val LATE_GRACE_MS = 2 * 3600_000L

    /**
     * 关键规则：只在「今天窗口里还没过去的剩余时间」里随机，绝不因为随机点比当前时间早
     * 就把任务推到明天（那会静默漏掉今天）。今天窗口已过才落到明天。
     */
    fun nextTriggerMillis(
        now: Long = System.currentTimeMillis(),
        startHour: Int = SessionStore.DEFAULT_START_HOUR,
        endHour: Int = SessionStore.DEFAULT_END_HOUR,
        random: Random = Random.Default,
        bias: String = SessionStore.WINDOW_BIAS_UNIFORM,
    ): Long {
        val start = startHour.coerceIn(0, 23)
        val end = endHour.coerceIn(start + 1, 24)
        val windowMs = (end - start) * 3600_000L

        val dayStart = windowStartToday(now, start)
        val dayEnd = dayStart + windowMs
        val from = maxOf(now + 1000L, dayStart)

        if (from >= dayEnd) {
            // 今天窗口已经过完 → 在明天窗口里随机
            return dayStart + DAY_MS + skewed(windowMs, random, bias)
        }
        return from + skewed(dayEnd - from, random, bias)
    }

    /**
     * 窗口内抽一次签。uniform 全窗均匀；early 用 U² 偏态：密度从窗口开头递减，
     * 约七成落在前半段、均值在三分之一处——比截成「前三分之一均匀」自然，
     * 也不会像固定时刻那样一眼能看出来。
     */
    private fun skewed(spanMs: Long, random: Random, bias: String): Long =
        if (bias == SessionStore.WINDOW_BIAS_EARLY) {
            (spanMs * random.nextDouble().pow(2)).toLong()
        } else {
            random.nextLong(0, spanMs)
        }

    /** 今天窗口的结束时刻，用于把下一次强制排到明天。 */
    fun todayWindowEnd(
        now: Long = System.currentTimeMillis(),
        startHour: Int = SessionStore.DEFAULT_START_HOUR,
        endHour: Int = SessionStore.DEFAULT_END_HOUR,
    ): Long {
        val start = startHour.coerceIn(0, 23)
        val end = endHour.coerceIn(start + 1, 24)
        return windowStartToday(now, start) + (end - start) * 3600_000L
    }

    /**
     * 读取窗口，随机算下一次，落闹钟并记住时间用于界面展示。
     *
     * @param ref 账号；每个账号各自随机、各自记 next_trigger。
     * @param skipToday 今天已经跑过（成功/无需再跑），必须排到明天，不能在今天再排一次。
     * @param catchUp 今天没跑且窗口已过时，是否立刻补一次。失败重试时要关掉，否则会每几分钟循环重试。
     */
    fun scheduleNext(
        context: Context,
        ref: AccountRef = currentRef(context),
        skipToday: Boolean = false,
        catchUp: Boolean = true,
        now: Long = System.currentTimeMillis(),
    ): Long {
        val start = SessionStore(context).windowStart()
        val end = SessionStore(context).windowEnd()
        val bias = SessionStore(context).windowBias()

        // 账号被暂停：取消它的闹钟，不再排下一次。其它账号的排程不受影响。
        if (com.heybox.checkin.data.AccountRegistry.paused(context, ref)) {
            cancel(context, ref)
            // 清掉旧的 next_trigger：暂停期间界面别再显示一个不会执行的「下次」
            com.heybox.checkin.data.AccountRegistry.setNextTrigger(context, ref, 0L)
            com.heybox.checkin.data.AccountRegistry.setNextKind(
                context,
                ref,
                com.heybox.checkin.data.NextKind.NONE,
            )
            AppLog.info(context, "schedule", "账号=${ref.id} 已暂停，不排程")
            return 0L
        }

        var at = nextTriggerMillis(now, start, end, bias = bias)
        val sameDay = isSameLocalDay(at, now)
        // 窗口已过、今天还没跑时排的那次是补签，不是正常窗口里的随机点：
        // 界面上要能看出来这是补救，不是按计划跑。
        var kind = com.heybox.checkin.data.NextKind.MAIN
        if (skipToday || com.heybox.checkin.data.AccountRegistry.ranToday(context, ref)) {
            if (sameDay) at = nextTriggerMillis(todayWindowEnd(now, start, end), start, end, bias = bias)
        } else if (!sameDay && catchUp) {
            // 今天还没跑，但窗口已经过完：迟到容差内补一次，1–3 分钟后执行；
            // 超过 2 小时就不再自动跑，避免 23 点打开 App 还突然签到——
            // 那个时刻应该交给「未执行提醒」和用户手动执行。
            if (now <= lateDeadlineMillis(now, start, end)) {
                at = now + 60_000L + Random.nextLong(0, 120_000L)
                kind = com.heybox.checkin.data.NextKind.CATCHUP
            } else {
                at = nextTriggerMillis(now, start, end, bias = bias)
            }
        }

        // 闹钟排不上（极少数 ROM 同时拒绝精确与兜底闹钟）时不要谎报「已排定」。
        val ok = scheduleWithKind(context, at, ref, kind)
        armDeadline(context, ref)
        Watchdog.schedule(context)
        AppLog.info(
            context,
            "schedule",
            "账号=${ref.id} 下次=${if (ok) at else 0} 跳过今天=$skipToday 窗口=$start-$end",
        )
        return if (ok) at else 0L
    }

    /**
     * 落一个闹钟，并记下它是哪种排班。
     *
     * 界面靠这个区分「窗口里的随机点」「失败重试」「补签」；只存时间戳的话
     * 用户看到的是一个未来时间，却不知道它到底会不会真的跑。
     */
    fun scheduleWithKind(
        context: Context,
        atMillis: Long,
        ref: AccountRef,
        kind: String,
    ): Boolean {
        val ok = schedule(context, atMillis, ref)
        com.heybox.checkin.data.AccountRegistry.setNextTrigger(context, ref, if (ok) atMillis else 0L)
        com.heybox.checkin.data.AccountRegistry.setNextKind(
            context,
            ref,
            if (ok) kind else com.heybox.checkin.data.NextKind.NONE,
        )
        return ok
    }

    /**
     * 窗口结束后 10 分钟的截止检查。每天按闹钟主路径跑完会重排，这里也一起重排；
     * 真正的判定在 [Watchdog.catchUp]，已经跑过就什么都不做。
     */
    fun armDeadline(
        context: Context,
        ref: AccountRef = currentRef(context),
        now: Long = System.currentTimeMillis(),
    ): Long {
        val store = SessionStore(context)
        val at = deadlineMillis(now, store.windowStart(), store.windowEnd())
        // 截止闹钟每次重挂都顺手重挂全局审计：所有排程路径都会走到这里，
        // 不用再去每个调用点补一遍。
        armNightAudit(context, now)
        return if (scheduleAt(context, at, deadlinePendingIntent(context, ref))) at else 0L
    }

    /** 在指定时刻重挂截止检查（截止检查撞上常规重试/正在执行时往后挪）。 */
    fun armLateCheck(context: Context, atMillis: Long, ref: AccountRef): Boolean =
        scheduleAt(context, atMillis, deadlinePendingIntent(context, ref))

    /** 截止检查的时刻：今天的窗口结束 + 宽限；已经过点就顺延到明天。 */
    internal fun deadlineMillis(
        now: Long,
        startHour: Int,
        endHour: Int,
        graceMs: Long = DEADLINE_GRACE_MS,
    ): Long {
        var at = todayWindowEnd(now, startHour, endHour) + graceMs
        if (at <= now) at += DAY_MS
        return at
    }

    /**
     * 允许补签的最晚时刻：今天的窗口结束 + 迟到容差。
     *
     * 与 [deadlineMillis] 分工不同：那个是「窗口内的最后一次补签检查点」，
     * 这个是「再晚就不补了」的上界——超过它账号就留到明天，不再在深夜跑。
     */
    internal fun lateDeadlineMillis(
        now: Long,
        startHour: Int,
        endHour: Int,
        graceMs: Long = LATE_GRACE_MS,
    ): Long = todayWindowEnd(now, startHour, endHour) + graceMs

    /**
     * 汇总推送最晚什么时候发：今天的窗口结束 + 迟到容差，和补签的上界是同一个时刻。
     *
     * 到这儿还没跑完的账号不再等——再等就拖到深夜了——汇总里给它们各标一句「今天还没执行」。
     */
    fun digestDeadline(context: Context, now: Long = System.currentTimeMillis()): Long {
        val store = SessionStore(context)
        return lateDeadlineMillis(now, store.windowStart(), store.windowEnd())
    }

    /** 把汇总推送的兜底闹钟落到某个时刻；排不上返回 false。 */
    fun armDigest(context: Context, atMillis: Long): Boolean =
        scheduleAt(context, atMillis, digestPendingIntent(context))

    fun cancelDigest(context: Context) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pending = PendingIntent.getBroadcast(
            context,
            RequestCodes.DIGEST,
            Intent(context, CheckInReceiver::class.java).setAction(ACTION_DIGEST),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (pending != null) {
            manager.cancel(pending)
            pending.cancel()
        }
    }

    /**
     * 当晚未执行审计的计划：触发时刻 + 它对应的执行归属日。
     *
     * `endHour = 24` 时窗口跨到次日 0 点，凌晨的一小段仍属于昨天的执行日；
     * 不能直接用触发时刻的「今天」去查记录，否则会把昨晚误判成今晚没跑。
     */
    internal data class NightAuditPlan(val at: Long, val day: Int)

    internal fun nightAuditPlan(
        now: Long,
        startHour: Int,
        endHour: Int,
        graceMs: Long = LATE_GRACE_MS + NIGHT_AUDIT_BUFFER_MS,
    ): NightAuditPlan {
        val start = startHour.coerceIn(0, 23)
        val end = endHour.coerceIn(start + 1, 24)
        val todayStart = windowStartToday(now, start)
        // endHour=24：凌晨还没到今天的窗口时，上一轮（昨天）的审计可能还没到点。
        // 只有「上一轮审计还没发生」才归到昨天；已经过了就排今天这一轮，不能直接 +24h。
        if (end == 24 && now < todayStart) {
            val previousDay = now - DAY_MS
            val previousAt = todayWindowEnd(previousDay, start, end) + graceMs
            if (now < previousAt) return NightAuditPlan(previousAt, dayKeyOf(previousDay))
        }
        var at = todayWindowEnd(now, start, end) + graceMs
        var day = dayKeyOf(now)
        if (at <= now) {
            at += DAY_MS
            day = dayKeyOf(at)
        }
        return NightAuditPlan(at, day)
    }

    /** 把当晚审计闹钟落到下一天；计划也写进 prefs，看门狗 Job 丢了闹钟时可以补做。 */
    fun armNightAudit(context: Context, now: Long = System.currentTimeMillis()): Long {
        val store = SessionStore(context)
        if (!store.scheduledEnabled()) {
            cancelNightAudit(context)
            return 0L
        }
        val plan = nightAuditPlan(now, store.windowStart(), store.windowEnd())
        val storedDay = store.nightAuditPlanDay()
        val storedAt = store.nightAuditPlanAt()
        // 更早一晚的审计还没完成（触发时正忙、或闹钟被 ROM 清掉）：
        // 不能直接覆盖成下一天的计划，否则「今天完全没跑」的提醒会永久丢失。
        if (storedDay in 1 until plan.day && !store.nightAuditDone(storedDay)) {
            // 正在执行：收尾时会补做，先别挂每分钟一次的审计闹钟
            if (RunLock.isBusy()) return 0L
            val at = maxOf(storedAt, now + 60_000L)
            store.setNightAuditPlan(at, storedDay)
            val ok = scheduleAt(context, at, nightAuditPendingIntent(context, storedDay))
            return if (ok) at else 0L
        }
        store.setNightAuditPlan(plan.at, plan.day)
        val ok = scheduleAt(context, plan.at, nightAuditPendingIntent(context, plan.day))
        return if (ok) plan.at else 0L
    }

    fun cancelNightAudit(context: Context) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pending = PendingIntent.getBroadcast(
            context,
            RequestCodes.NIGHT_AUDIT,
            Intent(context, CheckInReceiver::class.java).setAction(ACTION_NIGHT_AUDIT),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (pending != null) {
            manager.cancel(pending)
            pending.cancel()
        }
        SessionStore(context).clearNightAuditPlan()
    }

    private fun dayKeyOf(millis: Long): Int {
        val calendar = Calendar.getInstance().apply { timeInMillis = millis }
        return calendar.get(Calendar.YEAR) * 10000 +
            (calendar.get(Calendar.MONTH) + 1) * 100 +
            calendar.get(Calendar.DAY_OF_MONTH)
    }

    fun schedule(
        context: Context,
        atMillis: Long,
        ref: AccountRef = currentRef(context),
    ): Boolean = scheduleAt(context, atMillis, pendingIntent(context, ref))

    private fun scheduleAt(context: Context, atMillis: Long, pending: PendingIntent): Boolean {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        if (!exact) {
            // inexact 广播没有前台服务豁免（Android 12+），定时触发必然起不来服务，
            // 然后按预算重排再一次失败——纯烧预算。宁可不排：界面显示「未排定」、
            // 自检里精确闹钟一项可见，权限给回后首页 resume 会重排。
            return false
        }
        return runCatching {
            manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending)
        }.isSuccess
    }

    /**
     * 按 prefs 里已存的时刻重新落一次闹钟。
     *
     * force-stop、系统清理、部分 ROM 的后台管理会直接取消 AlarmManager 里的闹钟，
     * 但 `next_trigger` 仍然留在未来。冷启动时如果只信这个值，就会出现「界面显示已排定、
     * 实际没有闹钟」。这里用同一个时刻重新落一次，不重新随机，幂等。
     */
    fun rearm(
        context: Context,
        atMillis: Long,
        ref: AccountRef = currentRef(context),
    ): Boolean {
        val ok = schedule(context, atMillis, ref)
        com.heybox.checkin.data.AccountRegistry.setNextTrigger(context, ref, if (ok) atMillis else 0L)
        // 种类不变：rearm 只是把同一个闹钟重新落一次，不是换了一种排班。
        // 闹钟排不上时把种类清掉，界面才不会说「失败重试」却其实没排上。
        if (!ok) {
            com.heybox.checkin.data.AccountRegistry.setNextKind(
                context,
                ref,
                com.heybox.checkin.data.NextKind.NONE,
            )
        }
        armDeadline(context, ref)
        Watchdog.schedule(context)
        return ok
    }

    /**
     * 清掉旧版（≤v1.15）留下的闹钟。
     *
     * 旧版主闹钟是 1001 + slot*10、截止是 1002 + slot*10；新版的 requestCode 和它们有重叠，
     * 升级后旧闹钟可能按错误的账号触发，截止闹钟新版也不会再碰。只清一次。
     */
    fun cancelLegacy(context: Context) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        listOf(1001, 1011, 1002, 1012).forEach { code ->
            listOf(ACTION_RUN, ACTION_DEADLINE).forEach { action ->
                val intent = Intent(context, CheckInReceiver::class.java).setAction(action)
                val pi = PendingIntent.getBroadcast(
                    context,
                    code,
                    intent,
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
                )
                if (pi != null) {
                    manager.cancel(pi)
                    pi.cancel()
                }
            }
        }
    }

    /** 只取消这个账号的闹钟；其它账号的排程不动。 */
    fun cancel(
        context: Context,
        ref: AccountRef = currentRef(context),
    ) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        manager.cancel(pendingIntent(context, ref))
        manager.cancel(deadlinePendingIntent(context, ref))
        com.heybox.checkin.data.AccountRegistry.setNextTrigger(context, ref, 0L)
        com.heybox.checkin.data.AccountRegistry.setNextKind(
            context,
            ref,
            com.heybox.checkin.data.NextKind.NONE,
        )
    }

    /**
     * 只取消这个账号的主闹钟，保留 next_trigger 与种类。
     *
     * 排队交接时要用：队首账号马上要跑，它那个「过一会儿再问一次锁空没空」
     * 的短闹钟还挂着，不清会再触发一次，白跑一遍。
     */
    fun cancelRunAlarm(
        context: Context,
        ref: AccountRef = currentRef(context),
    ) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        manager.cancel(pendingIntent(context, ref))
    }

    /** 关闭自动签到或清除全部账号时，把所有账号的闹钟都取消。 */
    fun cancelAll(context: Context) {
        com.heybox.checkin.data.AccountRegistry.all(context).forEach { cancel(context, it.ref) }
        // 旧版升级上来的槽位 0 即使还没登记进 accounts，也把裸 requestCode 清掉
        cancel(context, AccountRef.heybox(0))
        Watchdog.cancel(context)
        cancelNightAudit(context)
    }

    fun isSameLocalDay(a: Long, b: Long): Boolean {
        val ca = Calendar.getInstance().apply { timeInMillis = a }
        val cb = Calendar.getInstance().apply { timeInMillis = b }
        return ca.get(Calendar.YEAR) == cb.get(Calendar.YEAR) &&
            ca.get(Calendar.DAY_OF_YEAR) == cb.get(Calendar.DAY_OF_YEAR)
    }

    /** 当前选中的账号；没有就退回小黑盒槽位 0。 */
    fun currentRef(context: Context): AccountRef =
        com.heybox.checkin.data.AccountRegistry.all(context).firstOrNull()?.ref
            ?: AccountRef.heybox(SessionStore(context).currentSlot())

    private fun windowStartToday(now: Long, startHour: Int): Long =
        Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, startHour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun pendingIntent(context: Context, ref: AccountRef): PendingIntent = PendingIntent.getBroadcast(
        context,
        RequestCodes.SCHEDULE_RUN + ref.lockCode,
        Intent(context, CheckInReceiver::class.java)
            .setAction(ACTION_RUN)
            .putExtra(EXTRA_ACCOUNT, ref.id)
            .putExtra(EXTRA_SLOT, ref.slot),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun deadlinePendingIntent(context: Context, ref: AccountRef): PendingIntent = PendingIntent.getBroadcast(
        context,
        RequestCodes.SCHEDULE_DEADLINE + ref.lockCode,
        Intent(context, CheckInReceiver::class.java)
            .setAction(ACTION_DEADLINE)
            .putExtra(EXTRA_ACCOUNT, ref.id)
            .putExtra(EXTRA_SLOT, ref.slot),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** 汇总推送的兜底闹钟：全局只有一个，不带账号。 */
    private fun digestPendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        RequestCodes.DIGEST,
        Intent(context, CheckInReceiver::class.java).setAction(ACTION_DIGEST),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** 当晚未执行审计：全局一个，带执行归属日。 */
    private fun nightAuditPendingIntent(context: Context, day: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        RequestCodes.NIGHT_AUDIT,
        Intent(context, CheckInReceiver::class.java)
            .setAction(ACTION_NIGHT_AUDIT)
            .putExtra(EXTRA_NIGHT_AUDIT_DAY, day),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
