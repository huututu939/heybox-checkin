package com.heybox.checkin.data

import org.json.JSONArray
import org.json.JSONObject

/** 一条等着进汇总的签到结果。 */
internal data class PushEntry(
    /** 账号 id（`平台:槽位`）：同一账号一天只留一条，靠它认。 */
    val id: String,
    val at: Long,
    /** 这次结果属于哪一天（yyyyMMdd）：跨午夜完成的任务不能并进次日的汇总。 */
    val runDay: Int,
    val label: String,
    val success: Boolean,
    val text: String,
    val hint: String?,
    val streak: Int,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("at", at)
        .put("runDay", runDay)
        .put("label", label)
        .put("success", success)
        .put("text", text)
        .put("hint", hint ?: JSONObject.NULL)
        .put("streak", streak)

    companion object {
        fun from(json: JSONObject): PushEntry? {
            val id = json.optString("id")
            if (id.isBlank()) return null
            val at = json.optLong("at", 0L)
            return PushEntry(
                id = id,
                at = at,
                // 旧版本没存 runDay：按结果时间补，读旧数据不至于丢进错误的日期
                runDay = json.optInt("runDay", 0).takeIf { it > 0 } ?: dayKey(at),
                label = json.optString("label").ifBlank { id },
                success = json.optBoolean("success"),
                text = json.optString("text"),
                // 没有建议时存的是 JSON null，读出来是字符串 "null"
                hint = json.optString("hint").takeIf { it.isNotEmpty() && it != "null" },
                streak = json.optInt("streak", 0),
            )
        }
    }
}

/** 判断「今天还该不该等」要的账号状态。 */
internal data class DigestAccount(
    /** 账号 id（`平台:槽位`），和 [PushEntry.id] 对得上。 */
    val id: String,
    val label: String,
    /** 今天该跑：没暂停、有凭据、登录没过期。 */
    val expected: Boolean,
    /** 今天已经有结果，成功或失败都算。 */
    val hasResult: Boolean,
    /** 今天还有一次排定没到点：主闹钟、重试、补跑都算。 */
    val triggerPending: Boolean,
)

/**
 * 汇总推送：开了之后每个账号跑完先不推，等当天该跑的都跑完再推一条。
 *
 * 这里只有判断和拼消息，不碰闹钟也不碰网络——发不发、什么时候发由服务层按
 * [waiting] 和 [shouldFlush] 的结论来定。
 */
internal object PushDigest {

    /** 正文里每个账号最多占这么多字：账号多时整条才塞得进渠道的字节上限。 */
    private const val TEXT_LIMIT = 40

    /** 攒到超过这个条数就不再带失败建议，先把每个账号的结果列全。 */
    private const val HINT_LIMIT = 10

    /** 正文预算：企业微信 markdown 上限 4096 字节，标题和 JSON 包装还要占一部分。 */
    private const val MAX_MESSAGE_BYTES = 3_000

    fun encode(entries: List<PushEntry>): String =
        JSONArray().apply { entries.forEach { put(it.toJson()) } }.toString()

    /** 坏掉的条目直接跳过，别让一整批结果都发不出去。 */
    fun decode(raw: String?): List<PushEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let(PushEntry::from) }
    }

    /**
     * 把一条新结果并进攒着的那批：同一账号一天只留一条，以最新的一次为准。
     *
     * 例外是已经成功过的账号——之后的失败（手动重试没成）和空跑（「今天已完成」）
     * 都不替换它，汇总里要留的是真正签到那一次的奖励。
     */
    fun merge(entries: List<PushEntry>, entry: PushEntry): List<PushEntry> {
        // 按「账号 + 归属日」去重：跨天残留的旧结果不能被今天的新结果盖掉，
        // 也不能拿旧账号的成功条目压住新一天/新账号的失败。
        val old = entries.firstOrNull { it.id == entry.id && it.runDay == entry.runDay }
        if (old != null && old.success && (!entry.success || entry.text.contains("今天已完成"))) {
            return entries
        }
        return entries.filterNot { it.id == entry.id && it.runDay == entry.runDay } + entry
    }

    /** 汇总还要等的账号：今天该跑，而且要么还有排定没到点，要么还没有结果。 */
    fun waiting(accounts: List<DigestAccount>): List<DigestAccount> =
        accounts.filter { it.expected && (it.triggerPending || !it.hasResult) }

    /** 现在发不发：都跑完了，或者已经过了兜底时刻。 */
    fun shouldFlush(waiting: List<DigestAccount>, now: Long, deadline: Long): Boolean =
        waiting.isEmpty() || now >= deadline

    /**
     * 汇总消息。[stuck] 是过了兜底时刻还没出结果的账号，各标一句「今天还没执行」。
     *
     * 一行一个账号，按出结果的先后排。
     */
    fun message(
        entries: List<PushEntry>,
        stuck: List<DigestAccount> = emptyList(),
        now: Long = System.currentTimeMillis(),
    ): PushMessage {
        val sorted = entries.sortedBy { it.at }
        val done = sorted.count { it.success }
        val total = sorted.size + stuck.size
        val withHints = sorted.size <= HINT_LIMIT
        return PushMessage(
            title = if (done == total) "盒签 · 今日全部完成 · $total 个账号" else "盒签 · 今日 $done/$total 完成",
            success = done == total,
            lines = fitLines(sorted.map { line(it, withHints) } + stuck.map { "… ${it.label}　今天还没执行" }),
            hint = null,
            time = now,
        )
    }

    /**
     * 按字节预算逐条纳入，超出时在末尾明确写「还有几个账号未展示」。
     * 旧的整段截断会把最后几个账号悄悄切掉，用户以为漏签了。
     */
    private fun fitLines(lines: List<String>): List<String> {
        if (lines.sumOf { it.toByteArray(Charsets.UTF_8).size } <= MAX_MESSAGE_BYTES) return lines
        val kept = mutableListOf<String>()
        var used = 0
        for (line in lines) {
            val size = line.toByteArray(Charsets.UTF_8).size + 2
            if (used + size > MAX_MESSAGE_BYTES) break
            kept += line
            used += size
        }
        val omitted = lines.size - kept.size
        if (omitted > 0) kept += "…还有 $omitted 个账号未展示，打开盒签查看"
        return kept
    }

    private fun line(entry: PushEntry, withHints: Boolean): String {
        val mark = if (entry.success) "✓" else "✗"
        val streak = if (!entry.success && entry.streak >= 2) "（连续 ${entry.streak} 天没签上）" else ""
        val hint = if (withHints && !entry.success && !entry.hint.isNullOrBlank()) "｜${entry.hint}" else ""
        return "$mark ${entry.label}$streak　${clip(entry.text.replace('\n', ' '))}$hint"
    }

    private fun clip(text: String): String =
        if (text.length <= TEXT_LIMIT) text else text.take(TEXT_LIMIT) + "…"
}
