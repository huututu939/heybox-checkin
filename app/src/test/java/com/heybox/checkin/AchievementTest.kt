package com.heybox.checkin

import com.heybox.checkin.data.ACHIEVEMENTS
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AchievementEngine
import com.heybox.checkin.data.AchievementGroup
import com.heybox.checkin.data.FailureKind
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
}
