package com.heybox.checkin

import com.heybox.checkin.data.ACHIEVEMENTS
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AchievementEngine
import com.heybox.checkin.data.AchievementGroup
import com.heybox.checkin.data.AchievementRarity
import com.heybox.checkin.data.FailureKind
import java.time.DayOfWeek
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.hasAchievementReward
import com.heybox.checkin.data.progressOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AchievementTest {

    private val zone = ZoneId.systemDefault()

    private fun at(year: Int, month: Int, day: Int, hour: Int = 9): Long =
        LocalDate.of(year, month, day).atTime(hour, 10).atZone(zone).toInstant().toEpochMilli()

    private fun done(
        year: Int,
        month: Int,
        day: Int,
        platform: Platform = Platform.HEYBOX,
        rewards: Map<String, Long> = emptyMap(),
    ): RunRecord = RunRecord.fromPlatform(
        at = at(year, month, day),
        platform = platform,
        success = true,
        summary = "签到成功",
        rewards = rewards,
    ).copy(coinDelta = if (platform == Platform.HEYBOX) 5 else 0)

    private fun failed(
        year: Int,
        month: Int,
        day: Int,
        platform: Platform = Platform.HEYBOX,
        kind: FailureKind = FailureKind.NETWORK,
    ): RunRecord = RunRecord.failure(at(year, month, day), "失败", kind).copy(platform = platform.id)

    private fun skipped(year: Int, month: Int, day: Int): RunRecord =
        done(year, month, day).copy(executed = false)

    private fun account(ref: AccountRef, label: String = ref.id): AccountEntry = AccountEntry(
        ref = ref,
        label = label,
        platform = ref.platform,
        slot = ref.slot,
        expired = false,
        paused = false,
        hasCredentials = true,
    )

    private fun progress(id: String, histories: Map<AccountRef, List<RunRecord>>, now: Long): Int {
        val accounts = histories.keys.map { account(it) }
        val facts = com.heybox.checkin.data.buildAchievementFacts(accounts, histories, now)
        val def = ACHIEVEMENTS.first { it.id == id }
        return progressOf(def, facts)
    }

    @Test
    fun `空历史全部未解锁`() {
        val snapshot = AchievementEngine.evaluate(emptyList(), emptyMap(), at(2026, 12, 29))
        assertEquals(ACHIEVEMENTS.size, snapshot.states.size)
        assertTrue(snapshot.states.none { it.unlocked })
    }

    @Test
    fun `第一次签到解锁初次签到`() {
        val heybox = account(AccountRef.heybox(0))
        val history = mapOf(heybox.ref to listOf(done(2026, 12, 29)))
        val snapshot = AchievementEngine.evaluate(listOf(heybox), history, at(2026, 12, 29))
        assertTrue(snapshot.states.first { it.def.id == "first" }.unlocked)
    }

    @Test
    fun `连签七天解锁并保留历史最长连签`() {
        val heybox = account(AccountRef.heybox(0))
        val history = mapOf(
            heybox.ref to (1..7).map { day -> done(2026, 12, day) } +
                (10..12).map { day -> done(2026, 12, day) },
        )
        val snapshot = AchievementEngine.evaluate(
            listOf(heybox),
            history,
            at(2026, 12, 29),
        )
        val state = snapshot.states.first { it.def.id == "streak7" }
        assertTrue(state.unlocked)
        assertEquals(7, state.progress)
        // 当前连签 0，但历史最长 7 不能回退
        assertEquals(0, snapshot.facts.currentStreak)
    }

    @Test
    fun `全员通过至少需要两个当天跑过的账号`() {
        val a = account(AccountRef.heybox(0))
        val b = account(AccountRef(Platform.TIEBA, 0))
        val both = mapOf(
            a.ref to listOf(done(2026, 12, 29)),
            b.ref to listOf(done(2026, 12, 29, Platform.TIEBA)),
        )
        assertTrue(AchievementEngine.evaluate(listOf(a, b), both, at(2026, 12, 29))
            .states.first { it.def.id == "perfect1" }.unlocked)

        val oneFailed = mapOf(
            a.ref to listOf(done(2026, 12, 29)),
            b.ref to listOf(failed(2026, 12, 29, Platform.TIEBA)),
        )
        assertFalse(AchievementEngine.evaluate(listOf(a, b), oneFailed, at(2026, 12, 29))
            .states.first { it.def.id == "perfect1" }.unlocked)
    }

    @Test
    fun `限流不算零故障失败`() {
        val heybox = account(AccountRef.heybox(0))
        val history = mapOf(
            heybox.ref to listOf(
                done(2026, 12, 1),
                failed(2026, 12, 2, kind = FailureKind.RATE_LIMIT),
                done(2026, 12, 3),
            ),
        )
        val snapshot = AchievementEngine.evaluate(listOf(heybox), history, at(2026, 12, 29))
        assertEquals(3, snapshot.facts.zeroFailureDays.size)
    }

    @Test
    fun `月度全勤只算已经结束的完整月`() {
        val heybox = account(AccountRef.heybox(0))
        val november = (1..30).map { done(2026, 11, it) }
        val history = mapOf(heybox.ref to november)
        val snapshot = AchievementEngine.evaluate(listOf(heybox), history, at(2026, 12, 1, 9))
        assertTrue(snapshot.facts.fullMonths.contains(202611))
        assertTrue(snapshot.states.first { it.def.id == "fullMonth" }.unlocked)

        // 12 月只过了一半，即使每天都签了也不能算「整月」
        val halfDecember = (1..15).map { done(2026, 12, it) }
        val partial = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(heybox.ref to halfDecember),
            at(2026, 12, 16),
        )
        assertFalse(partial.facts.fullMonths.contains(202612))
    }

    @Test
    fun `平台覆盖按不同平台计数`() {
        val a = account(AccountRef.heybox(0))
        val b = account(AccountRef(Platform.TIEBA, 0))
        val c = account(AccountRef(Platform.BILIBILI, 0))
        val history = mapOf(
            a.ref to listOf(done(2026, 12, 29)),
            b.ref to listOf(done(2026, 12, 29, Platform.TIEBA)),
            c.ref to listOf(done(2026, 12, 29, Platform.BILIBILI)),
        )
        val snapshot = AchievementEngine.evaluate(listOf(a, b, c), history, at(2026, 12, 29))
        assertEquals(3, snapshot.facts.platforms.size)
        assertTrue(snapshot.states.first { it.def.id == "plat3" }.unlocked)
    }

    @Test
    fun `同一平台两个账号同日成功算双持`() {
        val a = account(AccountRef(Platform.TIEBA, 0))
        val b = account(AccountRef(Platform.TIEBA, 1))
        val history = mapOf(
            a.ref to listOf(done(2026, 12, 29, Platform.TIEBA)),
            b.ref to listOf(done(2026, 12, 29, Platform.TIEBA)),
        )
        val snapshot = AchievementEngine.evaluate(listOf(a, b), history, at(2026, 12, 29))
        assertEquals(setOf("tieba"), snapshot.facts.dualPlatforms)
        assertTrue(snapshot.states.first { it.def.id == "dual" }.unlocked)
    }

    @Test
    fun `奖励只数真正拿到的增量`() {
        val withReward = done(2026, 12, 29, Platform.SMZDM, mapOf("points_add" to 5))
        val onlyDays = done(2026, 12, 28, Platform.TIEBA, mapOf("days" to 9))
        // 贴吧的「签到 N 个吧」、微博/森空岛的计数、值得买的余额都不是收益
        val tiebaForums = done(2026, 12, 27, Platform.TIEBA, mapOf("forums" to 8))
        val smzdmBalance = done(2026, 12, 26, Platform.SMZDM, mapOf("gold" to 1234))
        assertTrue(withReward.hasAchievementReward())
        assertFalse(onlyDays.hasAchievementReward())
        assertFalse(tiebaForums.hasAchievementReward())
        assertFalse(smzdmBalance.hasAchievementReward())
    }

    @Test
    fun `元旦闰日和年末都能被识别`() {
        val heybox = account(AccountRef.heybox(0))
        val history = mapOf(
            heybox.ref to listOf(
                done(2026, 1, 1),
                done(2024, 2, 29),
                done(2026, 12, 31),
            ),
        )
        val snapshot = AchievementEngine.evaluate(listOf(heybox), history, at(2027, 1, 2))
        assertTrue(snapshot.states.first { it.def.id == "newYear" }.unlocked)
        assertTrue(snapshot.states.first { it.def.id == "leap" }.unlocked)
        assertTrue(snapshot.states.first { it.def.id == "yearEnd" }.unlocked)
    }

    @Test
    fun `同一天三十六个账号全成功才解锁三十六星`() {
        val accounts = (0 until 36).map { i ->
            account(AccountRef(Platform.entries[i % Platform.entries.size], i / Platform.entries.size))
        }.distinctBy { it.ref }
        // 上面去重后可能不足 36；用 36 个不同平台的槽位组合兜底
        val unique = buildList {
            for (p in Platform.entries) {
                for (slot in 0 until 2) {
                    add(account(AccountRef(p, slot)))
                }
            }
        }.take(36)
        val history = unique.associate { entry ->
            entry.ref to listOf(done(2026, 12, 29, entry.platform))
        }
        val snapshot = AchievementEngine.evaluate(unique, history, at(2026, 12, 29))
        assertTrue(snapshot.states.first { it.def.id == "all36" }.unlocked)
        assertEquals(36, snapshot.facts.maxSuccessAccountsPerDay)
    }

    @Test
    fun `隐藏成就不会在没有数据时解锁`() {
        val heybox = account(AccountRef.heybox(0))
        val snapshot = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(heybox.ref to listOf(done(2026, 12, 29))),
            at(2026, 12, 29),
        )
        assertFalse(snapshot.states.first { it.def.id == "all36" }.unlocked)
        assertEquals(AchievementGroup.SECRET, snapshot.states.first { it.def.id == "all36" }.def.group)
    }

    /* ------------------------------------------------------ 2.0 清单与数据口径 */

    private fun doneOn(
        date: LocalDate,
        hour: Int = 9,
        minute: Int = 10,
        platform: Platform = Platform.HEYBOX,
        rewards: Map<String, Long> = emptyMap(),
    ): RunRecord = RunRecord.fromPlatform(
        at = date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli(),
        platform = platform,
        success = true,
        summary = "签到成功",
        rewards = rewards,
    ).copy(coinDelta = if (platform == Platform.HEYBOX) 5 else 0)

    private fun state(snapshot: com.heybox.checkin.data.AchievementSnapshot, id: String) =
        snapshot.states.first { it.def.id == id }

    @Test
    fun `清单一共六十六枚且分组与稀有度配比固定`() {
        assertEquals(66, ACHIEVEMENTS.size)
        assertEquals(
            mapOf(
                AchievementGroup.PERSIST to 12,
                AchievementGroup.PERFECT to 9,
                AchievementGroup.EXPLORE to 10,
                AchievementGroup.HARVEST to 8,
                AchievementGroup.FUN to 12,
                AchievementGroup.SECRET to 15,
            ),
            ACHIEVEMENTS.groupingBy { it.group }.eachCount(),
        )
        assertEquals(15, ACHIEVEMENTS.count { it.rarity == AchievementRarity.COMMON })
        assertEquals(25, ACHIEVEMENTS.count { it.rarity == AchievementRarity.RARE })
        assertEquals(16, ACHIEVEMENTS.count { it.rarity == AchievementRarity.EPIC })
        assertEquals(10, ACHIEVEMENTS.count { it.rarity == AchievementRarity.LEGEND })
        assertEquals(ACHIEVEMENTS.size, ACHIEVEMENTS.map { it.id }.toSet().size)
        // 隐藏成就的谜语：一部分纯 ???，一部分给一句线索
        assertEquals(null, ACHIEVEMENTS.first { it.id == "all36" }.hint)
        assertEquals(null, ACHIEVEMENTS.first { it.id == "minute5" }.hint)
        assertTrue(ACHIEVEMENTS.first { it.id == "midnight" }.hint!!.contains("指针"))
        assertTrue(ACHIEVEMENTS.first { it.id == "newYearEve" }.hint!!.contains("旧年"))
        assertTrue(ACHIEVEMENTS.first { it.id == "quietMorning" }.hint!!.contains("周末"))
    }

    @Test
    fun `累计天数新档位`() {
        val heybox = account(AccountRef.heybox(0))
        val history = mapOf(heybox.ref to (1..3).map { done(2026, 12, it) })
        val snapshot = AchievementEngine.evaluate(listOf(heybox), history, at(2026, 12, 3))
        assertTrue(state(snapshot, "days3").unlocked)
        assertEquals(3, state(snapshot, "days3").progress)
        assertFalse(state(snapshot, "days7").unlocked)
        assertEquals(3, state(snapshot, "days7").progress)
    }

    @Test
    fun `圆满新档位连续无失败与完美一月`() {
        val heybox = account(AccountRef.heybox(0))
        val start = LocalDate.of(2026, 10, 15)
        val steady = mapOf(heybox.ref to (0 until 7).map { doneOn(start.plusDays(it.toLong())) })
        assertTrue(state(AchievementEngine.evaluate(listOf(heybox), steady, at(2026, 10, 25)), "steady7").unlocked)

        val a = account(AccountRef.heybox(0))
        val b = account(AccountRef(Platform.TIEBA, 0))
        val both = mapOf(
            a.ref to (0 until 30).map { doneOn(start.plusDays(it.toLong())) },
            b.ref to (0 until 30).map { doneOn(start.plusDays(it.toLong()), platform = Platform.TIEBA) },
        )
        val snapshot = AchievementEngine.evaluate(listOf(a, b), both, at(2026, 11, 20))
        assertTrue(state(snapshot, "perfect30").unlocked)
        assertEquals(30, snapshot.facts.longestPerfectStreak)
    }

    @Test
    fun `探索新档位一日八仙与全平台一日游`() {
        val accounts = Platform.entries.take(8).map { account(AccountRef(it, 0)) }
        val history = accounts.associate { entry ->
            entry.ref to listOf(doneOn(LocalDate.of(2026, 12, 10), platform = entry.platform))
        }
        val snapshot = AchievementEngine.evaluate(accounts, history, at(2026, 12, 10))
        assertEquals(8, snapshot.facts.maxSignedPlatformsPerDay)
        assertTrue(state(snapshot, "oneDay8").unlocked)
        assertFalse(state(snapshot, "dayAll18").unlocked)
        assertFalse(state(snapshot, "plat10").unlocked)
    }

    @Test
    fun `同一平台累计一百天解锁平台钉子户`() {
        val heybox = account(AccountRef.heybox(0))
        val start = LocalDate.of(2026, 1, 1)
        val history = mapOf(heybox.ref to (0 until 100).map { doneOn(start.plusDays(it.toLong())) })
        val snapshot = AchievementEngine.evaluate(listOf(heybox), history, at(2026, 4, 20))
        assertTrue(snapshot.facts.maxPlatformSignedDays >= 100)
        assertTrue(state(snapshot, "platform100").unlocked)
    }

    @Test
    fun `连续奖励与全平台薅遍只数真正发奖励的平台`() {
        val start = LocalDate.of(2026, 12, 1)
        val smzdm = account(AccountRef(Platform.SMZDM, 0))
        val streak = mapOf(
            smzdm.ref to (0 until 7).map {
                doneOn(start.plusDays(it.toLong()), platform = Platform.SMZDM, rewards = mapOf("points_add" to 5L))
            },
        )
        val snap = AchievementEngine.evaluate(listOf(smzdm), streak, at(2026, 12, 10))
        assertTrue(snap.facts.longestRewardStreak >= 7)
        assertTrue(state(snap, "reward7streak").unlocked)

        val rewardPlatforms = listOf(
            Platform.HEYBOX to "coin",
            Platform.BILIBILI to "exp",
            Platform.NETEASE to "point",
            Platform.MIHOYO to "bbs_points",
            Platform.SONKWO to "beans",
            Platform.CLOUD189 to "bonus",
            Platform.SMZDM to "points_add",
            Platform.VIVO to "points",
            Platform.ZAIMANHUA to "points",
            Platform.BAIDUPAN to "growth",
            Platform.WORKBUDDY to "credit",
            Platform.OPPO to "points",
            Platform.QUARK to "bonus",
        )
        val accounts = rewardPlatforms.map { (p, _) -> account(AccountRef(p, 0)) } +
            account(AccountRef(Platform.TIEBA, 0))
        val day = LocalDate.of(2026, 12, 20)
        val rewardsHistory = accounts.associate { entry ->
            val key = rewardPlatforms.firstOrNull { it.first == entry.platform }?.second
            entry.ref to listOf(
                if (key != null) {
                    doneOn(day, platform = entry.platform, rewards = mapOf(key to 1L))
                } else {
                    doneOn(day, platform = entry.platform, rewards = mapOf("forums" to 5L))
                }
            )
        }
        val rich = AchievementEngine.evaluate(accounts, rewardsHistory, at(2026, 12, 20))
        assertEquals(13, rich.facts.rewardPlatformCount)
        assertTrue(state(rich, "reward10day").unlocked)
        assertTrue(state(rich, "rewardAll18").unlocked)
        assertEquals(13, state(rich, "rewardAll18").progress)
    }

    @Test
    fun `奇趣时间与周末条件`() {
        val heybox = account(AccountRef.heybox(0))
        fun historyOn(dates: List<Pair<LocalDate, Pair<Int, Int>>>, minute: Int = 10): Map<AccountRef, List<RunRecord>> =
            mapOf(heybox.ref to dates.map { (d, hm) -> doneOn(d, hour = hm.first, minute = minute) })

        // 10 个周六
        val firstSaturday = (0..6).map { LocalDate.of(2026, 1, 1).plusDays(it.toLong()) }
            .first { it.dayOfWeek == DayOfWeek.SATURDAY }
        val saturdays = (0 until 10).map { firstSaturday.plusWeeks(it.toLong()) }
        val weekend = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(heybox.ref to saturdays.map { doneOn(it) }),
            at(2026, 12, 30),
        )
        assertEquals(10, weekend.facts.weekendSignedDays)
        assertTrue(state(weekend, "weekendWarrior").unlocked)

        // 月初 1 号
        val monthStart = AchievementEngine.evaluate(
            listOf(heybox),
            historyOn(listOf(LocalDate.of(2026, 12, 1) to (9 to 0))),
            at(2026, 12, 30),
        )
        assertTrue(state(monthStart, "monthStart").unlocked)

        // 通勤 7 次 07:00–08:59
        val commuteDates = (1..7).map { LocalDate.of(2026, 12, it) }
        val commute = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(heybox.ref to commuteDates.map { doneOn(it, hour = 7, minute = 15) }),
            at(2026, 12, 30),
        )
        assertEquals(7, commute.facts.commuteSignCount)
        assertTrue(state(commute, "commuter").unlocked)

        // 午休 5 次 12:00–13:59
        val lunchDates = (1..5).map { LocalDate.of(2026, 12, it) }
        val lunch = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(heybox.ref to lunchDates.map { doneOn(it, hour = 12, minute = 30) }),
            at(2026, 12, 30),
        )
        assertEquals(5, lunch.facts.lunchSignCount)
        assertTrue(state(lunch, "lunchBreak").unlocked)
    }

    @Test
    fun `奇趣工作日五连与月底后段`() {
        val heybox = account(AccountRef.heybox(0))
        val monday = (0..6).map { LocalDate.of(2026, 12, 1).plusDays(it.toLong()) }
            .first { it.dayOfWeek == DayOfWeek.MONDAY }
        val workdays = (0 until 5).map { monday.plusDays(it.toLong()) }
        val snapshot = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(heybox.ref to workdays.map { doneOn(it) }),
            at(2026, 12, 30),
        )
        assertEquals(5, snapshot.facts.longestWeekdayStreak)
        assertTrue(state(snapshot, "weekdayFive").unlocked)

        val monthEnd = LocalDate.of(2026, 10, 31)
        val early = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(heybox.ref to listOf(doneOn(monthEnd, hour = 10))),
            at(2026, 12, 30),
        )
        assertFalse(state(early, "monthEnd").unlocked)
        val late = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(heybox.ref to listOf(doneOn(monthEnd, hour = 20, minute = 30))),
            at(2026, 12, 30),
        )
        assertTrue(state(late, "monthEnd").unlocked)
    }

    @Test
    fun `末班车与午夜钟声都看完成时刻`() {
        val heybox = account(AccountRef.heybox(0))
        val snapshot = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(
                heybox.ref to listOf(
                    doneOn(LocalDate.of(2026, 12, 1), hour = 23, minute = 10),
                    doneOn(LocalDate.of(2026, 12, 2), hour = 0, minute = 30),
                ),
            ),
            at(2026, 12, 30),
        )
        assertTrue(state(snapshot, "lastBus").unlocked)
        assertTrue(state(snapshot, "midnight").unlocked)
        assertTrue(state(snapshot, "nightOwl").unlocked)
    }

    @Test
    fun `满血复活需要先停签七天后重新连签七天`() {
        val heybox = account(AccountRef.heybox(0))
        val first = LocalDate.of(2026, 11, 1)
        val before = (0..2).map { doneOn(first.plusDays(it.toLong())) }
        val back = (11..17).map { doneOn(first.plusDays(it.toLong())) }
        val snapshot = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(heybox.ref to before + back),
            at(2026, 12, 30),
        )
        assertTrue(snapshot.facts.restartedAfterBreak)
        assertTrue(state(snapshot, "restThenBack").unlocked)

        // 一上来就连续 7 天不算「满血复活」
        val fresh = mapOf(heybox.ref to (0 until 7).map { doneOn(first.plusDays(it.toLong())) })
        val initial = AchievementEngine.evaluate(listOf(heybox), fresh, at(2026, 12, 30))
        assertFalse(initial.facts.restartedAfterBreak)
        assertFalse(state(initial, "restThenBack").unlocked)
    }

    @Test
    fun `四季选手与月月雨露`() {
        val heybox = account(AccountRef.heybox(0))
        val seasonDates = listOf(1, 4, 7, 10).flatMap { month ->
            (1..10).map { day -> LocalDate.of(2026, month, day) }
        }
        val snapshot = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(heybox.ref to seasonDates.map { doneOn(it) }),
            at(2026, 12, 20),
        )
        assertEquals(4, snapshot.facts.maxSeasonQuarters)
        assertTrue(state(snapshot, "season4").unlocked)

        val accounts = Platform.entries.map { account(AccountRef(it, 0)) }
        val day = LocalDate.of(2026, 12, 15)
        val allPlatforms = accounts.associate { entry ->
            entry.ref to listOf(doneOn(day, platform = entry.platform))
        }
        val rainy = AchievementEngine.evaluate(accounts, allPlatforms, at(2026, 12, 20))
        assertTrue(rainy.facts.monthAllPlatforms)
        assertTrue(state(rainy, "monthAllPlatforms").unlocked)
    }

    @Test
    fun `整点后五分钟与周末懒觉`() {
        val heybox = account(AccountRef.heybox(0))
        val minute = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(heybox.ref to listOf(doneOn(LocalDate.of(2026, 12, 1), hour = 10, minute = 3))),
            at(2026, 12, 30),
        )
        assertTrue(state(minute, "minute5").unlocked)

        val firstSaturday = (0..6).map { LocalDate.of(2026, 12, 1).plusDays(it.toLong()) }
            .first { it.dayOfWeek == DayOfWeek.SATURDAY }
        val saturdays = (0 until 3).map { firstSaturday.plusWeeks(it.toLong()) }
        val lazy = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(heybox.ref to saturdays.map { doneOn(it, hour = 19, minute = 0) }),
            at(2026, 12, 30),
        )
        // 19 点不算懒觉；换成 10 点后累计三次
        assertFalse(state(lazy, "quietMorning").unlocked)
        val morning = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(heybox.ref to saturdays.map { doneOn(it, hour = 10, minute = 30) }),
            at(2026, 12, 30),
        )
        assertEquals(3, morning.facts.weekendMorningSignCount)
        assertTrue(state(morning, "quietMorning").unlocked)
    }

    @Test
    fun `日历彩蛋按日期解锁`() {
        val heybox = account(AccountRef.heybox(0))
        val dates = listOf(
            LocalDate.of(2026, 4, 1),
            LocalDate.of(2026, 5, 20),
            LocalDate.of(2026, 6, 1),
            LocalDate.of(2026, 10, 24),
            LocalDate.of(2026, 11, 11),
        )
        val snapshot = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(heybox.ref to dates.map { doneOn(it) }),
            at(2026, 12, 30),
        )
        listOf("aprilFool", "valentine", "childrenDay", "programmerDay", "double11")
            .forEach { assertTrue(it, state(snapshot, it).unlocked) }
        assertFalse(state(snapshot, "leap").unlocked)
        assertFalse(state(snapshot, "newYear").unlocked)
    }

    @Test
    fun `跨年守夜在年末傍晚后解锁`() {
        val heybox = account(AccountRef.heybox(0))
        val late = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(heybox.ref to listOf(doneOn(LocalDate.of(2026, 12, 31), hour = 21, minute = 30))),
            at(2026, 12, 31),
        )
        assertTrue(late.facts.newYearEveLate)
        assertTrue(state(late, "newYearEve").unlocked)
        val day = AchievementEngine.evaluate(
            listOf(heybox),
            mapOf(heybox.ref to listOf(doneOn(LocalDate.of(2026, 12, 31), hour = 10))),
            at(2026, 12, 31),
        )
        assertFalse(state(day, "newYearEve").unlocked)
    }

    @Test
    fun `手滑一下和反向锦鲤来自额外计数`() {
        val heybox = account(AccountRef.heybox(0))
        val empty = mapOf(heybox.ref to listOf(done(2026, 12, 29)))
        val plain = AchievementEngine.evaluate(listOf(heybox), empty, at(2026, 12, 29))
        assertFalse(state(plain, "slipOnce").unlocked)
        assertFalse(state(plain, "comeback").unlocked)

        val counted = AchievementEngine.evaluate(
            listOf(heybox),
            empty,
            at(2026, 12, 29),
            counters = mapOf("slipOnce" to 1, "comeback" to 3),
        )
        assertTrue(state(counted, "slipOnce").unlocked)
        assertTrue(state(counted, "comeback").unlocked)
        assertEquals(3, state(counted, "comeback").progress)
    }
}
