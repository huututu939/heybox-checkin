package com.heybox.checkin.data

/**
 * 「今天该签谁」的统一口径。
 *
 * 首页、桌面小组件、快捷设置磁贴、执行中通知都从这里取，
 * 免得每处再抄一遍判断——抄着抄着就会飘。
 */

/** 一个账号今天的执行状态。 */
internal data class AccountTarget(
    val ref: AccountRef,
    /** 有凭据、没暂停、没过期：能跑。 */
    val runnable: Boolean,
    /** 今天已经签成了：不用再跑。 */
    val done: Boolean,
) {
    /** 今天还没签成（含失败）：需要跑。 */
    val pending: Boolean get() = runnable && !done
}

/** 账号能不能跑：有凭据、没暂停、没过期。 */
internal fun isRunnable(entry: AccountEntry): Boolean =
    entry.hasCredentials && !entry.paused && !entry.expired

/** 今天这条记录算不算「已完成」。失败也算跑过了，但没签成。 */
internal fun isDoneToday(record: RunRecord?): Boolean =
    record != null && record.signed && record.error == null

/** 把账号总表折成今天的执行状态。 */
internal fun targets(
    entries: List<AccountEntry>,
    recordOf: (AccountRef) -> RunRecord?,
): List<AccountTarget> = entries.map { entry ->
    AccountTarget(
        ref = entry.ref,
        runnable = isRunnable(entry),
        done = isDoneToday(recordOf(entry.ref)),
    )
}

/** 今天还没签成的账号：首页「执行 N」、磁贴与快捷方式都用它。 */
internal fun pendingTargets(list: List<AccountTarget>): List<AccountTarget> =
    list.filter { it.pending }

/** 今天还能跑的账号（含已完成的）：首页「一键执行」用它。 */
internal fun runnableTargets(list: List<AccountTarget>): List<AccountTarget> =
    list.filter { it.runnable }

/** 当天进度：已完成几个、总共几个。小组件、磁贴、通知共用一份。 */
data class TodayProgress(
    /** 今天签成的账号数。 */
    val done: Int,
    /** 今天该跑的账号数（能跑的那些）。 */
    val total: Int,
) {
    /** 还没签成的数量。 */
    val pending: Int get() = (total - done).coerceAtLeast(0)

    /** 今天全部签完了。 */
    val allDone: Boolean get() = total > 0 && pending == 0

    /** 一个能跑的账号都没有。 */
    val empty: Boolean get() = total == 0
}

/** 从执行状态算出当天进度。 */
internal fun progressOf(list: List<AccountTarget>): TodayProgress {
    val runnable = runnableTargets(list)
    return TodayProgress(
        done = runnable.count { it.done },
        total = runnable.size,
    )
}
