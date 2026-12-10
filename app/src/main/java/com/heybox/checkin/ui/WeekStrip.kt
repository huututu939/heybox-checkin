package com.heybox.checkin.ui

import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.dayKey
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 「最近七天」每一格的状态：完成 / 跳过（当天已由其它入口完成）/ 没有记录。 */
enum class DayState { DONE, SKIPPED, FAILED, NONE }

data class WeekCell(
    val monthDay: String,
    /** 比如「11月」，记录页按月分组用。 */
    val monthLabel: String,
    val weekday: String,
    val state: DayState,
    val today: Boolean,
    val time: String?,
    val executed: Boolean,
    val expDelta: Long?,
    val coinDelta: Long,
    /** 当天的 H 币余额，月度走势用它算增量。 */
    val coin: Long = 0L,
    val batteryDelta: Long?,
    /** 失败时的原因，只有 FAILED 那格会有。 */
    val error: String? = null,
    /** 平台自己的结果摘要（B 站经验、贴吧吧数、网易云成长值）；小黑盒为空。 */
    val summary: String? = null,
    /** 失败分类，见 [com.heybox.checkin.data.FailureKind]。 */
    val errorKind: String? = null,
    /** 签到成功但奖励未入账：服务端没记账，通常是账号被平台限制。 */
    val signUnpaid: Boolean = false,
    /** 月历排版用，月从 1 开始。 */
    val year: Int = 0,
    val month: Int = 0,
    val day: Int = 0,
) {
    /** 「年 * 100 + 月」，月份比较统一用它。 */
    val monthKey: Int get() = year * 100 + month
}

/**
 * 把历史记录摊成最近 [days] 天的格子，按时间正序（最早在前、今天在后）。
 * 纯函数，方便单测：跨天、跳过的判定都在这里。
 */
internal fun weekCells(history: List<RunRecord>, now: Long, days: Int = 7): List<WeekCell> {
    val base = Calendar.getInstance().apply { timeInMillis = now }
    // 落库时按天去重，一天最多一条记录：建一次 dayKey 索引，每格查表而不是扫全量
    // （记录页一年 365 格 × 全量扫描是十几万次 Calendar 分配，进来会明显卡一下）
    val byDay = history.associateBy { dayKey(it.at) }
    val timeFormat = SimpleDateFormat("HH:mm", Locale.CHINA)
    val dayFormat = SimpleDateFormat("M/d", Locale.CHINA)
    val monthFormat = SimpleDateFormat("M月", Locale.CHINA)
    val weekdayFormat = SimpleDateFormat("E", Locale.CHINA)
    val cells = ArrayList<WeekCell>(days)
    for (offset in days - 1 downTo 0) {
        val day = (base.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -offset) }
        val millis = day.timeInMillis
        val record = byDay[dayKey(millis)]
        cells += WeekCell(
            monthDay = dayFormat.format(Date(millis)),
            monthLabel = monthFormat.format(Date(millis)),
            weekday = weekdayFormat.format(Date(millis)).removePrefix("周"),
            state = when {
                record == null -> DayState.NONE
                !record.executed -> DayState.SKIPPED
                record.signed -> DayState.DONE
                else -> DayState.FAILED
            },
            today = offset == 0,
            time = record?.let { timeFormat.format(Date(it.at)) },
            executed = record?.executed == true,
            expDelta = record?.expDelta,
            coinDelta = record?.coinDelta ?: 0,
            coin = record?.coin ?: 0L,
            batteryDelta = record?.batteryDelta,
            error = record?.error,
            summary = record?.summary,
            errorKind = record?.errorKind,
            signUnpaid = record?.signUnpaid == true,
            year = day.get(Calendar.YEAR),
            month = day.get(Calendar.MONTH) + 1,
            day = day.get(Calendar.DAY_OF_MONTH),
        )
    }
    return cells
}

/** 一个自然月在月历里的排版：[cells] 前面补 null 占位，让 1 号落在正确的星期几。 */
internal data class MonthGrid(
    val label: String,
    val year: Int,
    val month: Int,
    val cells: List<WeekCell?>,
) {
    val days: List<WeekCell> get() = cells.filterNotNull()
    val monthKey: Int get() = year * 100 + month
}

/**
 * 把最近 [days] 天按自然月切开，新的月份在前。
 * 前置占位按「周一在第一列」算，和图例表头保持一致。
 */
internal fun monthGrids(history: List<RunRecord>, now: Long, days: Int = 30): List<MonthGrid> {
    val cells = weekCells(history, now, days)
    val thisYear = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR)
    val groups = LinkedHashMap<Int, MutableList<WeekCell>>()
    for (cell in cells) groups.getOrPut(cell.monthKey) { mutableListOf() } += cell
    return groups.values.map { list ->
        val first = list.first()
        MonthGrid(
            label = if (first.year == thisYear) "${first.month}月" else "${first.year}年${first.month}月",
            year = first.year,
            month = first.month,
            cells = List(mondayIndex(first.year, first.month, first.day)) { null } + list,
        )
    }.reversed()
}

/** 星期几在「周一排第一」的七列里占第几格（0 = 周一）。 */
internal fun mondayIndex(year: Int, month: Int, day: Int): Int {
    val calendar = Calendar.getInstance().apply {
        clear()
        set(year, month - 1, day)
    }
    return (calendar.get(Calendar.DAY_OF_WEEK) + 5) % 7
}
