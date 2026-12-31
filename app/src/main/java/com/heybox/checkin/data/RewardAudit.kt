package com.heybox.checkin.data

import java.util.Calendar

/**
 * 奖励对账：签到成功不等于奖励到账。
 *
 * 只有存在「第二份账本」或可信余额快照的平台才做自动判定：
 * - 小黑盒：签到接口奖励 vs `/store/hcoin/history/` 的今日入账流水；
 * - B 站：任务确认完成 vs `/x/member/web/exp/log` 的今日经验流水；
 * - 天翼云盘：签到奖励 MB vs 签到后的总容量快照（和上一个已签到日比较）；
 * - 什么值得买：签到积分 vs 响应里的积分余额快照（和上一个已签到日比较）。
 *
 * 其余平台只能读到签到接口自报的数字，没有可对照的第二份账本，
 * 一律标「无法自动核对」，不把自报值当成到账结果。
 */
internal enum class RewardLedger(val label: String) {
    HEYBOX_HCOIN("H 币流水"),
    BILIBILI_EXP("今日经验流水"),
    CLOUD189_CAPACITY("总容量快照"),
    SMZDM_POINTS("积分余额快照"),
    QUARK_CAPACITY("总容量快照"),
}

internal fun Platform.rewardLedger(): RewardLedger? = when (this) {
    Platform.HEYBOX -> RewardLedger.HEYBOX_HCOIN
    Platform.BILIBILI -> RewardLedger.BILIBILI_EXP
    Platform.CLOUD189 -> RewardLedger.CLOUD189_CAPACITY
    Platform.SMZDM -> RewardLedger.SMZDM_POINTS
    Platform.QUARK -> RewardLedger.QUARK_CAPACITY
    else -> null
}

internal fun Platform.canAuditReward(): Boolean = rewardLedger() != null

/**
 * 单账号的本月对账摘要。
 *
 * `auditable=false` 时 `signedDays` 仍然有意义（用户看到了签到成功），
 * 但 `unpaidDays` 不代表核对结论——这类账号根本不显示「已对上」。
 */
internal data class AuditAccount(
    val ref: AccountRef,
    val label: String,
    val platform: Platform,
    val signedDays: Int,
    val unpaidDays: Int,
    val lastUnpaidAt: Long?,
) {
    val auditable: Boolean get() = platform.canAuditReward()
    val hasIssue: Boolean get() = auditable && unpaidDays > 0
}

internal data class RewardAuditReport(val accounts: List<AuditAccount>) {
    val signedDays: Int get() = accounts.sumOf { it.signedDays }
    val unpaidDays: Int get() = accounts.sumOf { it.unpaidDays }
    val auditableAccounts: Int get() = accounts.count { it.auditable }
    val issueAccounts: Int get() = accounts.count { it.hasIssue }
    val hasIssue: Boolean get() = issueAccounts > 0
}

/** 本月（以 [now] 所在自然月为准）每个账号的对账摘要。 */
internal fun rewardAuditReport(
    accounts: List<AccountEntry>,
    histories: Map<AccountRef, List<RunRecord>>,
    now: Long = System.currentTimeMillis(),
): RewardAuditReport {
    val month = monthKey(now)
    return RewardAuditReport(
        accounts.filter { it.platform != Platform.CUSTOM }.map { entry ->
            val records = histories[entry.ref].orEmpty().filter { monthKey(it.at) == month }
            AuditAccount(
                ref = entry.ref,
                label = entry.label,
                platform = entry.platform,
                // 只数真的由盒签签上的；「其它入口已完成」没有签到奖励可对账
                signedDays = records.count { it.signed && it.executed },
                unpaidDays = records.count { it.signUnpaid },
                lastUnpaidAt = records.filter { it.signUnpaid }.maxOfOrNull { it.at },
            )
        },
    )
}

/**
 * 对天翼云盘 / 什么值得买做跨日余额核对。
 *
 * 两个平台都没有流水接口，只有签到响应里的余额快照：
 * - 天翼云盘：`rewards["capacity"]` 是签到后的总容量（MB），`bonus` 是本次奖励；
 * - 什么值得买：`rewards["points"]` 是签到后的积分余额，`points_add` 是本次奖励。
 *
 * 今天有奖励、余额却和上一个已签到日一样，说明平台可能没记账。
 * 没有前一日基线、今天快照缺失或余额确实上涨时都不下「未入账」结论；
 * 如果之前标记过、后来余额补上了，则把标记撤掉。
 */
internal fun reconcileRecord(
    platform: Platform,
    record: RunRecord,
    history: List<RunRecord>,
    runDay: Long,
): RunRecord {
    val (balanceKey, rewardKey, note) = when (platform) {
        Platform.CLOUD189 -> Triple("capacity", "bonus", "容量未增加")
        Platform.SMZDM -> Triple("points", "points_add", "积分未入账")
        Platform.QUARK -> Triple("capacity", "bonus", "容量未增加")
        else -> return record
    }
    if (!record.signed) return record
    val reward = record.rewards[rewardKey] ?: return record
    if (reward <= 0L) return record
    val current = record.rewards[balanceKey] ?: return record
    val previous = previousSignedRecord(history, runDay) ?: return record
    val before = previous.rewards[balanceKey] ?: return record
    return if (current > before) {
        record.copy(
            signUnpaid = false,
            summary = removeNote(record.summary, note),
        )
    } else {
        record.copy(
            signUnpaid = true,
            summary = appendNote(record.summary, note),
        )
    }
}

/**
 * 连续多少天「签到成功但奖励未到账」。
 *
 * 和 [signStreak] 同一套日历规则：今天还没记录不算断，从昨天往前数；
 * 任何一天没有记录、没签上或奖励已对上都会中断。
 */
internal fun unpaidStreak(
    history: List<RunRecord>,
    now: Long = System.currentTimeMillis(),
    maxDays: Int = SessionStore.HISTORY_DAYS,
): Int {
    if (history.isEmpty()) return 0
    val byDay = history.associateBy { dayKey(it.at) }
    val firstDay = byDay.keys.min()
    var streak = 0
    val base = Calendar.getInstance().apply { timeInMillis = now }
    for (offset in 0..maxDays) {
        val day = (base.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -offset) }
        val key = dayKey(day.timeInMillis)
        if (key < firstDay) break
        val record = byDay[key]
        if (record == null) {
            // 今天还没到执行时刻：不把「今天没记录」算成中断
            if (offset == 0) continue
            break
        }
        if (record.signed && record.signUnpaid) streak++ else break
    }
    return streak
}

/** 诊断/自检里的一句话：这个账号今天的奖励到底有没有对上。 */
internal fun rewardAuditText(record: RunRecord): String {
    val platform = Platform.fromId(record.platform)
    if (!platform.canAuditReward()) return "无法核对（平台没有余额/流水）"
    if (record.signUnpaid) return "未到账"
    return if (record.signed) "未发现异常" else "今天未签上"
}

private fun previousSignedRecord(history: List<RunRecord>, runDay: Long): RunRecord? {
    val previous = Calendar.getInstance().apply {
        timeInMillis = runDay
        add(Calendar.DAY_OF_YEAR, -1)
    }
    val key = dayKey(previous.timeInMillis)
    return history.firstOrNull { it.signed && dayKey(it.at) == key }
}

private fun monthKey(millis: Long): Int {
    val calendar = Calendar.getInstance().apply { timeInMillis = millis }
    return calendar.get(Calendar.YEAR) * 100 + (calendar.get(Calendar.MONTH) + 1)
}

private fun appendNote(summary: String?, note: String): String {
    val base = summary?.takeIf { it.isNotBlank() } ?: return note
    if (base.contains(note)) return base
    return "$base · $note".take(200)
}

private fun removeNote(summary: String?, note: String): String? =
    summary?.replace(" · $note", "")?.replace(note, "")?.takeIf { it.isNotBlank() }
