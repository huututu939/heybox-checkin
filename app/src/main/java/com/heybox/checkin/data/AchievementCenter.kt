package com.heybox.checkin.data

import android.content.Context
import java.time.Instant
import java.time.ZoneId

/** 一次成就检查的结果：新解锁、历史静默补发数、待展示的未提示勋章。 */
internal data class AchievementCheckResult(
    val newly: List<AchievementDef>,
    val backfilled: Int,
    val pending: List<AchievementDef>,
)

/**
 * 成就检查的唯一入口。
 *
 * 调用方负责放到 IO 线程：这里会读全部账号的 365 天历史。
 * 任何异常都不应该往上抛——成就只是体验层，不能影响签到主流程。
 */
internal object AchievementCenter {

    fun check(
        context: Context,
        now: Long = System.currentTimeMillis(),
    ): AchievementCheckResult {
        return runCatching {
            val accounts = AccountRegistry.all(context)
            if (accounts.isEmpty()) return AchievementCheckResult(emptyList(), 0, emptyList())
            val histories = accounts.associate { entry ->
                entry.ref to AccountRegistry.history(context, entry.ref)
            }
            val store = AchievementStore(context)
            val currentYear = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).year
            archiveIfNeeded(store, accounts, histories, currentYear - 1, now)
            val stored = store.stored()
            val snapshot = AchievementEngine.evaluate(
                accounts = accounts,
                histories = histories,
                now = now,
                alreadyUnlocked = stored.unlockedAt,
                counters = stored.counters,
            )
            val update = store.updateDetailed(snapshot.states, now)
            AchievementCheckResult(
                newly = update.newly,
                backfilled = update.backfilled,
                pending = store.pendingAnnouncement(),
            )
        }.getOrDefault(AchievementCheckResult(emptyList(), 0, emptyList()))
    }

    /** 跨年后把上一年归档；历史只留 365 天，错过这个窗口就补不回来了。 */
    fun archiveIfNeeded(
        store: AchievementStore,
        accounts: List<AccountEntry>,
        histories: Map<AccountRef, List<RunRecord>>,
        year: Int,
        now: Long = System.currentTimeMillis(),
    ) {
        if (store.annual().containsKey(year)) return
        val hasYear = histories.values.any { records ->
            records.any {
                Instant.ofEpochMilli(it.at).atZone(ZoneId.systemDefault()).year == year
            }
        }
        if (!hasYear) return
        store.archive(buildAnnualReport(accounts, histories, year, now))
    }
}
