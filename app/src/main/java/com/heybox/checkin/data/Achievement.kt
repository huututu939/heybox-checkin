package com.heybox.checkin.data

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.max

/** 成就分组。顺序就是界面上的分组顺序。 */
internal enum class AchievementGroup(val label: String) {
    PERSIST("坚持"),
    PERFECT("圆满"),
    EXPLORE("探索"),
    HARVEST("收获"),
    FUN("奇趣"),
    SECRET("彩蛋"),
}

/** 稀有度：决定勋章材质与卡面装饰，排序从低到高。 */
internal enum class AchievementRarity(val label: String) {
    COMMON("普通"),
    RARE("稀有"),
    EPIC("史诗"),
    LEGEND("传说"),
}

/** 勋章里的手绘图形。UI 层用 Canvas 按这个名字画线稿。 */
internal enum class AchievementGlyph {
    SEED, SPROUT, CALENDAR, MOUNTAIN, CROWN, FLAME, BOLT, LOOP, MEDAL,
    CHECK_RING, STAMP, SHIELD, CALENDAR_CHECK, FULL_MOON, PILLAR,
    COMPASS, GLOBE, MAP, FLAG, RINGS, TWO, GRID,
    GIFT, BASKET, COINS, SPARK, BASKET_TWO,
    FIREWORK, CALENDAR_STAR, FLAG_TWO, MOON, SUN, CONSTELLATION,
    STEPS, TWIN_MOONS, TRAIL, UMBRELLA, DIAMOND, CASTLE, EIGHT, ANCHOR, WORLD,
    CANDY, CHEST, TROPHY, PALM, CALENDAR_ONE, TRAIN, BOWL, FINGER, BRIEFCASE,
    ROCKET, BUS, KOI, HEART, LEAVES, RAIN, JOKER, HEART_V, BALLOON, TERMINAL,
    BAG, CLOCK, STOPWATCH, CAMPFIRE, PILLOW,
}

internal data class AchievementDef(
    val id: String,
    val group: AchievementGroup,
    val title: String,
    val description: String,
    val target: Int,
    val glyph: AchievementGlyph,
    val hidden: Boolean = false,
    /** 隐藏成就解锁前给的一句谜语；为空时只显示「隐藏成就」。 */
    val hint: String? = null,
    val rarity: AchievementRarity = AchievementRarity.COMMON,
)

/** 成就判定的纯事实表。所有界面只读这里，不再各自扫一遍历史。 */
internal data class AchievementFacts(
    val accountCount: Int,
    val signedDays: Set<Int>,
    val currentStreak: Int,
    val longestStreak: Int,
    val perfectDays: Set<Int>,
    val longestPerfectStreak: Int,
    val zeroFailureDays: Set<Int>,
    val longestZeroFailureStreak: Int,
    val fullMonths: Set<Int>,
    val zeroFailureMonths: Set<Int>,
    val platforms: Set<String>,
    val dualPlatforms: Set<String>,
    val rewardDays: Set<Int>,
    val maxRewardPlatformsPerDay: Int,
    val rewardAllDays: Set<Int>,
    val maxSuccessAccountsPerDay: Int,
    val signedHours: Set<Int>,
    val maxSignedPlatformsPerDay: Int = 0,
    val maxPlatformSignedDays: Int = 0,
    val longestRewardStreak: Int = 0,
    val rewardPlatformCount: Int = 0,
    val weekendSignedDays: Int = 0,
    val anyMonthStart: Boolean = false,
    val anyMonthEndLate: Boolean = false,
    val commuteSignCount: Int = 0,
    val lunchSignCount: Int = 0,
    val longestWeekdayStreak: Int = 0,
    val restartedAfterBreak: Boolean = false,
    val maxSeasonQuarters: Int = 0,
    val monthAllPlatforms: Boolean = false,
    val minuteWithinFive: Boolean = false,
    val newYearEveLate: Boolean = false,
    val weekendMorningSignCount: Int = 0,
    val slipCount: Int = 0,
    val comebackCount: Int = 0,
)

internal data class AchievementState(
    val def: AchievementDef,
    val progress: Int,
    val unlocked: Boolean,
    /** 已知的解锁时刻；升级后首次回溯时可能为空，由 Store 补写检测时刻。 */
    val achievedAt: Long?,
)

internal data class AchievementSnapshot(
    val states: List<AchievementState>,
    val facts: AchievementFacts,
) {
    val unlockedCount: Int get() = states.count { it.unlocked }
}

/**
 * 66 个成就的静态定义（旧 33 条 id/条件不变；新 33 条见 2.0 清单）。
 *
 * id 一经上线就不能改：它是存储和迁移包里的主键。
 */
internal val ACHIEVEMENTS: List<AchievementDef> = listOf(
    // 坚持 12
    AchievementDef("first", AchievementGroup.PERSIST, "初次签到", "完成第 1 天签到", 1, AchievementGlyph.SEED, rarity = AchievementRarity.COMMON),
    AchievementDef("days3", AchievementGroup.PERSIST, "小试牛刀", "累计签到 3 天", 3, AchievementGlyph.STEPS, rarity = AchievementRarity.COMMON),
    AchievementDef("days7", AchievementGroup.PERSIST, "小有恒心", "累计签到 7 天", 7, AchievementGlyph.SPROUT, rarity = AchievementRarity.COMMON),
    AchievementDef("days30", AchievementGroup.PERSIST, "渐入佳境", "累计签到 30 天", 30, AchievementGlyph.CALENDAR, rarity = AchievementRarity.RARE),
    AchievementDef("days60", AchievementGroup.PERSIST, "双月不辍", "累计签到 60 天", 60, AchievementGlyph.TWIN_MOONS, rarity = AchievementRarity.RARE),
    AchievementDef("days100", AchievementGroup.PERSIST, "百日不辍", "累计签到 100 天", 100, AchievementGlyph.MOUNTAIN, rarity = AchievementRarity.EPIC),
    AchievementDef("days200", AchievementGroup.PERSIST, "长跑选手", "累计签到 200 天", 200, AchievementGlyph.TRAIL, rarity = AchievementRarity.EPIC),
    AchievementDef("days365", AchievementGroup.PERSIST, "全年无休", "累计签到 365 天", 365, AchievementGlyph.CROWN, rarity = AchievementRarity.LEGEND),
    AchievementDef("streak7", AchievementGroup.PERSIST, "一周不断", "连续签到 7 天", 7, AchievementGlyph.FLAME, rarity = AchievementRarity.RARE),
    AchievementDef("streak15", AchievementGroup.PERSIST, "半月坚持", "连续签到 15 天", 15, AchievementGlyph.BOLT, rarity = AchievementRarity.RARE),
    AchievementDef("streak30", AchievementGroup.PERSIST, "月度常客", "连续签到 30 天", 30, AchievementGlyph.LOOP, rarity = AchievementRarity.EPIC),
    AchievementDef("streak100", AchievementGroup.PERSIST, "百日成钢", "连续签到 100 天", 100, AchievementGlyph.MEDAL, rarity = AchievementRarity.LEGEND),

    // 圆满 9
    AchievementDef("perfect1", AchievementGroup.PERFECT, "全员通过", "某天跑过的账号全部签到成功（至少 2 个）", 1, AchievementGlyph.CHECK_RING, rarity = AchievementRarity.COMMON),
    AchievementDef("steady7", AchievementGroup.PERFECT, "稳字当头", "连续 7 天没有失败记录", 7, AchievementGlyph.UMBRELLA, rarity = AchievementRarity.COMMON),
    AchievementDef("perfect3", AchievementGroup.PERFECT, "整整齐齐", "连续 3 天全员通过", 3, AchievementGlyph.STAMP, rarity = AchievementRarity.RARE),
    AchievementDef("perfect7", AchievementGroup.PERFECT, "完美一周", "连续 7 天全员通过", 7, AchievementGlyph.SHIELD, rarity = AchievementRarity.EPIC),
    AchievementDef("zeroMonth", AchievementGroup.PERFECT, "零故障月", "一个完整自然月没有失败记录", 1, AchievementGlyph.CALENDAR_CHECK, rarity = AchievementRarity.EPIC),
    AchievementDef("steady30", AchievementGroup.PERFECT, "稳如磐石", "连续 30 天没有失败记录", 30, AchievementGlyph.PILLAR, rarity = AchievementRarity.EPIC),
    AchievementDef("fullMonth", AchievementGroup.PERFECT, "月度全勤", "一个完整自然月每天都有签到成功", 1, AchievementGlyph.FULL_MOON, rarity = AchievementRarity.EPIC),
    AchievementDef("perfect30", AchievementGroup.PERFECT, "完美一月", "连续 30 天全员通过", 30, AchievementGlyph.DIAMOND, rarity = AchievementRarity.LEGEND),
    AchievementDef("zero100", AchievementGroup.PERFECT, "百日零故障", "连续 100 天没有失败记录", 100, AchievementGlyph.CASTLE, rarity = AchievementRarity.LEGEND),

    // 探索 10
    AchievementDef("plat3", AchievementGroup.EXPLORE, "三足鼎立", "在 3 个不同平台签到成功", 3, AchievementGlyph.COMPASS, rarity = AchievementRarity.COMMON),
    AchievementDef("plat5", AchievementGroup.EXPLORE, "五湖四海", "在 5 个不同平台签到成功", 5, AchievementGlyph.GLOBE, rarity = AchievementRarity.RARE),
    AchievementDef("dual", AchievementGroup.EXPLORE, "双持玩家", "同一平台的两个账号同一天都签到成功", 1, AchievementGlyph.TWO, rarity = AchievementRarity.RARE),
    AchievementDef("oneDay8", AchievementGroup.EXPLORE, "一日八仙", "同一天在 8 个不同平台签到成功", 8, AchievementGlyph.EIGHT, rarity = AchievementRarity.RARE),
    AchievementDef("plat10", AchievementGroup.EXPLORE, "十全十美", "在 10 个不同平台签到成功", 10, AchievementGlyph.MAP, rarity = AchievementRarity.EPIC),
    AchievementDef("plat15", AchievementGroup.EXPLORE, "十八般武艺", "在 15 个不同平台签到成功", 15, AchievementGlyph.FLAG, rarity = AchievementRarity.EPIC),
    AchievementDef("platform100", AchievementGroup.EXPLORE, "平台钉子户", "同一平台累计签到 100 天", 100, AchievementGlyph.ANCHOR, rarity = AchievementRarity.EPIC),
    AchievementDef("plat18", AchievementGroup.EXPLORE, "全家福", "在全部 18 个平台签到成功", 18, AchievementGlyph.RINGS, rarity = AchievementRarity.LEGEND),
    AchievementDef("fullslots", AchievementGroup.EXPLORE, "满编", "账号槽位达到 36 个", 36, AchievementGlyph.GRID, rarity = AchievementRarity.LEGEND),
    AchievementDef("dayAll18", AchievementGroup.EXPLORE, "全平台一日游", "同一天在全部 18 个平台签到成功", 18, AchievementGlyph.WORLD, rarity = AchievementRarity.LEGEND),

    // 收获 8
    AchievementDef("firstReward", AchievementGroup.HARVEST, "第一桶金", "第一次拿到签到奖励", 1, AchievementGlyph.GIFT, rarity = AchievementRarity.COMMON),
    AchievementDef("reward30", AchievementGroup.HARVEST, "小有收获", "累计 30 天有签到奖励", 30, AchievementGlyph.BASKET, rarity = AchievementRarity.RARE),
    AchievementDef("reward5day", AchievementGroup.HARVEST, "五福临门", "单日 5 个不同平台都有奖励", 5, AchievementGlyph.SPARK, rarity = AchievementRarity.RARE),
    AchievementDef("reward7streak", AchievementGroup.HARVEST, "天天有糖", "连续 7 天有签到奖励", 7, AchievementGlyph.CANDY, rarity = AchievementRarity.RARE),
    AchievementDef("reward100", AchievementGroup.HARVEST, "盆满钵满", "累计 100 天有签到奖励", 100, AchievementGlyph.COINS, rarity = AchievementRarity.EPIC),
    AchievementDef("rewardAll", AchievementGroup.HARVEST, "满载而归", "单日跑过的账号都有奖励（至少 2 个）", 1, AchievementGlyph.BASKET_TWO, rarity = AchievementRarity.EPIC),
    AchievementDef("reward10day", AchievementGroup.HARVEST, "十全大补", "单日 10 个不同平台都有奖励", 10, AchievementGlyph.CHEST, rarity = AchievementRarity.EPIC),
    AchievementDef("rewardAll18", AchievementGroup.HARVEST, "全平台薅遍", "13 个会发奖励的平台各拿过至少一次签到奖励", 13, AchievementGlyph.TROPHY, rarity = AchievementRarity.LEGEND),

    // 奇趣 12
    AchievementDef("weekendWarrior", AchievementGroup.FUN, "周末不打烊", "累计 10 个周六或周日签到成功", 10, AchievementGlyph.PALM, rarity = AchievementRarity.COMMON),
    AchievementDef("monthStart", AchievementGroup.FUN, "月初开门红", "任意自然月 1 号签到成功", 1, AchievementGlyph.CALENDAR_ONE, rarity = AchievementRarity.COMMON),
    AchievementDef("commuter", AchievementGroup.FUN, "通勤打卡人", "累计 7 次在 07:00–08:59 完成签到", 7, AchievementGlyph.TRAIN, rarity = AchievementRarity.COMMON),
    AchievementDef("lunchBreak", AchievementGroup.FUN, "午休摸鱼", "累计 5 次在 12:00–13:59 完成签到", 5, AchievementGlyph.BOWL, rarity = AchievementRarity.COMMON),
    AchievementDef("slipOnce", AchievementGroup.FUN, "手滑一下", "同一天对已签到的账号再手动执行一次", 1, AchievementGlyph.FINGER, rarity = AchievementRarity.COMMON),
    AchievementDef("weekdayFive", AchievementGroup.FUN, "工作日五连", "连续 5 个工作日签到成功", 5, AchievementGlyph.BRIEFCASE, rarity = AchievementRarity.RARE),
    AchievementDef("monthEnd", AchievementGroup.FUN, "月底冲刺", "某月最后一天 20:00 后签到成功", 1, AchievementGlyph.ROCKET, rarity = AchievementRarity.RARE),
    AchievementDef("lastBus", AchievementGroup.FUN, "末班车", "23:00–23:59 完成一次签到", 1, AchievementGlyph.BUS, rarity = AchievementRarity.RARE),
    AchievementDef("comeback", AchievementGroup.FUN, "反向锦鲤", "同一天先失败、随后补签成功累计 3 次", 3, AchievementGlyph.KOI, rarity = AchievementRarity.RARE),
    AchievementDef("restThenBack", AchievementGroup.FUN, "满血复活", "停签至少 7 天后，重新连续签到 7 天", 1, AchievementGlyph.HEART, rarity = AchievementRarity.RARE),
    AchievementDef("season4", AchievementGroup.FUN, "四季选手", "春夏秋冬四个季度各有累计 10 天签到成功", 4, AchievementGlyph.LEAVES, rarity = AchievementRarity.EPIC),
    AchievementDef("monthAllPlatforms", AchievementGroup.FUN, "月月雨露", "同一个自然月内 18 个平台都至少签到成功 1 天", 1, AchievementGlyph.RAIN, rarity = AchievementRarity.EPIC),

    // 彩蛋 15
    AchievementDef("newYear", AchievementGroup.SECRET, "新年第一签", "1 月 1 日签到成功", 1, AchievementGlyph.FIREWORK, rarity = AchievementRarity.RARE),
    AchievementDef("leap", AchievementGroup.SECRET, "闰日", "2 月 29 日签到成功", 1, AchievementGlyph.CALENDAR_STAR, rarity = AchievementRarity.LEGEND),
    AchievementDef("yearEnd", AchievementGroup.SECRET, "圆满收官", "12 月 31 日签到成功", 1, AchievementGlyph.FLAG_TWO, rarity = AchievementRarity.RARE),
    AchievementDef("nightOwl", AchievementGroup.SECRET, "夜猫子", "凌晨 0–5 点完成一次签到", 1, AchievementGlyph.MOON, rarity = AchievementRarity.COMMON),
    AchievementDef("earlyBird", AchievementGroup.SECRET, "早起的鸟", "早上 5–7 点完成一次签到", 1, AchievementGlyph.SUN, rarity = AchievementRarity.COMMON),
    AchievementDef("all36", AchievementGroup.SECRET, "三十六星", "同一天 36 个账号全部签到成功", 1, AchievementGlyph.CONSTELLATION, hidden = true, rarity = AchievementRarity.LEGEND),
    AchievementDef("aprilFool", AchievementGroup.SECRET, "认真你就输了", "4 月 1 日签到成功", 1, AchievementGlyph.JOKER, rarity = AchievementRarity.RARE),
    AchievementDef("valentine", AchievementGroup.SECRET, "今天有点甜", "2 月 14 日或 5 月 20 日签到成功", 1, AchievementGlyph.HEART_V, rarity = AchievementRarity.RARE),
    AchievementDef("childrenDay", AchievementGroup.SECRET, "童心未泯", "6 月 1 日签到成功", 1, AchievementGlyph.BALLOON, rarity = AchievementRarity.RARE),
    AchievementDef("programmerDay", AchievementGroup.SECRET, "1024 快乐", "10 月 24 日签到成功", 1, AchievementGlyph.TERMINAL, rarity = AchievementRarity.RARE),
    AchievementDef("double11", AchievementGroup.SECRET, "今天不剁手", "11 月 11 日签到成功", 1, AchievementGlyph.BAG, rarity = AchievementRarity.RARE),
    AchievementDef("midnight", AchievementGroup.SECRET, "午夜钟声", "00:00–00:59 完成签到", 1, AchievementGlyph.CLOCK, hidden = true, hint = "指针合拢的那一刻，你还没睡", rarity = AchievementRarity.RARE),
    AchievementDef("minute5", AchievementGroup.SECRET, "刚刚好", "任意整点后 5 分钟内完成签到", 1, AchievementGlyph.STOPWATCH, hidden = true, rarity = AchievementRarity.RARE),
    AchievementDef("newYearEve", AchievementGroup.SECRET, "跨年守夜", "12 月 31 日 21:00 后签到成功", 1, AchievementGlyph.CAMPFIRE, hidden = true, hint = "旧年的最后一章，从傍晚开始", rarity = AchievementRarity.EPIC),
    AchievementDef("quietMorning", AchievementGroup.SECRET, "周末懒觉", "周六或周日 10:00–12:00 完成签到累计 3 次", 3, AchievementGlyph.PILLOW, hidden = true, hint = "周末的闹钟可以晚一点", rarity = AchievementRarity.COMMON),
)

/** 成功口径与 `Streak.kt` 保持一致：真签上了，或当天已由别的入口完成。 */
internal fun RunRecord.isAchievementSuccess(): Boolean = signed || !executed

/** 限流是「这一轮打得太密」，不是账号坏了；计算失败类成就时排除。 */
internal fun RunRecord.isAchievementFailure(): Boolean =
    executed && !signed && errorKind != FailureKind.RATE_LIMIT.key

/** 只把真正拿到手的增量算奖励；平台上报的连签天数/角色数/余额等不是奖励。 */
internal fun RunRecord.hasAchievementReward(): Boolean {
    if (coinDelta > 0L || (expDelta ?: 0L) > 0L || (batteryDelta ?: 0L) > 0L) return true
    val gains = platformGainKeys(Platform.fromId(platform))
    return rewards.any { (key, value) -> value > 0L && key in gains }
}

/** 一个 dayKey（yyyyMMdd）→ 本地日期。 */
private fun dayKeyDate(key: Int): LocalDate =
    LocalDate.of(key / 10000, (key / 100) % 100, key % 100)

private fun dateKey(date: LocalDate): Int =
    date.year * 10000 + date.monthValue * 100 + date.dayOfMonth

private fun LocalDate.isWeekend(): Boolean =
    dayOfWeek == DayOfWeek.SATURDAY || dayOfWeek == DayOfWeek.SUNDAY

/** 从某个日期集合里找最长连续天数。 */
private fun longestRun(days: Set<Int>): Int {
    if (days.isEmpty()) return 0
    val sorted = days.sorted()
    var best = 1
    var run = 1
    for (i in 1 until sorted.size) {
        val prev = sorted[i - 1]
        val cur = sorted[i]
        if (cur == dateKey(dayKeyDate(prev).plusDays(1))) {
            run++
            best = max(best, run)
        } else if (cur != prev) {
            run = 1
        }
    }
    return best
}

/** 从今天/昨天往回数的连续天数；今天还没记录不算断。 */
private fun currentRun(days: Set<Int>, today: LocalDate): Int {
    var cursor = if (days.contains(dateKey(today))) today else today.minusDays(1)
    var run = 0
    while (days.contains(dateKey(cursor))) {
        run++
        cursor = cursor.minusDays(1)
    }
    return run
}

/** 连续工作日：周末不计入，也不会把周五到周一打断。 */
private fun longestWeekdayRun(days: Set<Int>): Int {
    if (days.isEmpty()) return 0
    val dates = days.map(::dayKeyDate).sorted()
    var best = 0
    var run = 0
    var prev: LocalDate? = null
    for (date in dates) {
        if (date.isWeekend()) continue
        val expected = prev?.let { p ->
            if (p.dayOfWeek == DayOfWeek.FRIDAY) p.plusDays(3) else p.plusDays(1)
        }
        run = if (expected != null && date == expected) run + 1 else 1
        best = max(best, run)
        prev = date
    }
    return best
}

/** 停签至少 7 天（中间空了 7 个完整日）之后，重新连签 7 天。 */
private fun restartedAfterBreak(days: Set<Int>): Boolean {
    if (days.isEmpty()) return false
    val dates = days.map(::dayKeyDate).sorted()
    var prev: LocalDate? = null
    var run = 0
    var gapBefore = 0
    for (date in dates) {
        val gap = prev?.let { ChronoUnit.DAYS.between(it, date).toInt() } ?: 0
        if (prev != null && gap == 1) {
            run++
        } else {
            run = 1
            gapBefore = if (prev == null) 0 else gap
        }
        if (run >= 7 && gapBefore >= 8) return true
        prev = date
    }
    return false
}

/** 同一年里「四个季度各至少签到 10 天」最多达标了几个季度。 */
private fun maxSeasonQuarters(days: Set<Int>): Int {
    if (days.isEmpty()) return 0
    val byYear = mutableMapOf<Int, MutableMap<Int, Int>>()
    days.forEach { key ->
        val date = dayKeyDate(key)
        val quarter = (date.monthValue - 1) / 3
        val quarters = byYear.getOrPut(date.year) { mutableMapOf() }
        quarters[quarter] = (quarters[quarter] ?: 0) + 1
    }
    return byYear.values.maxOfOrNull { quarters ->
        (0..3).count { (quarters[it] ?: 0) >= 10 }
    } ?: 0
}

/**
 * 把一年的历史压成成就需要的事实。
 *
 * 所有「当天」的判断都按设备本地日期；`RunRecord.at` 是归属时刻，
 * 跟签到服务里的 `runDay` 口径一致。
 */
internal fun buildAchievementFacts(
    accounts: List<AccountEntry>,
    histories: Map<AccountRef, List<RunRecord>>,
    now: Long = System.currentTimeMillis(),
    counters: Map<String, Int> = emptyMap(),
): AchievementFacts {
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val byDay = LinkedHashMap<Int, MutableList<Pair<AccountRef, RunRecord>>>()
    val signedDays = linkedSetOf<Int>()
    val signedHours = linkedSetOf<Int>()
    val perfectDays = linkedSetOf<Int>()
    val zeroFailureDays = linkedSetOf<Int>()
    val rewardDays = linkedSetOf<Int>()
    val rewardPlatformsByDay = mutableMapOf<Int, MutableSet<String>>()
    val rewardAccountsByDay = mutableMapOf<Int, MutableSet<AccountRef>>()
    val accountsByDay = mutableMapOf<Int, MutableSet<AccountRef>>()
    val successAccountsByDay = mutableMapOf<Int, MutableSet<AccountRef>>()
    val signedPlatformsByDay = mutableMapOf<Int, MutableSet<String>>()
    val platformSignedDays = mutableMapOf<String, MutableSet<Int>>()
    val monthPlatforms = mutableMapOf<Int, MutableSet<String>>()
    val rewardPlatforms = linkedSetOf<String>()
    val platforms = linkedSetOf<String>()
    val dualPlatforms = linkedSetOf<String>()
    var anyMonthStart = false
    var anyMonthEndLate = false
    var commuteSignCount = 0
    var lunchSignCount = 0
    var minuteWithinFive = false
    var newYearEveLate = false
    var weekendMorningSignCount = 0

    histories.forEach { (ref, records) ->
        records.forEach { record ->
            val key = dayKey(record.at)
            byDay.getOrPut(key) { mutableListOf() }.add(ref to record)
            accountsByDay.getOrPut(key) { mutableSetOf() }.add(ref)
            if (record.isAchievementSuccess()) {
                val time = Instant.ofEpochMilli(record.at).atZone(zone)
                val date = time.toLocalDate()
                val hour = time.hour
                val platformId = Platform.fromId(record.platform).id
                val custom = Platform.fromId(record.platform) == Platform.CUSTOM
                signedDays += key
                signedHours += hour
                successAccountsByDay.getOrPut(key) { mutableSetOf() }.add(ref)
                if (!custom) {
                    platforms += platformId
                    signedPlatformsByDay.getOrPut(key) { mutableSetOf() } += platformId
                    platformSignedDays.getOrPut(platformId) { mutableSetOf() } += key
                    monthPlatforms.getOrPut(date.year * 100 + date.monthValue) { mutableSetOf() } += platformId
                }
                if (hour in 7..8) commuteSignCount++
                if (hour in 12..13) lunchSignCount++
                if (time.minute in 0..4) minuteWithinFive = true
                if (date.monthValue == 12 && date.dayOfMonth == 31 && hour >= 21) newYearEveLate = true
                if (date.isWeekend() && hour in 10..11) weekendMorningSignCount++
                if (date.dayOfMonth == 1) anyMonthStart = true
                if (date.dayOfMonth == date.lengthOfMonth() && hour >= 20) anyMonthEndLate = true
            }
            if (record.hasAchievementReward()) {
                val platformId = Platform.fromId(record.platform).id
                rewardDays += key
                rewardPlatformsByDay.getOrPut(key) { mutableSetOf() } += platformId
                rewardAccountsByDay.getOrPut(key) { mutableSetOf() } += ref
                rewardPlatforms += platformId
            }
        }
    }

    byDay.forEach { (key, records) ->
        val successes = records.filter { it.second.isAchievementSuccess() }
        if (records.size >= 2 && successes.size == records.size) perfectDays += key
        if (records.isNotEmpty() && records.none { it.second.isAchievementFailure() }) zeroFailureDays += key
        val byPlatform = successes
            .filter { Platform.fromId(it.second.platform) != Platform.CUSTOM }
            .groupBy { Platform.fromId(it.second.platform).id }
            .mapValues { (_, list) -> list.map { it.first }.distinct().size }
        if (byPlatform.any { it.value >= 2 }) dualPlatforms += byPlatform.filterValues { it >= 2 }.keys
    }

    val firstDate = byDay.keys.minOrNull()?.let(::dayKeyDate)
    val lastDate = byDay.keys.maxOrNull()?.let(::dayKeyDate)
    val fullMonths = linkedSetOf<Int>()
    val zeroFailureMonths = linkedSetOf<Int>()
    if (firstDate != null && lastDate != null) {
        var month = YearMonth.from(firstDate)
        val lastMonth = YearMonth.from(lastDate)
        while (month <= lastMonth) {
            val start = month.atDay(1)
            val end = month.atEndOfMonth()
            if (start >= firstDate && end <= today) {
                val monthKey = month.year * 100 + month.monthValue
                var allSigned = true
                var allZeroFailure = true
                var d = start
                while (d <= end) {
                    val key = dateKey(d)
                    if (key !in signedDays) allSigned = false
                    if (key !in zeroFailureDays) allZeroFailure = false
                    d = d.plusDays(1)
                }
                if (allSigned) fullMonths += monthKey
                if (allZeroFailure) zeroFailureMonths += monthKey
            }
            month = month.plusMonths(1)
        }
    }

    val rewardAllDays = linkedSetOf<Int>()
    accountsByDay.forEach { (key, refs) ->
        if (refs.size >= 2 && (rewardAccountsByDay[key]?.size ?: 0) == refs.size) rewardAllDays += key
    }

    return AchievementFacts(
        accountCount = accounts.size,
        signedDays = signedDays,
        currentStreak = currentRun(signedDays, today),
        longestStreak = longestRun(signedDays),
        perfectDays = perfectDays,
        longestPerfectStreak = longestRun(perfectDays),
        zeroFailureDays = zeroFailureDays,
        longestZeroFailureStreak = longestRun(zeroFailureDays),
        fullMonths = fullMonths,
        zeroFailureMonths = zeroFailureMonths,
        platforms = platforms,
        dualPlatforms = dualPlatforms,
        rewardDays = rewardDays,
        maxRewardPlatformsPerDay = rewardPlatformsByDay.values.maxOfOrNull { it.size } ?: 0,
        rewardAllDays = rewardAllDays,
        maxSuccessAccountsPerDay = successAccountsByDay.values.maxOfOrNull { it.size } ?: 0,
        signedHours = signedHours,
        maxSignedPlatformsPerDay = signedPlatformsByDay.values.maxOfOrNull { it.size } ?: 0,
        maxPlatformSignedDays = platformSignedDays.values.maxOfOrNull { it.size } ?: 0,
        longestRewardStreak = longestRun(rewardDays),
        rewardPlatformCount = rewardPlatforms.count { platformGainKeys(Platform.fromId(it)).isNotEmpty() },
        weekendSignedDays = signedDays.count { dayKeyDate(it).isWeekend() },
        anyMonthStart = anyMonthStart,
        anyMonthEndLate = anyMonthEndLate,
        commuteSignCount = commuteSignCount,
        lunchSignCount = lunchSignCount,
        longestWeekdayStreak = longestWeekdayRun(signedDays),
        restartedAfterBreak = restartedAfterBreak(signedDays),
        maxSeasonQuarters = maxSeasonQuarters(signedDays),
        monthAllPlatforms = monthPlatforms.values.any { it.size >= Platform.entries.count { p -> p != Platform.CUSTOM } },
        minuteWithinFive = minuteWithinFive,
        newYearEveLate = newYearEveLate,
        weekendMorningSignCount = weekendMorningSignCount,
        slipCount = counters["slipOnce"] ?: 0,
        comebackCount = counters["comeback"] ?: 0,
    )
}

/** 单个成就的当前进度（0..target）。 */
internal fun progressOf(def: AchievementDef, facts: AchievementFacts): Int {
    val raw = when (def.id) {
        "first" -> if (facts.signedDays.isNotEmpty()) 1 else 0
        "days3", "days7", "days30", "days60", "days100", "days200", "days365" -> facts.signedDays.size
        "streak7", "streak15", "streak30", "streak100" -> facts.longestStreak
        "perfect1" -> if (facts.perfectDays.isNotEmpty()) 1 else 0
        "perfect3", "perfect7", "perfect30" -> facts.longestPerfectStreak
        "zeroMonth" -> if (facts.zeroFailureMonths.isNotEmpty()) 1 else 0
        "fullMonth" -> if (facts.fullMonths.isNotEmpty()) 1 else 0
        "steady7", "steady30", "zero100" -> facts.longestZeroFailureStreak
        "plat3", "plat5", "plat10", "plat15", "plat18" -> facts.platforms.size
        "dual" -> if (facts.dualPlatforms.isNotEmpty()) 1 else 0
        "fullslots" -> facts.accountCount
        "oneDay8", "dayAll18" -> facts.maxSignedPlatformsPerDay
        "platform100" -> facts.maxPlatformSignedDays
        "firstReward" -> if (facts.rewardDays.isNotEmpty()) 1 else 0
        "reward30", "reward100" -> facts.rewardDays.size
        "reward5day", "reward10day" -> facts.maxRewardPlatformsPerDay
        "reward7streak" -> facts.longestRewardStreak
        "rewardAll18" -> facts.rewardPlatformCount
        "rewardAll" -> if (facts.rewardAllDays.isNotEmpty()) 1 else 0
        "weekendWarrior" -> facts.weekendSignedDays
        "monthStart" -> if (facts.anyMonthStart) 1 else 0
        "commuter" -> facts.commuteSignCount
        "lunchBreak" -> facts.lunchSignCount
        "slipOnce" -> facts.slipCount
        "weekdayFive" -> facts.longestWeekdayStreak
        "monthEnd" -> if (facts.anyMonthEndLate) 1 else 0
        "lastBus" -> if (facts.signedHours.contains(23)) 1 else 0
        "comeback" -> facts.comebackCount
        "restThenBack" -> if (facts.restartedAfterBreak) 1 else 0
        "season4" -> facts.maxSeasonQuarters
        "monthAllPlatforms" -> if (facts.monthAllPlatforms) 1 else 0
        "newYear" -> if (facts.signedDays.any { it % 10000 == 101 }) 1 else 0
        "leap" -> if (facts.signedDays.any { it % 10000 == 229 }) 1 else 0
        "yearEnd" -> if (facts.signedDays.any { it % 10000 == 1231 }) 1 else 0
        "aprilFool" -> if (facts.signedDays.any { it % 10000 == 401 }) 1 else 0
        "valentine" -> if (facts.signedDays.any { it % 10000 == 214 || it % 10000 == 520 }) 1 else 0
        "childrenDay" -> if (facts.signedDays.any { it % 10000 == 601 }) 1 else 0
        "programmerDay" -> if (facts.signedDays.any { it % 10000 == 1024 }) 1 else 0
        "double11" -> if (facts.signedDays.any { it % 10000 == 1111 }) 1 else 0
        "nightOwl" -> if (facts.signedHours.any { it < 5 }) 1 else 0
        "earlyBird" -> if (facts.signedHours.any { it in 5..6 }) 1 else 0
        "midnight" -> if (facts.signedHours.contains(0)) 1 else 0
        "minute5" -> if (facts.minuteWithinFive) 1 else 0
        "newYearEve" -> if (facts.newYearEveLate) 1 else 0
        "quietMorning" -> facts.weekendMorningSignCount
        "all36" -> if (facts.maxSuccessAccountsPerDay >= 36) 1 else 0
        else -> 0
    }
    return raw.coerceIn(0, def.target)
}

internal object AchievementEngine {
    /**
     * @param alreadyUnlocked 已持久化的解锁时刻；传入后不会因历史回滚而重新上锁。
     */
    fun evaluate(
        accounts: List<AccountEntry>,
        histories: Map<AccountRef, List<RunRecord>>,
        now: Long = System.currentTimeMillis(),
        alreadyUnlocked: Map<String, Long> = emptyMap(),
        counters: Map<String, Int> = emptyMap(),
    ): AchievementSnapshot {
        val facts = buildAchievementFacts(accounts, histories, now, counters)
        val states = ACHIEVEMENTS.map { def ->
            val progress = progressOf(def, facts)
            AchievementState(
                def = def,
                progress = progress,
                unlocked = alreadyUnlocked.containsKey(def.id) || progress >= def.target,
                achievedAt = alreadyUnlocked[def.id],
            )
        }
        return AchievementSnapshot(states = states, facts = facts)
    }
}
