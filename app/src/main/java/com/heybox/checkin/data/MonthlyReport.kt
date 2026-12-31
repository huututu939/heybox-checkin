package com.heybox.checkin.data

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.roundToInt

/** 月报里一个账号的完成情况。 */
internal data class MonthAccount(
    val ref: AccountRef,
    val label: String,
    val platform: Platform,
    val done: Int,
    val skipped: Int,
    val failed: Int,
    val missed: Int,
    val unpaid: Int,
    /** 本月从第一条记录开始算的应执行天数：装 App 之前和未来日期都不算漏。 */
    val expectedDays: Int,
    /** 本月最长的连续完成天数（含「其它入口已完成」）。 */
    val streak: Int,
)

/** 月报里一个平台的汇总。 */
internal data class MonthPlatform(
    val platform: Platform,
    val accounts: Int,
    val done: Int,
    val skipped: Int,
    val failed: Int,
    val missed: Int,
    val unpaid: Int,
    val expected: Int,
)

/** 月报里某一天所有账号的汇总，用来画月历热力。 */
internal data class MonthDay(
    val day: Int,
    val done: Int,
    val skipped: Int,
    val failed: Int,
    val missed: Int,
) {
    val expected: Int get() = done + skipped + failed + missed
}

/**
 * 一个自然月的签到月报。
 *
 * 只统计有记录的账号；第一天有记录之前的日期不算漏跑。
 * `completed = done + skipped`：跳过是「当天已由其它入口完成」，也算签到完成。
 */
internal data class MonthlyReport(
    val year: Int,
    val month: Int,
    val accounts: List<MonthAccount>,
    val platforms: List<MonthPlatform>,
    val days: List<MonthDay>,
) {
    val label: String get() = "${year}年${month}月"
    val done: Int get() = accounts.sumOf { it.done }
    val skipped: Int get() = accounts.sumOf { it.skipped }
    val failed: Int get() = accounts.sumOf { it.failed }
    val missed: Int get() = accounts.sumOf { it.missed }
    val unpaid: Int get() = accounts.sumOf { it.unpaid }
    val completed: Int get() = done + skipped
    val expected: Int get() = accounts.sumOf { it.expectedDays }
    val rate: Int get() = if (expected == 0) 0 else (completed * 100f / expected).roundToInt()
    val bestStreak: Pair<String, Int>? get() = accounts
        .filter { it.streak > 0 }
        .maxByOrNull { it.streak }
        ?.let { it.label to it.streak }
    val isEmpty: Boolean get() = accounts.isEmpty()
}

/**
 * 生成 [year] 年 [month] 月的月报。
 *
 * @param now 当前时刻：当月只统计到今天，过去月份统计整月。
 */
internal fun buildMonthlyReport(
    accounts: List<AccountEntry>,
    histories: Map<AccountRef, List<RunRecord>>,
    year: Int,
    month: Int,
    now: Long = System.currentTimeMillis(),
): MonthlyReport {
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val monthStart = LocalDate.of(year, month, 1)
    val monthEnd = monthStart.withDayOfMonth(monthStart.lengthOfMonth())
    val lastDay = minOf(monthEnd, today)
    if (lastDay < monthStart) {
        return MonthlyReport(year, month, emptyList(), emptyList(), emptyList())
    }
    val dayStats = Array(lastDay.dayOfMonth) { MonthDay(it + 1, 0, 0, 0, 0) }
    val reportAccounts = accounts.filter { it.platform != Platform.CUSTOM }
    val monthAccounts = reportAccounts.mapNotNull { entry ->
        val monthRecords = histories[entry.ref].orEmpty()
            .filter {
                val date = it.at.toLocalDate(zone)
                date.year == year && date.monthValue == month && date <= lastDay
            }
            .sortedBy { it.at }
        if (monthRecords.isEmpty()) return@mapNotNull null
        val firstDay = monthRecords.first().at.toLocalDate(zone)
        val start = maxOf(monthStart, firstDay)
        val byDay = monthRecords.associateBy { it.at.toLocalDate(zone).dayOfMonth }
        var done = 0
        var skipped = 0
        var failed = 0
        var missed = 0
        var unpaid = 0
        var streak = 0
        var best = 0
        for (day in start.dayOfMonth..lastDay.dayOfMonth) {
            val record = byDay[day]
            val stats = dayStats[day - 1]
            when {
                record == null -> {
                    missed++
                    streak = 0
                    dayStats[day - 1] = stats.copy(missed = stats.missed + 1)
                }

                !record.executed -> {
                    skipped++
                    streak++
                    best = maxOf(best, streak)
                    dayStats[day - 1] = stats.copy(skipped = stats.skipped + 1)
                }

                record.signed -> {
                    done++
                    streak++
                    best = maxOf(best, streak)
                    if (record.signUnpaid) unpaid++
                    dayStats[day - 1] = stats.copy(done = stats.done + 1)
                }

                else -> {
                    failed++
                    streak = 0
                    dayStats[day - 1] = stats.copy(failed = stats.failed + 1)
                }
            }
        }
        val expectedDays = (lastDay.dayOfMonth - start.dayOfMonth + 1).coerceAtLeast(0)
        MonthAccount(
            ref = entry.ref,
            label = entry.label,
            platform = entry.platform,
            done = done,
            skipped = skipped,
            failed = failed,
            missed = missed,
            unpaid = unpaid,
            expectedDays = expectedDays,
            streak = best,
        )
    }
    val platforms = Platform.entries.filter { it != Platform.CUSTOM }.mapNotNull { platform ->
        val rows = monthAccounts.filter { it.platform == platform }
        if (rows.isEmpty()) return@mapNotNull null
        MonthPlatform(
            platform = platform,
            accounts = rows.size,
            done = rows.sumOf { it.done },
            skipped = rows.sumOf { it.skipped },
            failed = rows.sumOf { it.failed },
            missed = rows.sumOf { it.missed },
            unpaid = rows.sumOf { it.unpaid },
            expected = rows.sumOf { it.expectedDays },
        )
    }
    // 未来日期不生成格子：当月只画到今天，过去月份画满整月
    return MonthlyReport(year, month, monthAccounts, platforms, dayStats.toList())
}

/** 月报的群机器人文本。只放汇总，不带账号名。 */
internal fun monthlyReportMessage(report: MonthlyReport): PushMessage {
    val best = report.bestStreak
    return PushMessage(
        title = "盒签 · ${report.label}月报",
        success = report.failed == 0 && report.missed == 0,
        lines = buildList {
            add("完成 ${report.rate}% · 共签到 ${report.completed} 次")
            add("${report.accounts.size} 个账号 · 失败 ${report.failed} 次 · 漏跑 ${report.missed} 天")
            if (report.unpaid > 0) add("奖励对账：未到账 ${report.unpaid} 天")
            best?.let { add("最长连续：${it.first} ${it.second} 天") }
        },
        hint = null,
        time = System.currentTimeMillis(),
    )
}

/** 月报页可选的月份：从当前月往前 [count] 个月，新的在前。 */
internal fun reportMonths(now: Long = System.currentTimeMillis(), count: Int = 12): List<YearMonth> {
    val current = YearMonth.from(Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate())
    return (0 until count).map { current.minusMonths(it.toLong()) }
}

private fun Long.toLocalDate(zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(this).atZone(zone).toLocalDate()
