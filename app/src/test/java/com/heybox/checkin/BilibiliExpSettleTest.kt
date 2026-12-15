package com.heybox.checkin

import com.heybox.checkin.core.platform.settleExp
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B 站经验补账：服务端异步结算，任务做完时流水里常常还查不到那笔。
 *
 * 补账只改数字、不撤标记的话，记录里会同时挂着「经验 +10」和「经验未入账」，
 * 界面照着标记写「平台侧限制」——看着像账号被风控，其实只是结算慢。
 */
class BilibiliExpSettleTest {

    private fun record(summary: String, signUnpaid: Boolean = true) = RunRecord.fromPlatform(
        at = 1_797_294_563_658L,
        platform = Platform.BILIBILI,
        success = true,
        summary = summary,
        tasks = mapOf("watch" to "finish", "vip" to "executed"),
        rewards = mapOf("exp" to 0L),
        signUnpaid = signUnpaid,
    )

    @Test
    fun `经验到账后撤掉未入账标记`() {
        val fixed = settleExp(record("经验 +0 · 经验未入账"), 10L)

        assertEquals("经验 +10", fixed.summary)
        assertEquals(10L, fixed.rewards["exp"])
        assertFalse(fixed.signUnpaid)
    }

    @Test
    fun `摘要里还有别的内容时只去掉未入账那一句`() {
        val fixed = settleExp(record("经验 +0 · 投币 2 · 经验未入账\n漫画签到失败：返回异常"), 5L)

        assertEquals("经验 +5 · 投币 2\n漫画签到失败：返回异常", fixed.summary)
        assertFalse(fixed.signUnpaid)
    }

    @Test
    fun `没有摘要时补一条`() {
        val fixed = settleExp(record("").copy(summary = null), 15L)

        assertEquals("经验 +15", fixed.summary)
        assertEquals(15L, fixed.rewards["exp"])
    }

    @Test
    fun `经验还是零就什么都不改`() {
        val original = record("经验 +0 · 经验未入账")

        val same = settleExp(original, 0L)

        assertTrue(same === original)
        assertTrue(same.signUnpaid)
    }
}
