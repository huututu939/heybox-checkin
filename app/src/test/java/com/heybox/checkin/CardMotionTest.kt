package com.heybox.checkin

import com.heybox.checkin.ui.CompleteKeys
import com.heybox.checkin.ui.cardFrameAt
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 完成仪式那条关键帧时间线。
 *
 * 这是全 App 唯一手绘的庆祝动作：改一个数就改了一份感受。
 * 所以把关键姿态钉住——顶起、压扁、弹回这几个点不能漂。
 */
class CardMotionTest {

    private fun assertClose(expected: Float, actual: Float, message: String) {
        assertTrue("$message：期望 $expected，实际 $actual", kotlin.math.abs(expected - actual) < 0.001f)
    }

    @Test
    fun `关键帧表的时间点是递增的`() {
        var last = -1f
        CompleteKeys.forEach { (at, _) ->
            assertTrue("关键帧时间点必须递增：$at 出现在 $last 之后", at > last)
            last = at
        }
    }

    @Test
    fun `完成时间线没被改坏`() {
        // 原来的完成动画：顶起 → 落下 → 压扁 → 弹回
        assertClose(-14f, cardFrameAt(0.18f).lift, "顶到最高")
        assertClose(0.978f, cardFrameAt(0.52f).scaleY, "落地压扁")
        assertClose(1.004f, cardFrameAt(0.70f).scaleY, "弹回")
    }

    @Test
    fun `手绘时间线起点终点都在原位`() {
        assertClose(-7f, cardFrameAt(0f).lift, "起点从正在跑的姿态（−7dp）起步")
        assertClose(1f, cardFrameAt(1f).scaleX, "终点横向缩放")
        assertClose(1f, cardFrameAt(1f).scaleY, "终点纵向缩放")
        assertClose(0f, cardFrameAt(1f).lift, "终点位移")
    }
}
