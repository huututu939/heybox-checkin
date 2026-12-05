package com.heybox.checkin

import com.heybox.checkin.ui.footerText
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首启页的两道门槛：勾选同意 + 读满 5 秒。
 *
 * 这段逻辑只决定底部那行小字，真正把关在 Compose 侧；这里锁住文案规则，
 * 免得以后改文案时把「还剩几秒」或「勾选后才能进入」写反。
 */
class WelcomeNoticeTest {

    @Test
    fun countdownTextShowsRemainingSeconds() {
        val text = footerText(agreed = true, remaining = 3)
        assertTrue(text.contains("3"))
        assertTrue(text.contains("剩余"))
    }

    @Test
    fun notAgreedShowsPromptToCheck() {
        val text = footerText(agreed = false, remaining = 0)
        assertTrue(text.contains("勾选"))
    }

    @Test
    fun agreedAndFinishedShowsVersion() {
        val text = footerText(agreed = true, remaining = 0)
        assertTrue(text.contains("同意"))
        assertTrue(text.contains("v"))
    }
}
