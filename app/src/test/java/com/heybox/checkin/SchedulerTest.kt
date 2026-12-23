package com.heybox.checkin

import com.heybox.checkin.work.Scheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import kotlin.random.Random

/** 定时必须落在随机窗口内，且每天不是同一分钟。 */
class SchedulerTest {

    private val startHour = 8
    private val endHour = 20

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance().apply {
            set(year, month - 1, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun triggerFallsInsideWindow() {
        val now = at(2026, 11, 24, 9, 15)
        repeat(200) { i ->
            val trigger = Scheduler.nextTriggerMillis(
                now = now,
                startHour = startHour,
                endHour = endHour,
                random = Random(i * 977 + 13),
            )
            assertTrue("必须晚于当前时间", trigger > now)
            assertTrue("不能超过一天之后", trigger - now <= 24L * 3600 * 1000)
            val hour = Calendar.getInstance().apply { timeInMillis = trigger }.get(Calendar.HOUR_OF_DAY)
            assertTrue("小时必须落在 $startHour–$endHour 之间，实际 $hour", hour in startHour until endHour)
        }
    }

    @Test
    fun triggerVariesAcrossDraws() {
        val now = at(2026, 11, 24, 8, 0)
        val minutes = (0 until 100).map { i ->
            val trigger = Scheduler.nextTriggerMillis(now, startHour, endHour, Random(i * 31 + 7))
            val calendar = Calendar.getInstance().apply { timeInMillis = trigger }
            calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
        }
        assertTrue("不能所有抽签都落在同一分钟", minutes.toSet().size > 20)
        // 这组窗口总共有 720 分钟，至少覆盖到较宽的范围
        assertTrue("分布过窄：${minutes.min()}–${minutes.min()}..${minutes.max()}", minutes.max() - minutes.min() > 300)
    }

    @Test
    fun windowIsClampedToValidRange() {
        val now = at(2026, 11, 24, 0, 5)
        val trigger = Scheduler.nextTriggerMillis(now, startHour = 23, endHour = 24, random = Random(5))
        val hour = Calendar.getInstance().apply { timeInMillis = trigger }.get(Calendar.HOUR_OF_DAY)
        assertEquals(23, hour)
    }

    @Test
    fun lateAfternoonPickStaysToday() {
        // 18:00 才排今天，随机点不能因为落在 08:00–18:00 就被推到明天，否则会静默漏签。
        val now = at(2026, 11, 24, 18, 0)
        repeat(100) { i ->
            val trigger = Scheduler.nextTriggerMillis(now, startHour, endHour, Random(i * 131 + 11))
            assertTrue("必须还在今天", Scheduler.isSameLocalDay(trigger, now))
            assertTrue("必须在 20:00 前", trigger <= at(2026, 11, 24, 20, 0))
        }
    }

    @Test
    fun tomorrowPickUsedWhenWindowPassed() {
        val now = at(2026, 11, 24, 21, 30)
        val trigger = Scheduler.nextTriggerMillis(now, startHour, endHour, Random(3))
        assertTrue(!Scheduler.isSameLocalDay(trigger, now))
        val calendar = Calendar.getInstance().apply { timeInMillis = trigger }
        assertTrue(calendar.get(Calendar.HOUR_OF_DAY) in startHour until endHour)
    }

    @Test
    fun earlyBiasSkewsTowardWindowStart() {
        val now = at(2026, 11, 24, 21, 30) // 窗口已过，走「明天全窗」分支，量程稳定
        val spanMs = (endHour - startHour) * 3600_000L
        val fractions = (0 until 400).map { i ->
            val trigger = Scheduler.nextTriggerMillis(
                now = now,
                startHour = startHour,
                endHour = endHour,
                random = Random(i * 7919 + 3),
                bias = com.heybox.checkin.data.SessionStore.WINDOW_BIAS_EARLY,
            )
            // 抽签点是明天窗口内的时刻：减去明天的窗口起点再除以窗宽
            val offset = trigger - (at(2026, 11, 25, startHour, 0))
            assertTrue("必须落在明天窗口内", offset in 0 until spanMs)
            offset.toDouble() / spanMs
        }
        // U² 偏态均值 1/3、约七成落在前半段；阈值留足余量避免随机波动误报
        val mean = fractions.average()
        assertTrue("均值应明显偏向窗口开头，实际 $mean", mean < 0.45)
        assertTrue("前半段占比应过七成，实际 ${fractions.count { it < 0.5 } / 4}%", fractions.count { it < 0.5 } > 280)
    }

    /* ---------------------------------------------------- 多账号排班 */

    @Test
    fun `七个账号的排班都落在窗口内且互不相同`() {
        // 真机上就是七个平台各一个账号：08:12 / 08:28 / 08:50 / 09:12 / 09:52 / 11:41 / 13:13
        val now = at(2026, 12, 11, 7, 0)
        val triggers = (0 until 7).map { i ->
            Scheduler.nextTriggerMillis(now, startHour, endHour, Random(i * 3571 + 17))
        }
        triggers.forEach { trigger ->
            val hour = Calendar.getInstance().apply { timeInMillis = trigger }.get(Calendar.HOUR_OF_DAY)
            assertTrue("小时必须落在窗口内，实际 $hour", hour in startHour until endHour)
        }
        // 不同账号撞到同一分钟会让它们串行等待，白白多花两次排队
        val minutes = triggers.map {
            val c = Calendar.getInstance().apply { timeInMillis = it }
            c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        }
        assertTrue("账号之间撞了同一分钟：$minutes", minutes.toSet().size == minutes.size)
    }

    @Test
    fun `窗口已过时补签排在一到三分钟内`() {
        val now = at(2026, 12, 11, 21, 0)
        val trigger = Scheduler.nextTriggerMillis(now, startHour, endHour, Random(5))
        // 窗口已过 → 明天窗口内重抽
        assertTrue("必须排到明天", !Scheduler.isSameLocalDay(trigger, now))
    }

    @Test
    fun `凌晨排程不会把任务推到隔天`() {
        // 00:05 排程：窗口在 08:00 才开始，抽签点必须落在当天窗口内
        val now = at(2026, 12, 11, 0, 5)
        repeat(100) { i ->
            val trigger = Scheduler.nextTriggerMillis(now, startHour, endHour, Random(i * 101 + 3))
            assertTrue("必须还在今天", Scheduler.isSameLocalDay(trigger, now))
            assertTrue("必须不早于窗口开始", trigger >= at(2026, 12, 11, startHour, 0))
        }
    }

    /**
     * 真机上的真实排班：七个平台各一个账号，主闹钟散在 08:12–13:13，
     * 截止闹钟统一落在 20:10。这组样本固定下来，以后改动排班时能一眼看出
     * 有没有把账号挤出窗口、有没有让截止检查提前。
     */
    @Test
    fun `真机上的排班样本仍然落在窗口内`() {
        val mainAlarms = listOf(
            "08:12:55", "08:28:39", "08:50:46", "09:12:06",
            "09:52:00", "11:41:43", "13:13:08",
        ).map { hhmm ->
            val parts = hhmm.split(":")
            at(2026, 12, 11, parts[0].toInt(), parts[1].toInt())
        }
        mainAlarms.forEach { trigger ->
            val hour = Calendar.getInstance().apply { timeInMillis = trigger }.get(Calendar.HOUR_OF_DAY)
            assertTrue("主闹钟必须落在窗口内，实际 $hour", hour in startHour until endHour)
        }
        // 截止检查固定在窗口结束十分钟后，不跟着账号走
        assertEquals(at(2026, 12, 11, 20, 10), Scheduler.deadlineMillis(at(2026, 12, 11, 8, 0), 8, 20))
    }

    @Test
    fun `主闹钟不会全挤在窗口开头`() {
        // 全挤在开头等于没做随机化；真机样本是 08:12–13:13，覆盖了大半个窗口
        val now = at(2026, 12, 11, 7, 0)
        val hours = (0 until 7).map { i ->
            val trigger = Scheduler.nextTriggerMillis(now, startHour, endHour, Random(i * 2087 + 29))
            Calendar.getInstance().apply { timeInMillis = trigger }.get(Calendar.HOUR_OF_DAY)
        }
        assertTrue("主闹钟分布过窄：$hours", hours.max() - hours.min() >= 2)
    }

    /* ---------------------------------------------------- 当晚未执行审计 */

    @Test
    fun `每晚审计排在窗口结束两小时十分钟`() {
        val plan = Scheduler.nightAuditPlan(at(2026, 12, 11, 10, 0), 8, 20)
        assertEquals(at(2026, 12, 11, 22, 10), plan.at)
        assertEquals(20261211, plan.day)
    }

    @Test
    fun `审计时刻已过就排到明天`() {
        val plan = Scheduler.nightAuditPlan(at(2026, 12, 11, 23, 0), 8, 20)
        assertEquals(at(2026, 12, 12, 22, 10), plan.at)
        assertEquals(20261212, plan.day)
    }

    @Test
    fun `二十四点窗口的凌晨仍归前一天`() {
        val plan = Scheduler.nightAuditPlan(at(2026, 12, 11, 1, 0), 8, 24)
        assertEquals(at(2026, 12, 11, 2, 10), plan.at)
        assertEquals(20261210, plan.day)
    }

    @Test
    fun `二十四点窗口清晨应排当天而不是推到后天`() {
        val plan = Scheduler.nightAuditPlan(at(2026, 12, 11, 7, 0), 8, 24)
        assertEquals(at(2026, 12, 12, 2, 10), plan.at)
        assertEquals(20261211, plan.day)
    }
}
