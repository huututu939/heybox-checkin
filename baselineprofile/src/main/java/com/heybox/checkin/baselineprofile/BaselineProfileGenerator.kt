package com.heybox.checkin.baselineprofile

import android.content.Intent
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 生成盒签的 Baseline Profile：冷启动 → 首页 → 设置 → 保活向导。
 *
 * preview_home / preview_accounts 只在 debug 和 benchmark 构建打开，
 * 这样采集不需要真实账号，release 包也不会带上预览入口。
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() {
        rule.collect(
            packageName = PACKAGE,
            includeInStartupProfile = true,
        ) {
            pressHome()
            startActivityAndWait(
                Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    setClassName(PACKAGE, "$PACKAGE.ui.MainActivity")
                    putExtra("preview_home", true)
                    putExtra("preview_accounts", true)
                },
            )
            device.waitForIdle()

            // 设置页 → 保活向导
            device.findObject(By.text("设置"))?.click()
            device.wait(Until.hasObject(By.text("保活向导")), 5_000)
            device.findObject(By.text("保活向导"))?.click()
            device.waitForIdle()

            // 再走一次冷启动，让首页首帧也进入 profile
            pressHome()
            startActivityAndWait()
            device.waitForIdle()
        }
    }

    private companion object {
        const val PACKAGE = "com.heybox.checkin"
    }
}
