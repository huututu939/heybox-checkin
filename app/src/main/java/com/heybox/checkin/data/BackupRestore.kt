package com.heybox.checkin.data

import android.content.Context

/**
 * 备份恢复：把设备上的自动备份（或手动导入的备份文件）按账号认领回来。
 *
 * 备份里的 key 是「平台:账号 id」：小黑盒用 heyboxId、B 站用 DedeUserID、贴吧用 BDUSS 的哈希。
 * 只有本机已经登录同一个账号才恢复；没登录的账号先留着，等登录后下次再提示。
 */
internal object BackupRestore {

    data class Match(
        val ref: AccountRef,
        val key: String,
        val label: String,
        val records: List<RunRecord>,
        /** 本机还没有的天数。 */
        val newDays: Int,
    )

    data class Plan(
        val matches: List<Match>,
        /** 备份里有、但本机没登录的账号数（手动导入时提示用）。 */
        val skippedAccounts: Int,
        val skippedDays: Int,
    ) {
        val accountCount: Int get() = matches.size
        val totalDays: Int get() = matches.sumOf { it.newDays }
        /** 计划里涉及的全部备份记录天数（含覆盖同日）；手动导入完成后提示用。 */
        val recordDays: Int get() = matches.sumOf { it.records.size }
        val isEmpty: Boolean get() = matches.isEmpty()
    }

    private data class Local(val ref: AccountRef, val label: String)

    /** 设备自动备份里有没有可恢复的记录；已经处理过的账号不再重复提示。 */
    fun pending(context: Context): Plan? {
        val text = HistoryBackup.readRaw(context) ?: return null
        val groups = HistoryBackup.parseGroups(text)
        if (groups.isEmpty()) return null
        val store = SessionStore(context)
        val plan = buildPlan(context, groups) { key -> store.backupHandled(key) }
        return plan.takeIf { !it.isEmpty }
    }

    /** 手动导入：解析文件文本，生成恢复计划；文件不是盒签备份时返回 null。 */
    fun planFromText(context: Context, text: String): Plan? {
        val groups = HistoryBackup.parseGroups(text)
        if (groups.isEmpty()) return null
        // 手动导入是整段覆盖（overwrite=true）：即使本机已有同一天的记录，
        // 也要让账号进入计划，否则「同一天已有记录会被备份里的版本覆盖」永远走不到。
        return buildPlan(context, groups, includeOverlap = true) { false }
    }

    fun apply(context: Context, plan: Plan, overwrite: Boolean) {
        plan.matches.forEach { match ->
            merge(context, match.ref, match.records, overwrite)
        }
    }

    fun markHandled(context: Context, plan: Plan) {
        val store = SessionStore(context)
        plan.matches.forEach { store.markBackupHandled(it.key) }
    }

    /* ------------------------------------------------------------ 内部 */

    private fun buildPlan(
        context: Context,
        groups: Map<String, List<RunRecord>>,
        includeOverlap: Boolean = false,
        handled: (String) -> Boolean,
    ): Plan {
        val locals = localAccounts(context)
        var skippedAccounts = 0
        var skippedDays = 0
        val matches = mutableListOf<Match>()

        groups.forEach { (rawKey, records) ->
            if (records.isEmpty()) return@forEach
            val local = resolve(rawKey, locals)
            if (local == null) {
                skippedAccounts++
                skippedDays += records.size
                return@forEach
            }
            if (handled(rawKey) || handled(local.key)) return@forEach
            val existingDays = AccountRegistry.history(context, local.local.ref)
                .map { dayKey(it.at) }
                .toSet()
            val newDays = records.count { dayKey(it.at) !in existingDays }
            if (!includeOverlap && newDays <= 0) return@forEach
            matches += Match(
                ref = local.local.ref,
                key = local.key,
                label = local.local.label,
                records = records,
                newDays = newDays,
            )
        }
        return Plan(matches, skippedAccounts, skippedDays)
    }

    private data class Resolved(val local: Local, val key: String)

    private fun resolve(rawKey: String, locals: Map<String, Local>): Resolved? {
        // 旧 schema 1 的空 key：优先 0 号槽、否则第一个小黑盒账号认领
        if (rawKey.isEmpty()) {
            val entry = locals.entries.firstOrNull { it.value.ref == AccountRef.heybox(0) }
                ?: locals.entries.firstOrNull { it.value.ref.platform == Platform.HEYBOX }
                ?: return null
            return Resolved(entry.value, entry.key)
        }
        val key = if (':' in rawKey) rawKey else accountKey(Platform.HEYBOX, rawKey)
        val local = locals[key] ?: return null
        return Resolved(local, key)
    }

    private fun localAccounts(context: Context): Map<String, Local> {
        val out = linkedMapOf<String, Local>()
        SessionStore(context).accounts().forEach { meta ->
            out[accountKey(Platform.HEYBOX, meta.heyboxId)] =
                Local(AccountRef.heybox(meta.slot), meta.alias)
        }
        PlatformStore(context).accountSummaries().forEach { summary ->
            out[accountKey(summary.ref.platform, summary.accountId)] =
                Local(summary.ref, summary.label)
        }
        return out
    }

    private fun merge(context: Context, ref: AccountRef, records: List<RunRecord>, overwrite: Boolean) {
        val existingDays = AccountRegistry.history(context, ref).map { dayKey(it.at) }.toSet()
        val toAdd = if (overwrite) records else records.filter { dayKey(it.at) !in existingDays }
        if (toAdd.isEmpty()) return
        when (ref.platform) {
            Platform.HEYBOX -> SessionStore(context, ref.slot).mergeHistory(toAdd)
            else -> PlatformStore(context).mergeHistory(ref, toAdd)
        }
    }
}
