package com.heybox.checkin.work

import android.content.Context
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.DigestAccount
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.dayKey

/**
 * 当晚未执行审计。
 *
 * 它不是「签到失败」的另一种说法：失败会留下记录、也有失败通知；这里专门处理
 * 「**一条记录都没有**」——闹钟被系统清掉、进程被冻住、后台启动被拒都可能这样，
 * 用户第二天才发现漏了一天。审计只看当天该跑的账号里，谁没有记录、也没有
 * 还排着的下一次执行。
 */
object MissedRun {

    /**
     * 哪些账号今晚该跑却没跑。
     *
     * 失败记录也算「有结果」：那一条已经有失败通知和连续漏签提醒，不能再报一次「没跑」。
     * 还有未来排定（主闹钟、重试、补签、排队）的账号也再等等。
     */
    internal fun missingAccounts(accounts: List<DigestAccount>): List<DigestAccount> =
        accounts.filter { it.expected && !it.hasResult && !it.triggerPending }

    /**
     * 按执行归属日审计，必要时发一条本地通知。
     *
     * 不调用 [AccountRegistry.todayRecord]：`endHour = 24` 时触发时刻已经是次日，
     * 用「今天」去查会把昨晚误判成今晚。历史按 `runDay` 查最稳。
     */
    fun checkAndNotify(context: Context, runDay: Int, now: Long = System.currentTimeMillis()) {
        if (runDay <= 0) return
        val store = SessionStore(context)
        if (!store.scheduledEnabled()) return
        if (store.nightAuditDone(runDay)) return
        // 正在跑就不打扰：正在执行会留下记录；等下一次审计或看门狗再看。
        if (RunLock.isBusy() || RunState.running.value) return
        val accounts = auditAccounts(context, runDay, now)
        val missing = missingAccounts(accounts)
        if (missing.isEmpty()) {
            store.markNightAuditDone(runDay)
            return
        }
        // 汇总推送已经把「今天还没执行」带到用户面前：不再补一条本地通知。
        if (store.digestStuckDay() == runDay) {
            store.markNightAuditDone(runDay)
            return
        }
        Notifications.missedRun(
            context = context,
            labels = missing.map { it.label },
            staleDay = runDay != AccountRegistry.todayKey(now),
        )
        store.markNightAuditDone(runDay)
        AppLog.warn(context, "audit", "未执行提醒：归属日=$runDay 账号=${missing.joinToString(",") { it.label }}")
    }

    /** 看门狗 JobService 用：审计闹钟被清掉时，补做一次已经错过的审计。 */
    fun checkDue(context: Context, now: Long = System.currentTimeMillis()) {
        val store = SessionStore(context)
        val planAt = store.nightAuditPlanAt()
        val planDay = store.nightAuditPlanDay()
        if (planAt <= 0L || planDay <= 0) return
        if (now < planAt) return
        if (store.nightAuditDone(planDay)) return
        checkAndNotify(context, planDay, now)
    }

    private fun auditAccounts(context: Context, runDay: Int, now: Long): List<DigestAccount> {
        val today = AccountRegistry.todayKey(now)
        return AccountRegistry.all(context).map { entry ->
            val record = AccountRegistry.history(context, entry.ref)
                .firstOrNull { dayKey(it.at) == runDay }
            val next = AccountRegistry.nextTrigger(context, entry.ref)
            DigestAccount(
                id = entry.ref.id,
                label = entry.label,
                expected = !entry.paused && entry.hasCredentials && !entry.expired,
                hasResult = record != null,
                triggerPending = runDay == today &&
                    next > now &&
                    Scheduler.isSameLocalDay(next, now),
            )
        }
    }
}
