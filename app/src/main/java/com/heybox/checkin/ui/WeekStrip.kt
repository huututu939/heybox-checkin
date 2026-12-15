package com.heybox.checkin.ui

import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.dayKey
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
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
    /**
     * 这个账号是哪个平台的。
     *
     * 奖励的口径按平台来：同一个 `signed`，米游社是「角色」、库街区是「游戏」、
     * 微博是「超话」——所以渲染明细时必须知道平台。
     */
    val platform: Platform = Platform.HEYBOX,
    /**
     * 平台自己的当日收益（key 由平台定义：exp / coin / forums …）。
     *
     * 小黑盒的收益走顶层三个 delta，这里是空的。
     */
    val rewards: Map<String, Long> = emptyMap(),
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
    val base = LocalDateTime.ofInstant(Instant.ofEpochMilli(now), LocalZone)
    return weekCellsFrom(history, base.toLocalDate().minusDays((days - 1).toLong()), days, base)
}

/**
 * 从 [start] 开始摊 [count] 天，最后一天算「今天」。
 *
 * 单独拆出来是为了「本月完成」那种只要当月的情况：
 * 以前摊满 365 天再过滤出当月，十几个账号就是一万多格白算。
 */
internal fun weekCellsFrom(
    history: List<RunRecord>,
    start: LocalDate,
    count: Int,
    base: LocalDateTime = start.atStartOfDay(),
): List<WeekCell> {
    // 落库时按天去重，一天最多一条记录：建一次 dayKey 索引，每格查表而不是扫全量
    // （记录页一年 365 格 × 全量扫描是十几万次 Calendar 分配，进来会明显卡一下）
    val byDay = history.associateBy { dayKey(it.at) }
    val cells = ArrayList<WeekCell>(count)
    val timeOfDay = base.toLocalTime()
    for (offset in count - 1 downTo 0) {
        // 减天数用 java.time：以前是 clone 一个 Calendar 再 add，
        // 一年 365 格就是 365 个 Calendar + 4 个 SimpleDateFormat
        // 循环是从最老的一天走到今天（offset 递减），所以这里是 count-1-offset
        val dateTime = LocalDateTime.of(start.plusDays((count - 1 - offset).toLong()), timeOfDay)
        val millis = dateTime.atZone(LocalZone).toInstant().toEpochMilli()
        val record = byDay[dayKey(millis)]
        cells += WeekCell(
            monthDay = FmtMonthDay.format(dateTime),
            monthLabel = FmtMonth.format(dateTime),
            weekday = FmtWeekday.format(dateTime).removePrefix("周"),
            state = when {
                record == null -> DayState.NONE
                !record.executed -> DayState.SKIPPED
                record.signed -> DayState.DONE
                else -> DayState.FAILED
            },
            today = offset == 0,
            time = record?.let { FmtClock.format(LocalDateTime.ofInstant(Instant.ofEpochMilli(it.at), LocalZone)) },
            executed = record?.executed == true,
            expDelta = record?.expDelta,
            coinDelta = record?.coinDelta ?: 0,
            coin = record?.coin ?: 0L,
            batteryDelta = record?.batteryDelta,
            error = record?.error,
            summary = record?.summary,
            errorKind = record?.errorKind,
            signUnpaid = record?.signUnpaid == true,
            platform = Platform.fromId(record?.platform),
            rewards = record?.rewards.orEmpty(),
            year = dateTime.year,
            month = dateTime.monthValue,
            day = dateTime.dayOfMonth,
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
    val thisYear = LocalDateTime.ofInstant(Instant.ofEpochMilli(now), LocalZone).year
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
internal fun mondayIndex(year: Int, month: Int, day: Int): Int =
    LocalDate.of(year, month, day).dayOfWeek.value - 1
