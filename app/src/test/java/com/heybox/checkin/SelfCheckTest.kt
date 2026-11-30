package com.heybox.checkin

import com.heybox.checkin.data.CheckItem
import com.heybox.checkin.data.selfCheckText
import org.junit.Assert.assertEquals
import org.junit.Test

class SelfCheckTest {

    @Test
    fun `复制结果按 ok 打勾或叉，并带上说明`() {
        val text = selfCheckText(
            listOf(
                CheckItem("登录状态", true, "正常"),
                CheckItem("通知权限", false, "未允许"),
            ),
        )
        assertEquals("盒签自检\n✓ 登录状态：正常\n✕ 通知权限：未允许\n", text)
    }
}
