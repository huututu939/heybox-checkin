package com.heybox.checkin

import com.heybox.checkin.ui.canContinue
import com.heybox.checkin.ui.footerText
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首启页的两道门槛：勾选同意 + 读满 5 秒。
 *
 * 真正把关在 Compose 侧，这里锁住判定规则与底部只留版本号的约束，
 * 免得以后改文案又把倒计时在按钮和底部各写一遍。
 */
class WelcomeNoticeTest {

    @Test
    fun countdownNotFinishedCannotContinue() {
        assertFalse(canContinue(agreed = true, remaining = 3))
        assertFalse(canContinue(agreed = false, remaining = 3))
    }

    @Test
    fun notAgreedCannotContinue() {
        assertFalse(canContinue(agreed = false, remaining = 0))
    }

    @Test
    fun agreedAndFinishedCanContinue() {
        assertTrue(canContinue(agreed = true, remaining = 0))
    }

    @Test
    fun footerOnlyShowsVersion() {
        val text = footerText()
        assertTrue(text.startsWith("v"))
        assertFalse(text.contains("同意"))
        assertFalse(text.contains("勾选"))
    }
}
