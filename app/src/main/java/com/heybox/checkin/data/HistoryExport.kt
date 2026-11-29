package com.heybox.checkin.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 把签到历史导出成 CSV。
 *
 * - 开头带 UTF-8 BOM，Excel 直接双击打开不会乱码
 * - 按时间正序，一天一行
 * - 字段里有逗号、引号或换行时按 RFC 4180 加引号
 */
fun historyCsv(history: List<RunRecord>): String {
    val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
    val header = listOf(
        "日期时间",
        "状态",
        "经验增量",
        "H币增量",
        "电池增量",
        "H币余额",
        "等级",
        "等级内经验",
        "失败原因",
        "任务状态",
    )
    val rows = history.sortedBy { it.at }.map { record ->
        listOf(
            time.format(Date(record.at)),
            stateText(record),
            record.expDelta?.toString().orEmpty(),
            record.coinDelta.toString(),
            record.batteryDelta?.toString().orEmpty(),
            record.coin.toString(),
            record.level?.toString().orEmpty(),
            record.exp.takeIf { it > 0 }?.toString().orEmpty(),
            record.error.orEmpty(),
            record.taskStates.entries.joinToString(" ") { "${it.key}:${it.value}" },
        )
    }
    return buildString {
        append('\uFEFF')
        append(header.joinToString(",") { csvField(it) })
        append('\n')
        rows.forEach { row ->
            append(row.joinToString(",") { csvField(it) })
            append('\n')
        }
    }
}

private fun stateText(record: RunRecord): String = when {
    !record.executed -> "其它入口"
    record.signed -> "完成"
    else -> "失败"
}

internal fun csvField(value: String): String =
    if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
        "\"" + value.replace("\"", "\"\"") + "\""
    } else {
        value
    }

/* ------------------------------------------------------------------ JSON 备份 */

/** 单条记录的 JSON 映射，落库（[SessionStore]）与备份共用同一套字段。 */
internal fun RunRecord.toJsonObject(): org.json.JSONObject {
    val tasks = org.json.JSONObject()
    for ((id, state) in taskStates) tasks.put(id, state)
    return org.json.JSONObject().apply {
        put("at", at)
        put("executed", executed)
        // 增量未知时不要写成 0：0 会被界面当成「这次确实没加经验」。
        expDelta?.let { put("exp_delta", it) }
        put("coin_delta", coinDelta)
        error?.let { put("error", it) }
        errorKind?.let { put("error_kind", it) }
        batteryDelta?.let { put("battery_delta", it) }
        put("exp", exp)
        put("coin", coin)
        battery?.let { put("battery", it) }
        level?.let { put("level", it) }
        maxExp?.let { put("max_exp", it) }
        put("signed", signed)
        put("tasks", tasks)
    }
}

internal fun runRecordFromJson(json: org.json.JSONObject): RunRecord? {
    val at = json.optLong("at")
    // at 缺失（补成 0 → 19700101）或离谱到未来，都说明这条不可信：宁可丢掉，
    // 也不能让坏文件污染统计、连签告警，甚至覆盖当天的真实结果
    if (at <= 0L || at > System.currentTimeMillis() + FUTURE_TOLERANCE_MS) return null
    val tasksJson = json.optJSONObject("tasks")
    val states = buildMap {
        tasksJson?.keys()?.forEach { key -> put(key, tasksJson.optString(key)) }
    }
    return RunRecord(
        at = at,
        executed = json.optBoolean("executed"),
        expDelta = if (json.has("exp_delta")) json.optLong("exp_delta") else null,
        coinDelta = json.optLong("coin_delta"),
        batteryDelta = if (json.has("battery_delta")) json.optLong("battery_delta") else null,
        exp = json.optLong("exp"),
        coin = json.optLong("coin"),
        battery = if (json.has("battery")) json.optLong("battery") else null,
        level = if (json.has("level")) json.optLong("level") else null,
        maxExp = if (json.has("max_exp")) json.optLong("max_exp") else null,
        signed = json.optBoolean("signed"),
        taskStates = states,
        error = json.optString("error").takeIf { it.isNotEmpty() },
        errorKind = json.optString("error_kind").takeIf { it.isNotEmpty() },
    )
}

/** 整份历史导出成 JSON：机器可读，换机恢复用。CSV 仍然是人看的版本。 */
fun historyJson(history: List<RunRecord>): String = org.json.JSONObject().apply {
    put("app", "heybox-checkin")
    put("schema", 1)
    put("exported_at", System.currentTimeMillis())
    val array = org.json.JSONArray()
    history.sortedBy { it.at }.forEach { array.put(it.toJsonObject()) }
    put("records", array)
}.toString(2)

/**
 * 解析备份文本。不是盒签备份、或 JSON 坏掉、条数离谱时返回 null；
 * 单条记录字段不可信（缺 at、at 在未来）就整条丢弃，同一天多条以后写的为准，
 * 能恢复多少算多少，但绝不把垃圾记录写进历史。
 */
fun recordsFromJson(text: String): List<RunRecord>? = runCatching {
    val root = org.json.JSONObject(text)
    if (root.optString("app") != "heybox-checkin") return null
    val array = root.optJSONArray("records") ?: return null
    if (array.length() > MAX_IMPORT_RECORDS) return null
    val byDay = LinkedHashMap<Int, RunRecord>()
    for (index in 0 until array.length()) {
        array.optJSONObject(index)?.let { runRecordFromJson(it) }?.let { byDay[dayKey(it.at)] = it }
    }
    byDay.values.sortedBy { it.at }
}.getOrNull()

/** 历史最多保留 365 天，备份再多就是伪造就整份拒绝。 */
private const val MAX_IMPORT_RECORDS = SessionStore.HISTORY_DAYS + 35

/** 设备时钟小幅偏移的容忍量，避免正常备份被当成「来自未来」。 */
private const val FUTURE_TOLERANCE_MS = 24L * 3600_000L

/**
 * 导入备份确认弹窗的正文：给出备份覆盖的时间范围，本机已有记录的天数也在导入前说清。
 * 一天一条记录，重复天数 = 备份的 dayKey 与本机 dayKey 的交集。
 */
internal fun backupImportSummary(records: List<RunRecord>, existingDayKeys: Set<Int>): String {
    val span = SimpleDateFormat("yyyy/M/d", Locale.CHINA)
    val from = span.format(Date(records.minOf { it.at }))
    val to = span.format(Date(records.maxOf { it.at }))
    val overlap = records.map { dayKey(it.at) }.toSet().intersect(existingDayKeys).size
    val range = if (from == to) "时间 $from" else "时间 $from 至 $to"
    val clash = if (overlap > 0) "（涉及 ${overlap} 天）" else ""
    return "备份里有 ${records.size} 天签到记录，$range。\n\n" +
        "同一天已有记录会被备份里的版本覆盖$clash，其余不动。"
}
