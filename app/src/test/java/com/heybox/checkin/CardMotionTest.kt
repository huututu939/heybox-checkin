package com.heybox.checkin

import com.heybox.checkin.ui.DropKeys
import com.heybox.checkin.ui.EnterTimeline
import com.heybox.checkin.ui.cardFrameAt
import com.heybox.checkin.ui.dropFrameAt
import com.heybox.checkin.ui.stageAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 动效的关键帧表与编排取样。
 *
 * 这些表是「手感」本身：改一个数就改了一份感受。
 * 所以把关键姿态钉住——起点、落地、压扁、弹回、定住这五个点不能漂。
 */
class CardMotionTest {

    private fun assertClose(expected: Float, actual: Float, message: String) {
        assertTrue("$message：期望 $expected，实际 $actual", kotlin.math.abs(expected - actual) < 0.001f)
    }

    @Test
    fun `落位从下方进来带一点缩小`() {
        val frame = dropFrameAt(0f)
        assertClose(24f, frame.lift, "起点位移")
        assertClose(0.96f, frame.scaleX, "起点横向缩放")
        assertClose(0.96f, frame.scaleY, "起点纵向缩放")
    }

    @Test
    fun `落到位之后定住`() {
        val frame = dropFrameAt(1f)
        assertClose(0f, frame.lift, "终点位移")
        assertClose(1f, frame.scaleX, "终点横向缩放")
        assertClose(1f, frame.scaleY, "终点纵向缩放")
    }

    @Test
    fun `落地要压一下再弹回`() {
        assertClose(0.976f, dropFrameAt(0.62f).scaleY, "压扁")
        assertClose(1.004f, dropFrameAt(0.82f).scaleY, "弹回")
    }

    @Test
    fun `落位起点位移按距离缩放`() {
        assertClose(12f, dropFrameAt(0f, distance = 12f).lift, "按钮只要 12dp")
        assertClose(0f, dropFrameAt(1f, distance = 12f).lift, "终点不受距离影响")
    }

    @Test
    fun `关键帧表的时间点是递增的`() {
        var last = -1f
        DropKeys.forEach { (at, _) ->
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
    fun `编排取样在自己的那一段里走`() {
        // 标题：0 – 250ms，整条编排 920ms
        assertEquals(0f, stageAt(0f, 0f, 0, 0f, EnterTimeline.TitleMs.toFloat()), 0.001f)
        assertEquals(1f, stageAt(0.3f, 0f, 0, 0f, EnterTimeline.TitleMs.toFloat()), 0.001f)
    }

    @Test
    fun `编排取样越靠后越晚`() {
        val span = EnterTimeline.TitleMs.toFloat()
        // 取一个两段都还没走完的时刻，才能看出错开
        val first = stageAt(0.2f, 0f, 0, 30f, span)
        val third = stageAt(0.2f, 0f, 2, 30f, span)
        assertTrue("第 3 项应该比第 1 项晚：$third < $first", third < first)
    }

    @Test
    fun `编排最多错开固定的档数`() {
        val span = EnterTimeline.TitleMs.toFloat()
        val seventh = stageAt(0.9f, 0f, 7, 30f, span)
        val twentieth = stageAt(0.9f, 0f, 20, 30f, span)
        assertEquals(seventh, twentieth, 0.001f)
    }

    @Test
    fun `编排取样不会跑到段外`() {
        val span = EnterTimeline.TitleMs.toFloat()
        assertEquals(0f, stageAt(0f, 400f, 0, 0f, span), 0.001f)
        assertEquals(1f, stageAt(1f, 400f, 0, 0f, span), 0.001f)
    }
}
