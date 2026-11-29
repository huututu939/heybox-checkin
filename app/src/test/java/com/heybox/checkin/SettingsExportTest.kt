package com.heybox.checkin

import com.heybox.checkin.data.SettingsExport
import com.heybox.checkin.data.SharedSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsExportTest {

    @Test
    fun `导出再导入保持一致`() {
        val config = SharedSettings(
            scheduled = true,
            startHour = 9,
            endHour = 21,
            shares = setOf("1", "31"),
            hideFromRecents = true,
            appearance = "dark",
        )
        assertEquals(config, SettingsExport.decode(SettingsExport.encode(config)))
    }

    @Test
    fun `认不出的文本返回空`() {
        assertNull(SettingsExport.decode("随便一段文字"))
        assertNull(SettingsExport.decode(""))
    }

    @Test
    fun `时段越界会夹回合理范围`() {
        val config = SettingsExport.decode("盒签配置 v1\nwindow=25:24\ndaily=on")!!
        assertTrue(config.startHour in 0..23)
        assertTrue(config.endHour in (config.startHour + 1)..24)
    }

    @Test
    fun `24点结束的窗口导入后不缩水`() {
        val config = SettingsExport.decode("盒签配置 v1\nwindow=23:00-24:00")!!
        assertEquals(23, config.startHour)
        assertEquals(24, config.endHour)
    }

    @Test
    fun `未知分享项和外观会被忽略`() {
        val config = SettingsExport.decode("盒签配置 v1\nshares=1,99,abc\nappearance=rainbow")!!
        assertEquals(setOf("1"), config.shares)
        assertEquals("auto", config.appearance)
    }

    @Test
    fun `缺省行按默认值处理`() {
        val config = SettingsExport.decode("盒签配置 v1")!!
        assertTrue(!config.scheduled)
        assertEquals(8, config.startHour)
        assertEquals(20, config.endHour)
        assertEquals("auto", config.appearance)
    }

    @Test
    fun `通知偏好在配置里往返`() {
        val config = SharedSettings(
            scheduled = true,
            startHour = 8,
            endHour = 20,
            shares = emptySet(),
            hideFromRecents = false,
            appearance = "auto",
            successNotify = false,
            nightQuiet = true,
        )
        assertEquals(config, SettingsExport.decode(SettingsExport.encode(config)))
    }

    @Test
    fun `旧配置文本缺通知行时按默认值`() {
        val config = SettingsExport.decode("盒签配置 v1\ndaily=on")!!
        assertTrue(config.successNotify)
        assertTrue(!config.nightQuiet)
    }

    @Test
    fun `抽签样式在配置里往返且旧文本退回均匀`() {
        val early = SharedSettings(
            scheduled = true,
            startHour = 8,
            endHour = 20,
            shares = emptySet(),
            hideFromRecents = false,
            appearance = "auto",
            windowBias = com.heybox.checkin.data.SessionStore.WINDOW_BIAS_EARLY,
        )
        assertEquals(early, SettingsExport.decode(SettingsExport.encode(early)))
        // 旧版本文本没有 windowBias 行 → 全天散布；认不出也退回 uniform
        assertEquals(
            com.heybox.checkin.data.SessionStore.WINDOW_BIAS_UNIFORM,
            SettingsExport.decode("盒签配置 v1\ndaily=on")!!.windowBias,
        )
        assertEquals(
            com.heybox.checkin.data.SessionStore.WINDOW_BIAS_UNIFORM,
            SettingsExport.decode("盒签配置 v1\nwindowBias=weird")!!.windowBias,
        )
    }
}
