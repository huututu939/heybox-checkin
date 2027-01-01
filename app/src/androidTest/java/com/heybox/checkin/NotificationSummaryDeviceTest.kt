package com.heybox.checkin

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.heybox.checkin.data.TodayProgress
import com.heybox.checkin.work.Notifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 成功汇总通知的真机行为：多个账号只保留一条通知并原地更新，单账号保持奖励明细。
 *
 * 通知栏本身没法用 Compose 断言，这里直接读 [NotificationManager.activeNotifications]。
 */
@RunWith(AndroidJUnit4::class)
class NotificationSummaryDeviceTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager = context.getSystemService(NotificationManager::class.java)

    @Before
    fun setup() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                InstrumentationRegistry.getInstrumentation().uiAutomation
                    .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        manager.cancelAll()
        assertTrue("通知权限没有授予，后面的断言都会失败", manager.areNotificationsEnabled())
    }

    /** 通知栏更新偶尔比 notify() 晚一拍，轮询等它出现，避免设备慢时误报。 */
    private fun awaitSummary(
        timeoutMs: Long = 1_000,
        predicate: (StatusBarNotification) -> Boolean = { true },
    ): StatusBarNotification? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            val found = manager.activeNotifications.firstOrNull {
                it.id == Notifications.SUMMARY_ID && predicate(it)
            }
            if (found != null || SystemClock.uptimeMillis() >= deadline) return found
            Thread.sleep(20)
        }
    }

    @Test
    fun 多个账号的成功只在同一条通知里更新进度() {
        Notifications.successSummary(
            context,
            progress = TodayProgress(done = 12, total = 36),
            accountLabel = "哔哩哔哩 · 大号",
            text = "经验 +15 · 硬币 328",
        )
        val first = awaitSummary()
        assertNotNull("汇总通知应该已经发出", first)
        assertEquals("今日签到 · 已完成 12/36", first!!.title())
        assertEquals("点开看今日进度", first.text())
        assertEquals(12, first.notification.extras.getInt(Notification.EXTRA_PROGRESS, -1))
        assertEquals(36, first.notification.extras.getInt(Notification.EXTRA_PROGRESS_MAX, -1))

        // 第二个账号完成：还是同一条，不新增
        Notifications.successSummary(context, progress = TodayProgress(done = 13, total = 36))
        val second = awaitSummary { it.title() == "今日签到 · 已完成 13/36" }
        assertNotNull("同一条通知应该原地更新到 13/36", second)
        val sameId = manager.activeNotifications.filter { it.id == Notifications.SUMMARY_ID }
        assertEquals("同一编号只应该有一条通知", 1, sameId.size)
        assertEquals("今日签到 · 已完成 13/36", sameId.single().title())
    }

    @Test
    fun 全部完成时换成全部完成的标题() {
        Notifications.successSummary(context, progress = TodayProgress(done = 35, total = 36))
        Notifications.successSummary(context, progress = TodayProgress(done = 36, total = 36))

        val notification = awaitSummary { it.title() == "今日签到全部完成" }
        assertNotNull("全部完成时应该换成全部完成的标题", notification)
        assertEquals("36 个账号都签好了 · 点开看今日收益", notification!!.text())
        assertNoProgress(notification)
    }

    @Test
    fun 单个账号保留账号名与奖励明细() {
        Notifications.successSummary(
            context,
            progress = TodayProgress(done = 1, total = 1),
            accountLabel = "小黑盒 · 账号 1",
            text = "经验 +135 · H币 +420 · 电池 +2",
        )

        val notification = awaitSummary()
        assertNotNull("单账号完成通知应该已经发出", notification)
        assertEquals("今日签到完成 · 小黑盒 · 账号 1", notification!!.title())
        assertEquals("经验 +135 · H币 +420 · 电池 +2", notification.text())
        assertNoProgress(notification)
    }

    /** 没设置进度时系统可能仍带 -1 的占位值，这里只断言「没有有效进度」。 */
    private fun assertNoProgress(notification: android.service.notification.StatusBarNotification) {
        val extras = notification.notification.extras
        assertFalse("不应显示进度条", extras.getInt(Notification.EXTRA_PROGRESS, -1) > 0)
        assertFalse("不应显示进度条", extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0)
    }
}

private fun android.service.notification.StatusBarNotification.title(): String =
    notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()

private fun android.service.notification.StatusBarNotification.text(): String =
    notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
