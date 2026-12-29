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
}
