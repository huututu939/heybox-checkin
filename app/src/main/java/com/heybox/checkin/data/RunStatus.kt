package com.heybox.checkin.data

import android.app.job.JobScheduler
import android.content.Context
import com.heybox.checkin.work.Watchdog
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * 近几天的账号执行统计。
 *
 * `missedDays` 是「一整天所有账号都没有任何记录」的天数：闹钟被清、进程被冻住
 * 不会留下失败记录，只有这个数字能把它暴露出来。开始记录之前的天不算。
 */
data class RecentActivity(
    val done: Int,
    val failed: Int,
    val missedDays: Int,
) {
    val attempts: Int get() = done + failed

    /** 只按真的执行过的次数算，没跑的天不拉低成功率；没有尝试时返回 null。 */
    val successRate: Int? get() = if (attempts == 0) null else (done * 100f / attempts).roundToInt()
}

/**
 * 把各账号的历史摊成最近 [days] 天的统计。
 *
 * 纯函数，方便单测。每个账号一天最多一条记录；一天里只要有一个账号跑过，
 * 就不算「完全没跑」。
 */
fun recentActivity(
    histories: List<List<RunRecord>>,
    now: Long = System.currentTimeMillis(),
    days: Int = 7,
): RecentActivity {
    require(days > 0) { "days 必须大于 0" }
    val zone = ZoneId.systemDefault()
    fun dateOf(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
    val today = dateOf(now)
    val start = today.minusDays((days - 1).toLong())
    // 装 App 之前没有记录，不能算成漏跑；从最早一条记录那天开始统计。
    val earliest = histories.flatten().minOfOrNull { dateOf(it.at) } ?: return RecentActivity(0, 0, 0)
    var done = 0
    var failed = 0
    var missed = 0
    for (offset in 0 until days) {
        val date = start.plusDays(offset.toLong())
        if (date < earliest) continue
        var any = false
        histories.forEach { history ->
            val record = history.firstOrNull { dateOf(it.at) == date } ?: return@forEach
            any = true
            if (record.signed) done++ else failed++
        }
        if (!any) missed++
    }
    return RecentActivity(done, failed, missed)
}

/** 看门狗周期任务是否已注册：状态页和自检共用一份判断，别两处漂移。 */
fun watchdogRegistered(context: Context): Boolean {
    val jobs = (context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler)
        ?.allPendingJobs
        .orEmpty()
    return jobs.any { it.id == Watchdog.JOB_ID }
}
