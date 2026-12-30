package com.heybox.checkin

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.heybox.checkin.data.ACHIEVEMENTS
import com.heybox.checkin.data.AchievementState
import com.heybox.checkin.data.AchievementStore
import com.heybox.checkin.data.AchievementStored
import com.heybox.checkin.data.AnnualSummary
import com.heybox.checkin.data.AnnualTier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 成就存储的真机/模拟器行为：第一次解锁、已读、迁移合并。 */
@RunWith(AndroidJUnit4::class)
class AchievementStoreDeviceTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun clear() {
        prefs().edit().clear().commit()
    }

    @After
    fun cleanup() {
        prefs().edit().clear().commit()
    }

    private fun prefs() = context.getSharedPreferences("heybox_achievements", Context.MODE_PRIVATE)

    @Test
    fun `第一次解锁写入时间之后不重复添加`() {
        val store = AchievementStore(context)
        val def = ACHIEVEMENTS.first { it.id == "first" }
        val state = AchievementState(def, 1, true, 1234L)

        assertTrue(store.update(listOf(state), 9999L).isNotEmpty())
        assertEquals(1234L, store.read().unlockedAt["first"])
        assertEquals(1, store.pendingCount())

        store.markAllSeen()
        assertEquals(0, store.pendingCount())
        assertTrue(store.update(listOf(state), 9999L).isEmpty())
    }

    @Test
    fun `迁移合并保留本机已有时间并补上缺失成就`() {
        val store = AchievementStore(context)
        store.update(
            listOf(AchievementState(ACHIEVEMENTS.first { it.id == "first" }, 1, true, 3000L)),
            3000L,
        )
        store.merge(
            AchievementStored(
                unlockedAt = mapOf("first" to 1000L, "days7" to 2000L),
                annual = mapOf(
                    2026 to AnnualSummary(
                        year = 2026,
                        signedDays = 100,
                        longestStreak = 10,
                        platforms = 2,
                        rewardDays = 5,
                        topPlatforms = emptyList(),
                        tier = AnnualTier.BRONZE,
                    ),
                ),
            ),
        )
        val data = store.read()
        assertEquals(3000L, data.unlockedAt["first"])
        assertEquals(2000L, data.unlockedAt["days7"])
        assertEquals(AnnualTier.BRONZE, data.annual[2026]?.tier)
    }

    @Test
    fun `升级到二点零时历史新解锁静默补发`() {
        prefs().edit()
            .putString("state", """{"schema":1,"unlocked":{"first":1234},"seen":["first"],"annual":{}}""")
            .commit()
        val store = AchievementStore(context)
        val first = ACHIEVEMENTS.first { it.id == "first" }
        val days7 = ACHIEVEMENTS.first { it.id == "days7" }
        val days30 = ACHIEVEMENTS.first { it.id == "days30" }

        val migrated = store.updateDetailed(
            listOf(
                AchievementState(first, 1, true, 1234L),
                AchievementState(days7, 7, true, 5000L),
            ),
            5000L,
        )
        assertEquals(1, migrated.backfilled)
        assertTrue(migrated.newly.isEmpty())
        val old = store.read()
        assertTrue(old.unlockedAt.containsKey("days7"))
        assertEquals(1, old.backfillCount)
        assertEquals(2, old.schemaVersion)
        // 补发的勋章既不再弹提示，也不算「新」点
        assertTrue(store.pendingAnnouncement().isEmpty())
        assertEquals(0, store.pendingCount())

        // 之后真正新解锁的走正常提示
        val next = store.updateDetailed(
            listOf(
                AchievementState(first, 1, true, 1234L),
                AchievementState(days7, 7, true, 5000L),
                AchievementState(days30, 30, true, 6000L),
            ),
            6000L,
        )
        assertEquals(listOf("days30"), next.newly.map { it.id })
        assertEquals(0, next.backfilled)
        assertEquals(listOf("days30"), store.takePendingAnnouncement().map { it.id })
        // 原子领走：再取一次就是空的，不会弹两遍
        assertTrue(store.takePendingAnnouncement().isEmpty())
    }

    @Test
    fun `额外信号按事件键去重累计`() {
        val store = AchievementStore(context)
        assertTrue(store.recordSignal("slipOnce", "slipOnce|heybox:0|20261230"))
        assertTrue(!store.recordSignal("slipOnce", "slipOnce|heybox:0|20261230"))
        assertTrue(store.recordSignal("comeback", "comeback|heybox:0|20261230"))
        assertTrue(store.recordSignal("comeback", "comeback|heybox:1|20261230"))
        val data = store.read()
        assertEquals(1, data.counters["slipOnce"])
        assertEquals(2, data.counters["comeback"])
        assertEquals(3, data.eventKeys.size)
    }
}
