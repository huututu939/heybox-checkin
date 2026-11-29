package com.heybox.checkin.work

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.heybox.checkin.data.SessionStore
import java.util.Calendar
import kotlin.math.pow
import kotlin.random.Random

/**
 * 每天在随机时间窗口内挑一个时刻执行，避免「每天同一分钟」这种一眼能看出来的机器特征。
 * 默认窗口 08:00–20:00，可在 SessionStore 里改。每次跑完立刻按新随机时刻排下一次。
 */
object Scheduler {

    const val ACTION_RUN = "com.heybox.checkin.RUN_DAILY"
    const val ACTION_DEADLINE = "com.heybox.checkin.DEADLINE_CHECK"
    private const val REQUEST_CODE = 1001
    private const val REQUEST_CODE_DEADLINE = 1002
    private const val DAY_MS = 24L * 3600 * 1000

    /** 窗口结束后再等 10 分钟：给当天最后一个随机点留出执行时间，再判定为漏签。 */
    private const val DEADLINE_GRACE_MS = 10 * 60_000L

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
     * @param skipToday 今天已经跑过（成功/无需再跑），必须排到明天，不能在今天再排一次。
     * @param catchUp 今天没跑且窗口已过时，是否立刻补一次。失败重试时要关掉，否则会每几分钟循环重试。
     */
    fun scheduleNext(
        context: Context,
        skipToday: Boolean = false,
        catchUp: Boolean = true,
        now: Long = System.currentTimeMillis(),
    ): Long {
        val store = SessionStore(context)
        val start = store.windowStart()
        val end = store.windowEnd()
        val bias = store.windowBias()

        var at = nextTriggerMillis(now, start, end, bias = bias)
        val sameDay = isSameLocalDay(at, now)
        if (skipToday || store.ranToday()) {
            if (sameDay) at = nextTriggerMillis(todayWindowEnd(now, start, end), start, end, bias = bias)
        } else if (!sameDay && catchUp) {
            // 今天还没跑，但今天的随机窗口已经过完 → 补一次，1–3 分钟后执行
            at = now + 60_000L + Random.nextLong(0, 120_000L)
        }

        val ok = schedule(context, at)
        // 闹钟排不上（极少数 ROM 同时拒绝精确与兜底闹钟）时不要谎报「已排定」。
        store.setNextTrigger(if (ok) at else 0L)
        armDeadline(context, now)
        Watchdog.schedule(context)
        return if (ok) at else 0L
    }

    /**
     * 窗口结束后 10 分钟的截止检查。每天按闹钟主路径跑完会重排，这里也一起重排；
     * 真正的判定在 [Watchdog.catchUp]，已经跑过就什么都不做。
     */
    fun armDeadline(context: Context, now: Long = System.currentTimeMillis()): Long {
        val store = SessionStore(context)
        val at = deadlineMillis(now, store.windowStart(), store.windowEnd())
        return if (scheduleAt(context, at, deadlinePendingIntent(context))) at else 0L
    }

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

    fun schedule(context: Context, atMillis: Long): Boolean =
        scheduleAt(context, atMillis, pendingIntent(context))

    private fun scheduleAt(context: Context, atMillis: Long, pending: PendingIntent): Boolean {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        return runCatching {
            if (exact) manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending)
            else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending)
        }.recoverCatching {
            // 精确闹钟被拒时退回非精确，至少别把这次执行整段丢掉。
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending)
        }.isSuccess
    }

    /**
     * 按 prefs 里已存的时刻重新落一次闹钟。
     *
     * force-stop、系统清理、部分 ROM 的后台管理会直接取消 AlarmManager 里的闹钟，
     * 但 `next_trigger` 仍然留在未来。冷启动时如果只信这个值，就会出现「界面显示已排定、
     * 实际没有闹钟」。这里用同一个时刻重新落一次，不重新随机，幂等。
     */
    fun rearm(context: Context, atMillis: Long): Boolean {
        val ok = schedule(context, atMillis)
        SessionStore(context).setNextTrigger(if (ok) atMillis else 0L)
        armDeadline(context)
        Watchdog.schedule(context)
        return ok
    }

    fun cancel(context: Context) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        manager.cancel(pendingIntent(context))
        manager.cancel(deadlinePendingIntent(context))
        Watchdog.cancel(context)
        SessionStore(context).setNextTrigger(0)
    }

    fun isSameLocalDay(a: Long, b: Long): Boolean {
        val ca = Calendar.getInstance().apply { timeInMillis = a }
        val cb = Calendar.getInstance().apply { timeInMillis = b }
        return ca.get(Calendar.YEAR) == cb.get(Calendar.YEAR) &&
            ca.get(Calendar.DAY_OF_YEAR) == cb.get(Calendar.DAY_OF_YEAR)
    }

    private fun windowStartToday(now: Long, startHour: Int): Long =
        Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, startHour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, CheckInReceiver::class.java).setAction(ACTION_RUN),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun deadlinePendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE_DEADLINE,
        Intent(context, CheckInReceiver::class.java).setAction(ACTION_DEADLINE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
