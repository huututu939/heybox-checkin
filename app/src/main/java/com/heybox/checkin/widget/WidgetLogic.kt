package com.heybox.checkin.widget

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 小组件文案的纯函数部分：不碰 Context / RemoteViews，方便 JVM 单测。
 * 「跨天」靠 now 重新计算日期，而不是缓存上一次结果。
 */
internal data class WidgetData(
    val line: String,
    val badge: String,
    val delta: String,
    val next: String,
    val loginRequired: Boolean = false,
    /** 徽标的颜色倾向：成功给绿、失败给红，其余保持默认强调色。 */
    val tone: WidgetTone = WidgetTone.NORMAL,
    /** 4×1 用的拆分文案：状态词单独染色，排程保持灰色。 */
    val status: String = line,
    val schedule: String = "",
)

internal enum class WidgetTone { NORMAL, GOOD, BAD }

internal fun describeWidget(
    record: JSONObject?,
    scheduled: Boolean,
    nextAt: Long,
    now: Long,
    loginRequired: Boolean,
    enabledShares: Set<String> = emptySet(),
    streak: Int = 0,
): WidgetData {
    if (loginRequired) {
        return WidgetData(
            line = "登录已过期 · 点击重新登录",
            badge = "待登录",
            delta = "登录态失效，签到已暂停",
            next = "重新登录后恢复定时",
            loginRequired = true,
            tone = WidgetTone.BAD,
            status = "登录已过期",
            schedule = "点击重新登录",
        )
    }

    val today = record != null && isSameDay(record.optLong("at", 0L), now)
    val signed = today && record?.optBoolean("signed", false) == true
    val executed = today && record?.optBoolean("executed", false) == true
    val expDelta = record?.takeIf { it.has("exp_delta") }?.optLong("exp_delta")
    val coinDelta = record?.optLong("coin_delta", 0L) ?: 0L
    val tasks = record?.optJSONObject("tasks")
    val error = record?.optString("error")?.takeIf { it.isNotEmpty() }
    // 只有开启的分享任务都结算了，才算「今日已完成」；全关时签到完就算完成。
    val shareDone = enabledShares.all { tasks?.optString(it) == "finish" }

    val badge = when {
        signed -> "已签到"
        today && error != null -> "失败"
        today -> "待签到"
        else -> "未同步"
    }
    val delta = when {
        // 失败原因直接上小组件：桌面扫一眼就知道是不是登录过期了
        executed && !signed && error != null -> "签到失败：${error.take(14)}"
        executed && expDelta != null -> "+$expDelta 经验 · +$coinDelta H 币"
        executed -> "经验 — · +$coinDelta H 币"
        signed && shareDone -> "今日已完成"
        signed -> "已签到 · 分享待完成"
        today -> "今天还没签到"
        else -> "打开 App 同步"
    }
    val next = when {
        !scheduled -> "定时未开启"
        nextAt <= 0L -> "定时已开启 · 尚未排定"
        else -> "下次 ${shortTime(nextAt, now)}"
    }
    val statusText = if (signed) "已签到" else if (today) "待签到" else "未同步"
    val scheduleText = when {
        !scheduled -> "定时未开启"
        nextAt <= 0L -> "尚未排定"
        else -> "下次 ${shortTime(nextAt, now)}"
    }
    // 4×1 只有一行：连续天数比「已签到」更值得看，但只在有两天以上时替换
    val first = if (signed && streak >= 2) "连续 $streak 天" else statusText
    val tone = when {
        signed -> WidgetTone.GOOD
        // 今天的请求真的跑过但没签上，或登录态坏了：桌面上一眼分辨出红
        executed && error != null -> WidgetTone.BAD
        else -> WidgetTone.NORMAL
    }
    return WidgetData(
        line = "$first · $scheduleText",
        badge = badge,
        delta = delta,
        next = next,
        tone = tone,
        status = first,
        schedule = scheduleText,
    )
}

internal fun isSameDay(ms: Long, now: Long): Boolean {
    if (ms <= 0L) return false
    val a = Calendar.getInstance().apply { timeInMillis = ms }
    val b = Calendar.getInstance().apply { timeInMillis = now }
    return a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
        a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
}

internal fun shortTime(ms: Long, now: Long): String {
    val pattern = if (isSameDay(ms, now)) "HH:mm" else "M/d HH:mm"
    return SimpleDateFormat(pattern, Locale.CHINA).format(Date(ms))
}


/* ------------------------------------------------------------------ 多平台看板 */

/** 看板口径下的一个账号快照：只带小组件要用的字段。 */
internal data class WidgetAccount(
    val refId: String,
    val signed: Boolean,
    val failed: Boolean,
    val hasCredentials: Boolean,
    val expired: Boolean,
    val paused: Boolean,
    val nextAt: Long,
    /** 下次执行是哪种排班；见 [com.heybox.checkin.data.NextKind]。 */
    val nextKind: String = com.heybox.checkin.data.NextKind.NONE,
)

/** 多平台小组件的展示数据。 */
internal data class WidgetBoard(
    val status: String,
    val schedule: String,
    val badge: String,
    val delta: String,
    val next: String,
    val action: String,
    val tone: WidgetTone,
    /** 只有一个待执行账号时，按钮直接签它；多个时按钮打开 App。 */
    val runRefId: String? = null,
    /** 正常进度：已完成数 / 有效账号总数；`total == 0` 表示没有可统计的账号。 */
    val done: Int = 0,
    val total: Int = 0,
    /** 要处理的账号数（登录过期或没有凭据）。 */
    val needsLogin: Int = 0,
    /** 今天执行失败、还没签上的账号数。 */
    val failed: Int = 0,
    /** 窄卡片（2×2 右上角）用的短排班文案：只留时间，过长提示收短。 */
    val brief: String = schedule,
)

/**
 * 把所有平台的账号聚合成一块小组件。
 *
 * 不区分平台：只要还有账号没签，就看得出进度；登录过期优先提示。
 */
internal fun describeBoard(
    accounts: List<WidgetAccount>,
    scheduled: Boolean,
    now: Long,
): WidgetBoard {
    val needsLogin = accounts.count { it.expired || !it.hasCredentials }
    val paused = accounts.count { it.paused && it.hasCredentials && !it.expired }
    val active = accounts.filter { it.hasCredentials && !it.expired && !it.paused }
    val total = active.size
    val done = active.count { it.signed }
    val failed = active.count { it.failed && !it.signed }
    val pendingCount = (total - done).coerceAtLeast(0)
    // 最早的那次要连着它的排班种类一起取：不同账号可能一个在排队、一个在重试，
    // 只看时间说不出「下次会发生什么」。
    val earliest = active.filter { it.nextAt > 0L }.minByOrNull { it.nextAt }
    val nextAt = earliest?.nextAt ?: 0L
    val nextKind = earliest?.nextKind ?: com.heybox.checkin.data.NextKind.NONE
    val pending = active.filter { !it.signed }
    // 有账号要登录时按钮文案是「去登录」，点击必须打开 App；
    // 不能挂另一个待执行账号的 runRefId 让它直接去签到。
    val runRefId = if (needsLogin == 0 && pending.size == 1) pending.first().refId else null

    val status = when {
        needsLogin > 0 -> "$needsLogin 个登录过期"
        total == 0 && paused > 0 -> "账号已暂停"
        total == 0 -> "还没有账号"
        pendingCount == 0 -> "今天全部完成"
        else -> "已完成 $done/$total"
    }
    val schedule = when {
        needsLogin > 0 -> "重新登录后继续"
        total == 0 && paused > 0 -> "$paused 个已暂停"
        total == 0 -> "打开 App 添加平台"
        !scheduled -> "定时未开启"
        nextAt <= 0L -> "尚未排定"
        // 闹钟多半被系统清掉了，实话说清楚
        com.heybox.checkin.data.NextKindText.isExpired(nextAt, now) -> "闹钟已过期 · 打开 App 重排"
        else -> "下次 ${shortTime(nextAt, now)} · " +
            com.heybox.checkin.data.NextKindText.describe(nextKind)
    }
    val badge = when {
        needsLogin > 0 -> "待登录"
        total == 0 && paused > 0 -> "已暂停"
        total == 0 -> "无账号"
        pendingCount == 0 -> "已完成"
        else -> "$done/$total"
    }
    val brief = when {
        needsLogin > 0 -> "重新登录"
        total == 0 && paused > 0 -> "$paused 个已暂停"
        total == 0 -> "打开 App 添加平台"
        !scheduled -> "定时未开启"
        nextAt <= 0L -> "尚未排定"
        com.heybox.checkin.data.NextKindText.isExpired(nextAt, now) -> "闹钟已过期"
        else -> "下次 ${shortTime(nextAt, now)}"
    }
    val delta = when {
        needsLogin > 0 -> "$needsLogin 个账号需重登"
        total == 0 && paused > 0 -> "$paused 个账号已暂停"
        total == 0 -> "打开 App 添加平台"
        pendingCount == 0 -> "今天的签到都完成了"
        failed > 0 -> "$failed 个失败，点开看"
        else -> "还有 $pendingCount 个待执行"
    }
    val action = when {
        needsLogin > 0 -> "去登录"
        total == 0 -> "打开盒签"
        pendingCount == 0 -> "已全部完成"
        runRefId != null -> "立即补签"
        else -> "打开执行"
    }
    val tone = when {
        needsLogin > 0 || failed > 0 -> WidgetTone.BAD
        total > 0 && pendingCount == 0 -> WidgetTone.GOOD
        else -> WidgetTone.NORMAL
    }
    return WidgetBoard(
        status = status,
        schedule = schedule,
        badge = badge,
        delta = delta,
        next = schedule,
        action = action,
        tone = tone,
        runRefId = runRefId,
        done = done,
        total = total,
        needsLogin = needsLogin,
        failed = failed,
        brief = brief,
    )
}
