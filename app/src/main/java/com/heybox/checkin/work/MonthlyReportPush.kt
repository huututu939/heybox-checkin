package com.heybox.checkin.work

import android.content.Context
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.MonthlyReport
import com.heybox.checkin.data.PushSender
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.buildMonthlyReport
import com.heybox.checkin.data.monthlyReportMessage
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/**
 * 月报自动推送：每月 1 号的首个成功执行后，生成上个月月报。
 *
 * 只在本机已有记录时生成；同一个月只推一次。群机器人未开启时仍然发本地月报通知，
 * 用户至少能从通知点进月报页看完整内容。
 */
internal object MonthlyReportPush {

    suspend fun maybeAuto(
        context: Context,
        now: Long = System.currentTimeMillis(),
    ) {
        val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
        if (today.dayOfMonth != 1) return
        val previous = YearMonth.from(today).minusMonths(1)
        val key = previous.year * 100 + previous.monthValue
        val store = SessionStore(context)
        if (store.monthlyReportPushed() == key) return
        val accounts = AccountRegistry.all(context)
        if (accounts.isEmpty()) return
        val histories = accounts.associate { entry ->
            entry.ref to AccountRegistry.history(context, entry.ref)
        }
        val report = buildMonthlyReport(accounts, histories, previous.year, previous.monthValue, now)
        if (report.isEmpty) {
            // 上月完全没有记录：记下来，不要每次执行都重查一遍历史
            store.markMonthlyReportPushed(key)
            return
        }
        Notifications.monthlyReport(
            context,
            report.label,
            "完成 ${report.rate}% · 共签到 ${report.completed} 次 · 失败 ${report.failed} 次",
        )
        if (store.enabledPushCount() > 0) {
            try {
                PushSender.sendEnabled(context, monthlyReportMessage(report))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.warn(context, "report", "月报群推送失败 ${e.javaClass.simpleName}")
            }
        }
        store.markMonthlyReportPushed(key)
        AppLog.info(
            context,
            "report",
            "月报已生成 ${report.label} 账号=${report.accounts.size} 完成=${report.completed}/${report.expected}",
        )
    }

    /** 月报页手动推送用；不在执行链路里，失败由界面展示。 */
    suspend fun sendNow(context: Context, report: MonthlyReport): Int =
        PushSender.sendEnabled(context, monthlyReportMessage(report))
}
