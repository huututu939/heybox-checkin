package com.heybox.checkin.data

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.max

/** 成就分组。顺序就是界面上的分组顺序。 */
internal enum class AchievementGroup(val label: String) {
    PERSIST("坚持"),
    PERFECT("圆满"),
    EXPLORE("探索"),
    HARVEST("收获"),
    SECRET("彩蛋"),
}

/** 勋章里的手绘图形。UI 层用 Canvas 按这个名字画线稿。 */
internal enum class AchievementGlyph {
    SEED, SPROUT, CALENDAR, MOUNTAIN, CROWN, FLAME, BOLT, LOOP, MEDAL,
    CHECK_RING, STAMP, SHIELD, CALENDAR_CHECK, FULL_MOON, PILLAR,
    COMPASS, GLOBE, MAP, FLAG, RINGS, TWO, GRID,
    GIFT, BASKET, COINS, SPARK, BASKET_TWO,
    FIREWORK, CALENDAR_STAR, FLAG_TWO, MOON, SUN, CONSTELLATION,
}

internal data class AchievementDef(
    val id: String,
    val group: AchievementGroup,
    val title: String,
    val description: String,
    val target: Int,
    val glyph: AchievementGlyph,
    val hidden: Boolean = false,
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
 * 33 个成就的静态定义。
 *
 * id 一经上线就不能改：它是存储和迁移包里的主键。
 */
internal val ACHIEVEMENTS: List<AchievementDef> = listOf(
    // 坚持 9
    AchievementDef("first", AchievementGroup.PERSIST, "初次签到", "完成第 1 天签到", 1, AchievementGlyph.SEED),
    AchievementDef("days7", AchievementGroup.PERSIST, "小有恒心", "累计签到 7 天", 7, AchievementGlyph.SPROUT),
    AchievementDef("days30", AchievementGroup.PERSIST, "渐入佳境", "累计签到 30 天", 30, AchievementGlyph.CALENDAR),
    AchievementDef("days100", AchievementGroup.PERSIST, "百日不辍", "累计签到 100 天", 100, AchievementGlyph.MOUNTAIN),
    AchievementDef("days365", AchievementGroup.PERSIST, "全年无休", "累计签到 365 天", 365, AchievementGlyph.CROWN),
    AchievementDef("streak7", AchievementGroup.PERSIST, "一周不断", "连续签到 7 天", 7, AchievementGlyph.FLAME),
    AchievementDef("streak15", AchievementGroup.PERSIST, "半月坚持", "连续签到 15 天", 15, AchievementGlyph.BOLT),
    AchievementDef("streak30", AchievementGroup.PERSIST, "月度常客", "连续签到 30 天", 30, AchievementGlyph.LOOP),
    AchievementDef("streak100", AchievementGroup.PERSIST, "百日成钢", "连续签到 100 天", 100, AchievementGlyph.MEDAL),

    // 圆满 6
    AchievementDef("perfect1", AchievementGroup.PERFECT, "全员通过", "某天跑过的账号全部签到成功（至少 2 个）", 1, AchievementGlyph.CHECK_RING),
    AchievementDef("perfect3", AchievementGroup.PERFECT, "整整齐齐", "连续 3 天全员通过", 3, AchievementGlyph.STAMP),
    AchievementDef("perfect7", AchievementGroup.PERFECT, "完美一周", "连续 7 天全员通过", 7, AchievementGlyph.SHIELD),
    AchievementDef("zeroMonth", AchievementGroup.PERFECT, "零故障月", "一个完整自然月没有任何失败记录", 1, AchievementGlyph.CALENDAR_CHECK),
    AchievementDef("fullMonth", AchievementGroup.PERFECT, "月度全勤", "一个完整自然月每天都有签到成功", 1, AchievementGlyph.FULL_MOON),
    AchievementDef("steady30", AchievementGroup.PERFECT, "稳如磐石", "连续 30 天没有失败记录", 30, AchievementGlyph.PILLAR),

    // 探索 7
    AchievementDef("plat3", AchievementGroup.EXPLORE, "三足鼎立", "在 3 个不同平台签到成功", 3, AchievementGlyph.COMPASS),
    AchievementDef("plat5", AchievementGroup.EXPLORE, "五湖四海", "在 5 个不同平台签到成功", 5, AchievementGlyph.GLOBE),
    AchievementDef("plat10", AchievementGroup.EXPLORE, "十全十美", "在 10 个不同平台签到成功", 10, AchievementGlyph.MAP),
    AchievementDef("plat15", AchievementGroup.EXPLORE, "十八般武艺", "在 15 个不同平台签到成功", 15, AchievementGlyph.FLAG),
    AchievementDef("plat18", AchievementGroup.EXPLORE, "全家福", "在全部 18 个平台签到成功", 18, AchievementGlyph.RINGS),
    AchievementDef("dual", AchievementGroup.EXPLORE, "双持玩家", "同一平台的两个账号同一天都签到成功", 1, AchievementGlyph.TWO),
    AchievementDef("fullslots", AchievementGroup.EXPLORE, "满编", "账号槽位达到 36 个", 36, AchievementGlyph.GRID),

    // 收获 5
    AchievementDef("firstReward", AchievementGroup.HARVEST, "第一桶金", "第一次拿到签到奖励", 1, AchievementGlyph.GIFT),
    AchievementDef("reward30", AchievementGroup.HARVEST, "小有收获", "累计 30 天有签到奖励", 30, AchievementGlyph.BASKET),
    AchievementDef("reward100", AchievementGroup.HARVEST, "盆满钵满", "累计 100 天有签到奖励", 100, AchievementGlyph.COINS),
    AchievementDef("reward5day", AchievementGroup.HARVEST, "五福临门", "单日 5 个不同平台都有奖励", 5, AchievementGlyph.SPARK),
    AchievementDef("rewardAll", AchievementGroup.HARVEST, "满载而归", "单日跑过的账号都有奖励（至少 2 个）", 1, AchievementGlyph.BASKET_TWO),

    // 彩蛋 6
    AchievementDef("newYear", AchievementGroup.SECRET, "新年第一签", "1 月 1 日签到成功", 1, AchievementGlyph.FIREWORK),
    AchievementDef("leap", AchievementGroup.SECRET, "闰日", "2 月 29 日签到成功", 1, AchievementGlyph.CALENDAR_STAR),
    AchievementDef("yearEnd", AchievementGroup.SECRET, "圆满收官", "12 月 31 日签到成功", 1, AchievementGlyph.FLAG_TWO),
    AchievementDef("nightOwl", AchievementGroup.SECRET, "夜猫子", "凌晨 0–5 点完成一次签到", 1, AchievementGlyph.MOON),
    AchievementDef("earlyBird", AchievementGroup.SECRET, "早起的鸟", "早上 5–7 点完成一次签到", 1, AchievementGlyph.SUN),
    AchievementDef("all36", AchievementGroup.SECRET, "三十六星", "同一天 36 个账号全部签到成功", 1, AchievementGlyph.CONSTELLATION, hidden = true),
)

/** 成功口径与 `Streak.kt` 保持一致：真签上了，或当天已由别的入口完成。 */
internal fun RunRecord.isAchievementSuccess(): Boolean = signed || !executed

/** 限流是「这一轮打得太密」，不是账号坏了；计算失败类成就时排除。 */
internal fun RunRecord.isAchievementFailure(): Boolean =
    executed && !signed && errorKind != FailureKind.RATE_LIMIT.key

/** 只把真正拿到手的增量算奖励；平台上报的连签天数/角色数等不是奖励。 */
internal fun RunRecord.hasAchievementReward(): Boolean {
    if (coinDelta > 0L || (expDelta ?: 0L) > 0L || (batteryDelta ?: 0L) > 0L) return true
    val nonGain = setOf("days", "week", "signed", "level", "max", "total", "balance", "count")
    return rewards.any { (key, value) -> value > 0L && key !in nonGain }
}

/** 一个 dayKey（yyyyMMdd）→ 本地日期。 */
private fun dayKeyDate(key: Int): LocalDate =
    LocalDate.of(key / 10000, (key / 100) % 100, key % 100)

private fun dateKey(date: LocalDate): Int =
    date.year * 10000 + date.monthValue * 100 + date.dayOfMonth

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
    val platforms = linkedSetOf<String>()
    val dualPlatforms = linkedSetOf<String>()

    histories.forEach { (ref, records) ->
        records.forEach { record ->
            val key = dayKey(record.at)
            byDay.getOrPut(key) { mutableListOf() }.add(ref to record)
            accountsByDay.getOrPut(key) { mutableSetOf() }.add(ref)
            if (record.isAchievementSuccess()) {
                signedDays += key
                signedHours += Instant.ofEpochMilli(record.at).atZone(zone).hour
                successAccountsByDay.getOrPut(key) { mutableSetOf() }.add(ref)
                platforms += Platform.fromId(record.platform).id
            }
            if (record.hasAchievementReward()) {
                rewardDays += key
                rewardPlatformsByDay.getOrPut(key) { mutableSetOf() } += Platform.fromId(record.platform).id
                rewardAccountsByDay.getOrPut(key) { mutableSetOf() } += ref
            }
        }
    }

    byDay.forEach { (key, records) ->
        val successes = records.filter { it.second.isAchievementSuccess() }
        if (records.size >= 2 && successes.size == records.size) perfectDays += key
        if (records.isNotEmpty() && records.none { it.second.isAchievementFailure() }) zeroFailureDays += key
        val byPlatform = successes.groupBy { Platform.fromId(it.second.platform).id }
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
    )
}

/** 单个成就的当前进度（0..target）。 */
internal fun progressOf(def: AchievementDef, facts: AchievementFacts): Int {
    val raw = when (def.id) {
        "first" -> if (facts.signedDays.isNotEmpty()) 1 else 0
        "days7", "days30", "days100", "days365" -> facts.signedDays.size
        "streak7", "streak15", "streak30", "streak100" -> facts.longestStreak
        "perfect1" -> if (facts.perfectDays.isNotEmpty()) 1 else 0
        "perfect3", "perfect7" -> facts.longestPerfectStreak
        "zeroMonth" -> if (facts.zeroFailureMonths.isNotEmpty()) 1 else 0
        "fullMonth" -> if (facts.fullMonths.isNotEmpty()) 1 else 0
        "steady30" -> facts.longestZeroFailureStreak
        "plat3", "plat5", "plat10", "plat15", "plat18" -> facts.platforms.size
        "dual" -> if (facts.dualPlatforms.isNotEmpty()) 1 else 0
        "fullslots" -> facts.accountCount
        "firstReward" -> if (facts.rewardDays.isNotEmpty()) 1 else 0
        "reward30", "reward100" -> facts.rewardDays.size
        "reward5day" -> facts.maxRewardPlatformsPerDay
        "rewardAll" -> if (facts.rewardAllDays.isNotEmpty()) 1 else 0
        "newYear" -> if (facts.signedDays.any { it % 10000 == 101 }) 1 else 0
        "leap" -> if (facts.signedDays.any { it % 10000 == 229 }) 1 else 0
        "yearEnd" -> if (facts.signedDays.any { it % 10000 == 1231 }) 1 else 0
        "nightOwl" -> if (facts.signedHours.any { it < 5 }) 1 else 0
        "earlyBird" -> if (facts.signedHours.any { it in 5..6 }) 1 else 0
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
    ): AchievementSnapshot {
        val facts = buildAchievementFacts(accounts, histories, now)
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
