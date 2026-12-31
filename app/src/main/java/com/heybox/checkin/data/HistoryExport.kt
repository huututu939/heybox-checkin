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
        "平台",
        "状态",
        "经验增量",
        "H币增量",
        "签到未入账",
        "电池增量",
        "H币余额",
        "等级",
        "等级内经验",
        "失败原因",
        "任务状态",
        "摘要",
    )
    val rows = history.sortedBy { it.at }.map { record ->
        listOf(
            time.format(Date(record.at)),
            Platform.fromId(record.platform).label,
            stateText(record),
            record.expDelta?.toString().orEmpty(),
            record.coinDelta.toString(),
            if (record.signUnpaid) "是" else "",
            record.batteryDelta?.toString().orEmpty(),
            record.coin.toString(),
            record.level?.toString().orEmpty(),
            record.exp.takeIf { it > 0 }?.toString().orEmpty(),
            record.error.orEmpty(),
            record.taskStates.entries.joinToString(" ") { "${it.key}:${it.value}" },
            record.summary.orEmpty(),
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

/* ------------------------------------------------------------------ 多账号导出 */

/** 一个账号的一组记录：导出/备份时用来区分同平台的两个号。 */
internal data class AccountHistory(
    val key: String,
    val platform: Platform,
    val accountId: String,
    val label: String,
    val records: List<RunRecord>,
    /** 自定义配方的结构 YAML（不含凭据）；其它平台为 null。 */
    val recipeYaml: String? = null,
)

/** 账号在备份里的稳定标识；换机后靠它认领记录。 */
internal fun accountKey(platform: Platform, accountId: String): String = "${platform.id}:$accountId"

/**
 * 全账号 CSV：在「平台」后面加一列「账号」，两个 B 站号也不会混在一起。
 * 同一天一条记录，按账号分组、组内按时间正序。
 */
internal fun historyCsvByAccount(accounts: List<AccountHistory>): String {
    val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
    val header = listOf(
        "日期时间",
        "平台",
        "账号",
        "状态",
        "经验增量",
        "H币增量",
        "签到未入账",
        "电池增量",
        "H币余额",
        "等级",
        "等级内经验",
        "失败原因",
        "任务状态",
        "摘要",
    )
    return buildString {
        append('\uFEFF')
        append(header.joinToString(",") { csvField(it) })
        append('\n')
        accounts.forEach { account ->
            account.records.sortedBy { it.at }.forEach { record ->
                val row = listOf(
                    time.format(Date(record.at)),
                    account.platform.label,
                    account.label,
                    stateText(record),
                    record.expDelta?.toString().orEmpty(),
                    record.coinDelta.toString(),
                    if (record.signUnpaid) "是" else "",
                    record.batteryDelta?.toString().orEmpty(),
                    record.coin.toString(),
                    record.level?.toString().orEmpty(),
                    record.exp.takeIf { it > 0 }?.toString().orEmpty(),
                    record.error.orEmpty(),
                    record.taskStates.entries.joinToString(" ") { "${it.key}:${it.value}" },
                    record.summary.orEmpty(),
                )
                append(row.joinToString(",") { csvField(it) })
                append('\n')
            }
        }
    }
}

/** 全账号 JSON：复用自动备份的 schema 2 分组格式，导入时按账号认领。 */
internal fun historyJsonByAccount(accounts: List<AccountHistory>): String {
    val groups = accounts.associate { it.key to it.records }
    val recipes = accounts.mapNotNull { account ->
        account.recipeYaml?.takeIf { it.isNotBlank() }?.let { account.key to it }
    }.toMap()
    return HistoryBackup.groupsJson(groups, recipes)
}

private fun stateText(record: RunRecord): String = when {
    !record.executed -> "其它入口"
    record.signed -> "完成"
    else -> "失败"
}

internal fun csvField(value: String): String {
    // Excel 公式注入：文本以 = + - @ 开头时前置单引号；纯数字（如 -5）保持原样。
    // 单引号要放在引号字段内部，不能加在整个引号字段外面——那会破坏 CSV 转义。
    val risky = value.isNotEmpty() && value[0] in charArrayOf('=', '+', '-', '@') &&
        value.toDoubleOrNull() == null
    val safe = if (risky) "'$value" else value
    return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
        "\"" + safe.replace("\"", "\"\"") + "\""
    } else {
        safe
    }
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
        // 签到确认成功、服务端却报了奖励没入账：这是当天的结论，必须跟着记录走，
        // 否则进程一重启、备份一换机，界面就再也说不出「不是本机算错」。
        if (signUnpaid) put("sign_unpaid", true)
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
        // 旧的小黑盒记录不写平台字段，文件格式保持最小变化；新平台必须写。
        if (platform != Platform.HEYBOX.id) put("platform", platform)
        summary?.let { put("summary", it) }
        balance?.let { put("balance", it) }
        if (rewards.isNotEmpty()) {
            val obj = org.json.JSONObject()
            rewards.forEach { (name, value) -> obj.put(name, value) }
            put("rewards", obj)
        }
    }
}

/**
 * 单条记录从 JSON 读回。
 *
 * 两套校验层级（默认宽松，备份导入传 [rejectFuture] = true）：
 * - 本地落库读回必须宽容——设备时钟被回调超过一天时，已存记录的 at 会落到「未来」，
 *   这里若丢弃，下一次 [appendHistory][SessionStore.appendHistory] 会用过滤后的列表
 *   重写 prefs，那些记录连同自动备份一起永久消失；
 * - 备份导入来自文件，时间在未来、数值离谱、任务状态不认识的一律视为伪造处理。
 */
internal fun runRecordFromJson(json: org.json.JSONObject, rejectFuture: Boolean = false): RunRecord? {
    val at = json.optLong("at")
    if (at <= 0L) return null
    if (rejectFuture && at > System.currentTimeMillis() + FUTURE_TOLERANCE_MS) return null
    // 数值边界：挡「coin = -99999999」这类会污染走势与统计的伪造值。离谱但方向合理的
    // 数值夹回边界而不是整条丢弃，能多救回一天是一天
    fun bounded(name: String, min: Long, max: Long): Long = json.optLong(name).coerceIn(min, max)
    fun optionalBounded(name: String, min: Long, max: Long): Long? =
        if (json.has(name)) bounded(name, min, max) else null
    val tasksJson = json.optJSONObject("tasks")
    val states = buildMap {
        tasksJson?.keys()?.forEach { key ->
            val state = tasksJson.optString(key)
            if (state in TASK_STATES && key.length <= TASK_ID_MAX) put(key, state)
        }
    }
    val rewards = json.optJSONObject("rewards")?.let { obj ->
        buildMap {
            obj.keys().forEach { name ->
                if (name.length <= TASK_ID_MAX) {
                    put(name, obj.optLong(name).coerceIn(-TASK_DELTA_LIMIT, TASK_DELTA_LIMIT))
                }
            }
        }
    } ?: emptyMap()
    val platformId = json.optString("platform")
        .takeIf { it.isNotBlank() }
        ?.let { raw -> Platform.entries.firstOrNull { it.id == raw }?.id }
        ?: Platform.HEYBOX.id
    return RunRecord(
        at = at,
        executed = json.optBoolean("executed"),
        expDelta = optionalBounded("exp_delta", -TASK_DELTA_LIMIT, TASK_DELTA_LIMIT),
        coinDelta = bounded("coin_delta", -TASK_DELTA_LIMIT, TASK_DELTA_LIMIT),
        batteryDelta = optionalBounded("battery_delta", -TASK_DELTA_LIMIT, TASK_DELTA_LIMIT),
        exp = bounded("exp", 0, EXP_LIMIT),
        coin = bounded("coin", 0, COIN_LIMIT),
        battery = optionalBounded("battery", 0, COIN_LIMIT),
        level = optionalBounded("level", 0, LEVEL_LIMIT),
        maxExp = optionalBounded("max_exp", 0, EXP_LIMIT),
        signed = json.optBoolean("signed"),
        signUnpaid = json.optBoolean("sign_unpaid"),
        taskStates = states,
        error = json.optString("error").takeIf { it.isNotEmpty() }?.take(ERROR_MAX),
        errorKind = json.optString("error_kind").takeIf { it.isNotEmpty() }?.take(ERROR_MAX),
        platform = platformId,
        summary = json.optString("summary").takeIf { it.isNotEmpty() }?.take(ERROR_MAX),
        balance = if (json.has("balance")) json.optLong("balance").coerceAtLeast(0L) else null,
        rewards = rewards,
    )
}

/**
 * 历史记录里允许的「任务状态」词表。
 *
 * 平台客户端会按自己的语义写这些值：`finish` 已完成、`executed` 跑过但没成、
 * `waiting` 没轮到、`failed` 这个任务失败（网易云云贝/乐签、米游社、森空岛、库街区、
 * 百度网盘、WorkBuddy）、`none` 没绑定角色、`already` 今日已签、`skipped` 跳过（小黑盒已签过、
 * 百度网盘非会员没有成长值任务、WorkBuddy 没有签到活动或企业账号）、`blocked` 被风控暂停、
 * `partial` 部分成功（微博超话部分失败）。
 *
 * 少列一个就会「写进去、读出来丢了」：记录页的任务行会从「未开放 / 失败」掉回「待执行」。
 * 新平台加新状态时同步加进来。
 */
internal val TASK_STATES = setOf(
    "waiting", "executed", "finish", "blocked", "failed", "none", "already", "skipped", "partial",
)
private const val TASK_ID_MAX = 24
private const val TASK_DELTA_LIMIT = 10_000_000L
private const val EXP_LIMIT = 100_000_000L
private const val COIN_LIMIT = 1_000_000_000L
private const val LEVEL_LIMIT = 1_000L
private const val ERROR_MAX = 200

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
        array.optJSONObject(index)?.let { runRecordFromJson(it, rejectFuture = true) }
            ?.let { byDay[dayKey(it.at)] = it }
    }
    byDay.values.sortedBy { it.at }
}.getOrNull()

/** 历史最多保留 365 天，备份再多就是伪造就整份拒绝。 */
internal const val MAX_IMPORT_RECORDS = SessionStore.HISTORY_DAYS + 35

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
