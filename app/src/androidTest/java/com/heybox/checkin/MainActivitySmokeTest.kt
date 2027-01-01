package com.heybox.checkin

import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.heybox.checkin.ui.MainActivity
import com.heybox.checkin.ui.ToastCenter
import com.heybox.checkin.ui.ToastKind
import org.junit.After
import org.junit.Assert.assertEquals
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
    fun 今天页按状态分组显示已完成() {
        launch("preview_home" to true, "preview_accounts" to true)

        // 2.9.0 把筛选胶囊换成分组：预览账号今天都完成了，应该能看到「已完成」组
        compose.onAllNodesWithText("已完成").fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun 全局搜索能直接打开并显示账号结果() {
        launch(
            "preview_home" to true,
            "preview_accounts" to true,
            "preview_search" to true,
            "preview_search_query" to "夜航",
        )

        compose.onNodeWithTag("global_search_field").assertExists()
        assertTrue(compose.onAllNodesWithText("夜航").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun 成就页点年度报告能打开() {
        val year = java.time.LocalDate.now().year
        launch("preview_home" to true, "preview_achievements" to true)

        // 年度报告是从成就页里点开的二级页：这里守的是页面栈的层级顺序，
        // 曾经把成就页排在年度报告前面，点了卡片页面切不过去。
        compose.onNodeWithText("$year 年度报告").performClick()
        compose.mainClock.advanceTimeBy(1_500L)
        compose.waitForIdle()

        compose.onNodeWithText("$year · 你的签到年报").assertExists()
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
        compose.onNodeWithText("小米 / Redmi").assertExists()
        compose.onNodeWithText("项待处理").assertExists()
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
        assertTrue(
            compose.onAllNodesWithText("小黑盒", substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun 月报能看到完成率和分享入口() {
        launch(
            "preview_home" to true,
            "preview_accounts" to true,
            "preview_report" to true,
        )

        compose.onNodeWithText("月报").assertExists()
        compose.onNodeWithText("该月概况").assertExists()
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
    fun vivo社区登录页有标题和粘贴入口() {
        launch("preview_home" to true, "preview_platform" to "vivo")

        compose.onNodeWithText("登录vivo社区").assertExists()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("粘贴 Cookie").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun 再漫画登录页有标题和粘贴入口() {
        launch("preview_home" to true, "preview_platform" to "zaimanhua")

        compose.onNodeWithText("登录再漫画").assertExists()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("粘贴 Cookie").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun 起点登录页有标题和凭据说明() {
        launch("preview_home" to true, "preview_platform" to "qidian")

        compose.onNodeWithText("登录起点读书").assertExists()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("在起点读书 App 的「福利中心」抓包一次。")
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun 百度网盘登录页有标题() {
        launch("preview_home" to true, "preview_platform" to "baidupan")

        compose.onNodeWithText("登录百度网盘").assertExists()
    }

    @Test
    fun WorkBuddy登录页有标题和授权说明() {
        launch("preview_home" to true, "preview_platform" to "workbuddy")

        compose.onNodeWithText("登录WorkBuddy").assertExists()
        compose.onNodeWithText("国内版").assertExists()
        compose.onNodeWithText("国际版").assertExists()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("正在申请登录授权…").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("申请登录授权失败，请检查网络后重试")
                    .fetchSemanticsNodes().isNotEmpty() ||
                // 网络正常时申请很快就成功，进入网页授权页：此时「正在申请」已经收起
                compose.onAllNodesWithText("复制链接").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("国际版").performClick()
        compose.onNodeWithText("登录WorkBuddy").assertExists()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("正在申请登录授权…").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("申请登录授权失败，请检查网络后重试")
                    .fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("复制链接").fetchSemanticsNodes().isNotEmpty()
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
        // （底栏那个「记录」标签也算，所以不能断言「只有一个」）
        assertTrue(compose.onAllNodesWithText("记录").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun 自定义配方页能打开() {
        launch("preview_custom_recipe" to true)

        compose.onNodeWithText("自定义配方").assertExists()
        compose.onNodeWithText("粘贴 / 导入 YAML").assertExists()
    }

    @Test
    fun Agent模式页能看到电脑怎么连与安装提示() {
        launch("preview_agent_mode" to true)

        compose.onNodeWithText("Agent 模式").assertExists()
        compose.onNodeWithText("电脑怎么连（首次）").assertExists()
        compose.onNodeWithText("复制安装提示").assertExists()
    }

    @Test
    fun 点一下执行按钮会用顶部胶囊提示要按住() {
        // 长按只留给「重跑全部」（全部完成后）：有待签到时的「执行 N 个待签到」是单击
        launch("preview_home" to true, "preview_accounts" to true, "preview_all_done" to true)

        // 注意不能 performClick：那个走语义 onClick，等于屏幕阅读器双击，会直接执行。
        // 这里要的是真实手指点一下（按下立刻抬起），只能注入触摸。
        compose.onNodeWithTag("hold_confirm_button").performTouchInput { click() }

        var seen = false
        var round = 0
        while (round < 12 && !seen) {
            compose.mainClock.advanceTimeBy(300L)
            compose.waitForIdle()
            Thread.sleep(120)
            seen = compose.onAllNodesWithText("按住不放才能执行").fetchSemanticsNodes().isNotEmpty()
            round++
        }
        assertTrue("点一下执行按钮后没有出现按住提示", seen)
    }

    @Test
    fun 顶部胶囊提示能显示() {
        launch("preview_home" to true)

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            ToastCenter.show(
                InstrumentationRegistry.getInstrumentation().targetContext,
                "测试提示",
                ToastKind.Info,
                // 停久一点：胶囊默认 2.4 秒后自己收起，慢机器上渲染一轮就到期了，
                // 断言前提示已经被收走，测试会莫名其妙地红
                holdMs = 120_000,
            )
        }
        // 提示要先落下来（动画），再过 110ms 文字才出现；
        // 系统的动画倍率会把这段拉长，所以多等几轮，一出现就断言
        var seen = false
        var round = 0
        while (round < 12 && !seen) {
            compose.mainClock.advanceTimeBy(300L)
            compose.waitForIdle()
            Thread.sleep(120)
            seen = compose.onAllNodesWithText("测试提示").fetchSemanticsNodes().isNotEmpty()
            round++
        }
        assertTrue("顶部胶囊提示没出现", seen)
    }

    /**
     * 从今天页的账号卡进详情再返回，
     * 今天页必须原样留在那儿，不能把整页进场重播一遍。
     *
     * 重播的表现是头部的汇总数字从 0 重新数起：那个 11 会变成 0，
     * 页面上就只剩「今天已完成 11 个」这一个 11。
     * 这条护栏守的是「页面内容只能有一个调用点」那条规矩——
     * 调用点一变，这一层的组合会被拆掉重建，remember 全丢。
     */
    @Test
    fun 从账号卡进详情再返回不重播整页进场() {
        launch("preview_home" to true, "preview_accounts" to true)

        // 头部汇总数字（数字跟着预览账号数走）。摘要行可能在首屏外，不把它当必要条件。
        // 大数字现在用 OdometerNumber 画在 Canvas 上，读屏语义是 contentDescription。
        val nines = compose.onAllNodesWithContentDescription("11").fetchSemanticsNodes().size
        assertTrue("今天的汇总数字没出来（预览数据变了？）", nines >= 1)

        // 点开账号卡 → 详情页从卡片矩形长出来
        // （点的是卡片里的名字：点击动作在卡片上，触摸落在文字上照样触发。
        // 新版今天页 Hero 更高，阿岚这一行可能被悬浮底栏压住，用语义点击避开遮挡。）
        compose.onAllNodesWithText("阿岚")[0].performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(1500L)
        compose.waitForIdle()
        val backs = compose.onAllNodesWithContentDescription("返回")
        assertTrue("详情页没有返回按钮", backs.fetchSemanticsNodes().isNotEmpty())

        // 返回：一路上汇总数字都得在，不许被重播重置
        backs[0].performClick()
        var lost = 0
        repeat(40) {
            compose.mainClock.advanceTimeBy(60L)
            compose.waitForIdle()
            if (compose.onAllNodesWithContentDescription("11").fetchSemanticsNodes().size < nines) lost++
        }
        assertEquals("返回时今天页的整页进场被重播了", 0, lost)
    }
    @Test
    fun 自定义配方页能切到脚本并进入导入() {
        launch("preview_custom_recipe" to true)

        compose.onNodeWithText("脚本").performClick()
        compose.mainClock.advanceTimeBy(600L)
        compose.waitForIdle()
        compose.onNodeWithText("粘贴 / 导入脚本 YAML").assertExists()

        compose.onNodeWithText("粘贴 / 导入脚本 YAML").performClick()
        compose.mainClock.advanceTimeBy(600L)
        compose.waitForIdle()
        compose.onNodeWithText("粘贴脚本").assertExists()
        compose.onNodeWithText("解析并校验").assertExists()
    }

}
