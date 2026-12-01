package com.heybox.checkin

import com.heybox.checkin.data.resultMessage
import org.junit.Assert.assertEquals
import org.junit.Test

class PushAccountLabelTest {

    @Test
    fun `推送标题带账号备注名`() {
        val message = resultMessage(
            success = true,
            text = "经验 +90 · H 币 +300",
            accountLabel = "账号 2",
        )
        assertEquals("盒签 · 签到完成 · 账号 2", message.title)
    }

    @Test
    fun `失败与连续漏签也带账号名`() {
        assertEquals(
            "盒签 · 签到失败 · 小号",
            resultMessage(success = false, text = "连接超时", accountLabel = "小号").title,
        )
        assertEquals(
            "盒签 · 连续 3 天没签上 · 小号",
            resultMessage(success = false, text = "连接超时", streak = 3, accountLabel = "小号").title,
        )
    }

    @Test
    fun `没有账号名时标题保持原样`() {
        assertEquals("盒签 · 今日已完成", resultMessage(success = true, text = "今天已完成，跳过").title)
    }
}