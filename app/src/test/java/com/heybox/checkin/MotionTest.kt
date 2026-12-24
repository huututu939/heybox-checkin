package com.heybox.checkin

import com.heybox.checkin.ui.EnterGate
import com.heybox.checkin.ui.Motion
import com.heybox.checkin.ui.MotionToken
import com.heybox.checkin.ui.rubberBand
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/**
 * 弹簧 token 与进场闸门。
 *
 * 参数是动效原型里跟用户一起调定的「活泼」档，钉住它们防止手滑改漂；
 * 换算与缩放规则同样锁住——系统动画倍率为 0 时必须直接到位。
 */
class MotionTest {

    private fun assertClose(expected: Float, actual: Float, tolerance: Float = 0.01f, message: String) {
        assertTrue("$message：期望 $expected，实际 $actual", kotlin.math.abs(expected - actual) <= tolerance)
    }

    @Test
    fun `活泼档六个 token 数值定稿`() {
        assertClose(0.20f, MotionToken.Press.response, message = "Press response")
        assertClose(0.48f, MotionToken.Press.damping, message = "Press damping")
        assertClose(0.30f, MotionToken.Control.response, message = "Control response")
        assertClose(0.58f, MotionToken.Control.damping, message = "Control damping")
        assertClose(0.42f, MotionToken.Bounce.response, message = "Bounce response")
        assertClose(0.52f, MotionToken.Bounce.damping, message = "Bounce damping")
        assertClose(0.46f, MotionToken.Page.response, message = "Page response")
        assertClose(0.68f, MotionToken.Page.damping, message = "Page damping")
        assertClose(0.40f, MotionToken.Sheet.response, message = "Sheet response")
        assertClose(0.62f, MotionToken.Sheet.damping, message = "Sheet damping")
        assertClose(0.35f, MotionToken.Settle.response, message = "Settle response")
        assertClose(1.00f, MotionToken.Settle.damping, message = "Settle damping")
    }

    @Test
    fun `response 换算成弹簧刚度`() {
        // k = (2π / response)²
        val expected = ((2.0 * PI / 0.20).toFloat() * (2.0 * PI / 0.20).toFloat())
        assertClose(expected, MotionToken.Press.stiffness(1f), tolerance = 0.5f, message = "Press 刚度")
        assertTrue("周期越短越硬", MotionToken.Bounce.stiffness(1f) < MotionToken.Press.stiffness(1f))
        assertTrue("周期越长越软", MotionToken.Bounce.stiffness(1f) < MotionToken.Control.stiffness(1f))
        assertTrue("页面与弹窗都有轻过冲", MotionToken.Page.damping < 1f && MotionToken.Sheet.damping < 1f)
        assertEqualsExact("数字滚动不过冲", 1f, MotionToken.Settle.damping)
    }

    @Test
    fun `系统倍率缩放弹簧与时长`() {
        val full = MotionToken.Page.stiffness(1f)
        val half = MotionToken.Page.stiffness(0.5f)
        // 周期减半 → 刚度变四倍
        assertClose(full * 4f, half, tolerance = 0.5f, message = "倍率 0.5 刚度翻四倍")
        assertEqualsInt(0, Motion.scaledMs(920, 0f))
        assertEqualsInt(460, Motion.scaledMs(920, 0.5f))
        assertEqualsInt(1840, Motion.scaledMs(920, 2f))
        assertEqualsInt(0, Motion.scaledMs(920, -1f))
    }

    @Test
    fun `进场闸门按次序错开且同一项不重播`() {
        var now = 0L
        val gate = EnterGate(windowMs = 2_000L, scale = 1f, now = { now })
        assertEqualsLong(300L, gate.consume("title", 300))
        // 同一项再问（重组 / 懒加载回来）不重播
        assertNull(gate.consume("title", 300))
        // 已经过了 100ms：第二项的等待时间随之缩短
        now = 100L
        assertEqualsLong(320L, gate.consume("card", 420))
    }

    @Test
    fun `窗口外才组合出来的项直接到位`() {
        var now = 0L
        val gate = EnterGate(windowMs = 800L, scale = 1f, now = { now })
        now = 801L
        assertNull(gate.consume("late", 300))
    }

    @Test
    fun `闸门的等待时间也吃系统倍率`() {
        var now = 0L
        val gate = EnterGate(windowMs = 800L, scale = 0.5f, now = { now })
        // 400ms × 0.5 = 200ms
        assertEqualsLong(200L, gate.consume("title", 400))
        now = 150L
        // 下一项 600 × 0.5 = 300，已经过了 150
        assertEqualsLong(150L, gate.consume("next", 600))
    }

    @Test
    fun `橡皮筋越拉越费劲且方向跟着走`() {
        // 小位移近似线性：0.55 / (1 + d/limit)
        assertClose(0.55f * 10f / (1f + 10f / 100f), rubberBand(10f, 100f), tolerance = 0.001f, message = "小位移")
        assertTrue("拉得越远越费劲", rubberBand(200f, 100f) < rubberBand(100f, 100f) * 2f)
        assertTrue("反向保持符号", rubberBand(-50f, 100f) < 0f)
        assertClose(0f, rubberBand(0f, 100f), tolerance = 0f, message = "没拉就是 0")
    }

    private fun assertEqualsExact(message: String, expected: Float, actual: Float) {
        assertTrue("$message：期望 $expected，实际 $actual", expected == actual)
    }

    private fun assertEqualsInt(expected: Int, actual: Int) {
        assertTrue("期望 $expected，实际 $actual", expected == actual)
    }

    private fun assertEqualsLong(expected: Long, actual: Long?) {
        assertTrue("期望 $expected，实际 $actual", actual == expected)
    }
}
