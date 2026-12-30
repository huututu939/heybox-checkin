package com.heybox.checkin

import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AchievementSignals
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.RunRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 手滑一下 / 反向锦鲤的纯规则：只看保存前的当天旧记录与是否手动触发。 */
class AchievementSignalsTest {

    private val ref = AccountRef.heybox(0)

    private fun success() = RunRecord.fromPlatform(at = 1_000L, platform = ref.platform, success = true, summary = "")
    private fun failure(kind: FailureKind = FailureKind.NETWORK) = RunRecord.failure(1_000L, "失败", kind)

    @Test
    fun `没有旧记录时什么信号都没有`() {
        assertTrue(AchievementSignals.successSignals(null, force = true).isEmpty())
        assertTrue(AchievementSignals.successSignals(null, force = false).isEmpty())
    }

    @Test
    fun `手动重跑已签到的账号算手滑一下`() {
        assertEquals(listOf(AchievementSignals.KEY_SLIP), AchievementSignals.successSignals(success(), force = true))
        assertTrue(AchievementSignals.successSignals(success(), force = false).isEmpty())
    }

    @Test
    fun `当天已由别的入口完成也算已签到`() {
        val skipped = success().copy(executed = false)
        assertEquals(listOf(AchievementSignals.KEY_SLIP), AchievementSignals.successSignals(skipped, force = true))
    }

    @Test
    fun `同一天失败后补签成功算反向锦鲤`() {
        assertEquals(listOf(AchievementSignals.KEY_COMEBACK), AchievementSignals.successSignals(failure(), force = false))
        // 手动补跑失败账号也只算反败为胜，不算手滑（不是已签到账号）
        assertEquals(listOf(AchievementSignals.KEY_COMEBACK), AchievementSignals.successSignals(failure(), force = true))
    }

    @Test
    fun `限流失败也算一次先失败`() {
        assertEquals(
            listOf(AchievementSignals.KEY_COMEBACK),
            AchievementSignals.successSignals(failure(FailureKind.RATE_LIMIT), force = false),
        )
    }

    @Test
    fun `自动重跑已签到的账号不算手滑`() {
        // force=false 是自动重试/补跑，不是用户手滑
        assertTrue(AchievementSignals.successSignals(success(), force = false).isEmpty())
        assertFalse(AchievementSignals.successSignals(success(), force = true).isEmpty())
    }

    @Test
    fun `事件去重键带信号与归属日`() {
        val key = AchievementSignals.eventKey(AchievementSignals.KEY_COMEBACK, ref, 1_797_000_000_000L)
        assertTrue(key.startsWith("comeback|"))
        assertTrue(key.contains(ref.id))
        assertTrue(key.substringAfterLast('|').length == 8)
    }
}
