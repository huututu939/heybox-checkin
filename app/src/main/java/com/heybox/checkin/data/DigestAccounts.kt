package com.heybox.checkin.data

import android.content.Context
import com.heybox.checkin.work.Scheduler

/**
 * 「今天还该不该等这个账号」的统一口径。
 *
 * 汇总推送和当晚未执行审计都用这份状态：`expected` 是今天该跑，
 * `hasResult` 是已经有成功或失败记录，`triggerPending` 是还有一次排定没到点。
 * 以前这段逻辑写死在 CheckInService 里，审计再抄一份就会慢慢漂移。
 */
internal fun digestAccounts(
    context: Context,
    now: Long,
    settled: Set<String> = emptySet(),
): List<DigestAccount> {
    if (!SessionStore(context).scheduledEnabled()) return emptyList()
    return AccountRegistry.all(context).map { entry ->
        val next = AccountRegistry.nextTrigger(context, entry.ref)
        DigestAccount(
            id = entry.ref.id,
            label = entry.label,
            expected = !entry.paused && entry.hasCredentials && !entry.expired,
            hasResult = entry.ref.id in settled ||
                AccountRegistry.ranToday(context, entry.ref, AccountRegistry.todayKey(now)) ||
                AccountRegistry.todayRecord(context, entry.ref, now) != null,
            triggerPending = next > now && Scheduler.isSameLocalDay(next, now),
        )
    }
}
