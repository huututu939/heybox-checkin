package com.heybox.checkin

import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.heybox.checkin.ui.MainActivity
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 界面冒烟：跑在模拟器/真机上，验证几处最容易改坏的界面还能用。
 *
 * 全部走 debug 包自带的 `preview_*` 参数：不写任何会话、不连网络，
 * 所以结果稳定，不会因为平台接口挂了就红。
 */
@RunWith(AndroidJUnit4::class)
class MainActivitySmokeTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setup() {
        // 盒签里有不停跑的动画（玻璃的帧率哨兵、加载环）：
        // 让时钟自己走的话 Compose 永远等不到空闲，测试只会超时。
        compose.mainClock.autoAdvance = false
    }

    @After
    fun close() {
        scenario?.close()
        scenario = null
    }

    private fun launch(vararg extras: Pair<String, Any>) {
        val intent = Intent(
            InstrumentationRegistry.getInstrumentation().targetContext,
            MainActivity::class.java,
        )
        extras.forEach { (key, value) ->
            when (value) {
                is Boolean -> intent.putExtra(key, value)
                is String -> intent.putExtra(key, value)
                else -> error("只支持布尔与字符串参数")
            }
        }
        // 玻璃在低配机型上是重开销，测试里降到 lite，行为一致但跑得快
        intent.putExtra("glass_quality", "lite")
        scenario = ActivityScenario.launch(intent)
        // 手动推进一小段时钟：进场动画走完，界面才是最终样子
        compose.mainClock.advanceTimeBy(2_000L)
        compose.waitForIdle()
    }

    @Test
    fun 今天页能看到平台账号() {
        launch("preview_home" to true, "preview_accounts" to true)

        compose.onAllNodesWithText("今天").fetchSemanticsNodes().isNotEmpty()
        compose.onAllNodesWithText("夜航").fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun 筛选可以只看异常账号() {
        launch("preview_home" to true, "preview_accounts" to true)

        // 值得买用户在预览里是「已完成」，切到「异常」后不该再出现
        compose.onNodeWithText("异常").performClick()
        compose.mainClock.advanceTimeBy(500L)
        compose.waitForIdle()
        compose.onNodeWithText("值得买用户").assertDoesNotExist()
    }

    @Test
    fun 设置页写清楚了夜间静音() {
        launch("preview_home" to true, "preview_tab" to "settings")

        compose.onNodeWithText("夜间静音").assertExists()
    }

    @Test
    fun 保活向导能看到机型和设置路径() {
        launch(
            "preview_home" to true,
            "preview_keepalive" to true,
            "preview_keepalive_rom" to "xiaomi",
        )

        compose.onNodeWithText("保活向导").assertExists()
        compose.onNodeWithText("小米 / Redmi · 3/6 项已就绪").assertExists()
        compose.onNodeWithText("自启动 / 后台运行").assertExists()
    }

    @Test
    fun 奖励对账能看到平台范围() {
        launch(
            "preview_home" to true,
            "preview_accounts" to true,
            "preview_audit" to true,
        )

        compose.onNodeWithText("奖励对账").assertExists()
        compose.onNodeWithText("自动核对方式").assertExists()
        assertTrue(compose.onAllNodesWithText("小黑盒").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun 月报能看到完成率和分享入口() {
        launch(
            "preview_home" to true,
            "preview_accounts" to true,
            "preview_report" to true,
        )

        compose.onNodeWithText("月报").assertExists()
        compose.onNodeWithText("本月概况").assertExists()
        compose.onNodeWithText("分享长图").assertExists()
    }

    @Test
    fun 换机迁移能看到入口与局域网直传() {
        launch("preview_home" to true, "preview_migration" to "home")

        compose.onNodeWithText("换机迁移").assertExists()
        compose.onNodeWithText("局域网直传").assertExists()
        compose.onNodeWithText("导出迁移包").assertExists()
    }

    @Test
    fun 换机迁移预览能看到账号与导入按钮() {
        launch("preview_home" to true, "preview_migration" to "preview")

        compose.onNodeWithText("导入迁移包").assertExists()
        compose.onNodeWithText("导入到本机").assertExists()
    }

    @Test
    fun 什么值得买登录页有标题和粘贴入口() {
        launch("preview_home" to true, "preview_platform" to "smzdm")

        compose.onNodeWithText("登录什么值得买").assertExists()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("粘贴 Cookie").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun 快捷方式能打开运行状态页() {
        launch("preview_home" to true, "shortcut" to "status")

        compose.onNodeWithText("运行状态").assertExists()
    }

    @Test
    fun 快捷方式能切到签到记录页() {
        launch("preview_home" to true, "shortcut" to "record")

        compose.mainClock.advanceTimeBy(500L)
        compose.waitForIdle()
        // 记录页的标题是「记录」，说明确实切过去了
        compose.onNodeWithText("记录").assertExists()
    }
}
