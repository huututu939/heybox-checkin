package com.heybox.checkin.work

import android.content.Context
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.unpaidStreak

/**
 * 连续两天以上「签到成功但奖励未到账」时提醒一次。
 *
 * 只在成功记录落库后调用：失败和没跑有它们自己的提醒，不要把两件事混在一起。
 * 同一账号同一天只提醒一次，手动重跑不会反复响。
 */
internal object RewardAuditNotifier {

    fun maybeNotify(
        context: Context,
        ref: AccountRef,
        accountLabel: String,
        now: Long = System.currentTimeMillis(),
    ) {
        val history = AccountRegistry.history(context, ref)
        val streak = unpaidStreak(history, now)
        if (streak < 2) return
        val store = SessionStore(context)
        val today = AccountRegistry.todayKey(now)
        if (store.rewardAlertDay(ref) == today) return
        store.markRewardAlerted(ref, today)
        AppLog.info(context, "audit", "奖励连续未到账 账号=$accountLabel 天数=$streak")
        runCatching { Notifications.rewardUnpaid(context, ref, accountLabel, streak) }
    }
}
