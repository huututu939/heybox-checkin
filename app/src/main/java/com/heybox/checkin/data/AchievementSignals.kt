package com.heybox.checkin.data

import android.content.Context

/**
 * 两条需要额外累计的成就信号：手滑一下（手动重跑已签到的账号）与反向锦鲤（失败后补签成功）。
 *
 * 历史按天去重后只留最终结果，无法从 365 天记录里反推出「同一天先失败、后成功」或
 * 「手动又跑了一次」，所以必须在写入新记录前对照当天旧记录记一笔。其余 64 条成就
 * 都直接从历史推算，不经过这里。
 */
internal object AchievementSignals {
    const val KEY_SLIP = "slipOnce"
    const val KEY_COMEBACK = "comeback"

    /** 纯规则：旧记录 + 是否手动执行 → 本次应记哪些信号。 */
    fun successSignals(prev: RunRecord?, force: Boolean): List<String> {
        if (prev == null) return emptyList()
        val out = mutableListOf<String>()
        val alreadySigned = prev.signed || !prev.executed
        if (force && alreadySigned) out += KEY_SLIP
        val priorFailure = prev.executed && !prev.signed && prev.errorKind != null
        if (priorFailure) out += KEY_COMEBACK
        return out
    }

    fun eventKey(signal: String, ref: AccountRef, runDay: Long): String =
        "$signal|${ref.id}|${AccountRegistry.todayKey(runDay)}"

    /** 在保存本次成功记录前调用（传入保存前的当天旧记录）；失败不影响签到主流程。 */
    fun recordSuccess(context: Context, ref: AccountRef, prev: RunRecord?, force: Boolean, runDay: Long) {
        val signals = runCatching { successSignals(prev, force) }.getOrDefault(emptyList())
        if (signals.isEmpty()) return
        runCatching {
            val store = AchievementStore(context)
            signals.forEach { signal ->
                store.recordSignal(signal, eventKey(signal, ref, runDay))
            }
        }
    }
}
