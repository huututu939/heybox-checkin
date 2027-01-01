package com.heybox.checkin

import com.heybox.checkin.ui.AccountState
import com.heybox.checkin.ui.barIndexAt
import com.heybox.checkin.ui.barMorphProgress
import com.heybox.checkin.ui.holdFill
import com.heybox.checkin.ui.nextWheelPosition
import com.heybox.checkin.ui.stepDirection
import com.heybox.checkin.ui.swipeActionsFor
import com.heybox.checkin.ui.swipeShouldOpen
import com.heybox.checkin.ui.wheelGhostCount
import com.heybox.checkin.ui.wheelPitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 十条动效里的纯函数：侧滑吸附、长按填充、数字轮、柱图选柱。 */
class MotionExtrasTest {

    @Test
    fun `长按填充前段慢后段追`() {
        assertEquals(0f, holdFill(0f), 0f)
        assertEquals(1f, holdFill(1f), 0f)
        assertEquals(0.72f * 0.5f + 0.28f * 0.25f, holdFill(0.5f), 0.0001f)
        assertTrue("前段比直线慢", holdFill(0.4f) < 0.4f)
        assertTrue("超界的进度被夹住", holdFill(2f) == 1f && holdFill(-1f) == 0f)
    }

    @Test
    fun `步进方向跟着数值增减`() {
        assertEquals(1, stepDirection("07:00", "08:00"))
        assertEquals(-1, stepDirection("22:00", "21:00"))
        assertEquals(1, stepDirection("30", "50"))
        assertEquals(-1, stepDirection("50", "10"))
        assertEquals(1, stepDirection("10", "10"))
    }

    @Test
    fun `侧滑操作跟着账号状态走`() {
        val pending = swipeActionsFor(AccountState.PENDING)
        assertEquals(listOf("run", "pause"), pending.map { it.key })
        assertEquals(listOf("run", "pause"), swipeActionsFor(AccountState.FAILED).map { it.key })
        assertEquals(listOf("run", "pause"), swipeActionsFor(AccountState.DONE).map { it.key })
        assertEquals(listOf("pause"), swipeActionsFor(AccountState.RUNNING).map { it.key })
        assertEquals(listOf("resume"), swipeActionsFor(AccountState.PAUSED).map { it.key })
        assertEquals(listOf("relogin"), swipeActionsFor(AccountState.EXPIRED).map { it.key })
        assertEquals(listOf("relogin"), swipeActionsFor(AccountState.NONE).map { it.key })
        assertEquals("重新登录", swipeActionsFor(AccountState.EXPIRED).first().label)
        assertEquals("登录", swipeActionsFor(AccountState.NONE).first().label)
    }

    @Test
    fun `侧滑按位置加预测速度决定开合`() {
        // 展开 160px：48% = 76.8px
        assertTrue(swipeShouldOpen(-80f, 0f, 160f))
        assertFalse(swipeShouldOpen(-60f, 0f, 160f))
        // 往左甩（负速度）会把还没拖够的也带开
        assertTrue(swipeShouldOpen(-50f, -500f, 160f))
        // 往右甩（正速度）会把已经拖开的也推回去
        assertFalse(swipeShouldOpen(-130f, 700f, 160f))
        assertFalse("展开宽度为 0 时不开", swipeShouldOpen(-10f, -1000f, 0f))
    }

    @Test
    fun `数字轮按方向滚到下一个同位数字`() {
        // 7 往上滚到 0 要经过 8、9、0：位置 7 → 10
        assertEquals(10f, nextWheelPosition(7f, 0, 1), 0f)
        // 往下滚：7 → 0 只退 7 格
        assertEquals(0f, nextWheelPosition(7f, 0, -1), 0f)
        // 从 0 往小滚到 9 是 -1
        assertEquals(-1f, nextWheelPosition(0f, 9, -1), 0f)
        // 滚到一半再从当前位置接着算
        assertEquals(5.4f, nextWheelPosition(2.4f, 5, 1), 0.0001f)
    }

    @Test
    fun `数字轮停留时不叠残影`() {
        assertEquals(0, wheelGhostCount(0f))
        assertEquals(0, wheelGhostCount(0.02f))
        assertEquals(1, wheelGhostCount(0.2f))
        assertEquals(2, wheelGhostCount(0.5f))
        assertEquals(3, wheelGhostCount(1.2f))
    }

    @Test
    fun `数字轮停住时相邻两位落在可见窗外`() {
        val fs = 264f
        // 小米字体：行框高度约 1.34em，比 1.12em 的可见窗还高
        val layout = fs * 1.344f
        val window = maxOf(layout, fs * 1.12f)
        val pitch = wheelPitch(fs, layout)
        assertTrue("间距必须盖过可见窗", pitch > window)
        // 停住时下一位的框顶在窗底之外，上一位的框底在窗顶之外
        assertTrue((window + layout) / 2f - pitch < 0f)
        // 普通字体行框只有 1.05em 时，间距仍然留出滚动余量
        assertTrue(wheelPitch(fs, fs * 1.05f) > fs * 1.12f)
    }

    @Test
    fun `柱图按 x 找最近那根`() {
        assertEquals(0, barIndexAt(0f, 300f, 30))
        assertEquals(14, barIndexAt(145f, 300f, 30))
        assertEquals(29, barIndexAt(299.9f, 300f, 30))
        assertEquals(29, barIndexAt(999f, 300f, 30))
        assertEquals(-1, barIndexAt(10f, 0f, 30))
        assertEquals(-1, barIndexAt(10f, 300f, 0))
    }

    @Test
    fun `柱图重排从选中柱向两边错开`() {
        // 总进度 1 时所有柱子都到位
        for (i in 0 until 10) {
            assertEquals(1f, barMorphProgress(1f, i, picked = 4, count = 10), 0f)
        }
        // 刚起步时选中柱先动，最远的还没动
        val center = barMorphProgress(0.2f, 4, picked = 4, count = 10)
        val far = barMorphProgress(0.2f, 0, picked = 4, count = 10)
        assertTrue(center > far)
        assertEquals(0f, barMorphProgress(0f, 0, picked = null, count = 10), 0f)
    }
}
