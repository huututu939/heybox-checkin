package com.heybox.checkin

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 系统入口的声明护栏。
 *
 * 磁贴与桌面快捷方式都不在 App 界面里：声明漏了或写错了，系统里就静默不出现，
 * 代码也照样编译通过。这里把 Manifest 与 shortcuts.xml 的关键声明钉死。
 */
class ShortcutManifestTest {

    /** 从当前目录往上找带 app/src/main/AndroidManifest.xml 的那层。 */
    private fun findRepoRoot(): File {
        var dir = File("").absoluteFile
        while (dir.parentFile != null) {
            if (File(dir, "app/src/main/AndroidManifest.xml").exists()) return dir
            dir = dir.parentFile
        }
        error("找不到仓库根目录（app/src/main/AndroidManifest.xml）")
    }

    private val manifest: String by lazy {
        File(findRepoRoot(), "app/src/main/AndroidManifest.xml").readText()
    }

    private val shortcuts: String by lazy {
        File(findRepoRoot(), "app/src/main/res/xml/shortcuts.xml").readText()
    }

    @Test
    fun `Manifest 里声明了快捷设置磁贴`() {
        assertTrue("缺少磁贴服务声明", manifest.contains(".work.CheckInTileService"))
        assertTrue("磁贴缺少 QS_TILE 的 intent-filter", manifest.contains("android.service.quicksettings.action.QS_TILE"))
        assertTrue("磁贴缺少绑定权限", manifest.contains("android.permission.BIND_QUICK_SETTINGS_TILE"))
    }

    @Test
    fun `Manifest 里注册了静态快捷方式`() {
        // 没有这条 meta-data，shortcuts.xml 根本不生效：长按图标会是空的
        assertTrue("缺少 android.app.shortcuts 声明", manifest.contains("android.app.shortcuts"))
        assertTrue("缺少 shortcuts.xml 引用", manifest.contains("@xml/shortcuts"))
    }

    @Test
    fun `快捷方式的 meta-data 挂在 activity 上而不是 application 上`() {
        // 挂在 application 下系统读不到：编译能过，长按图标却只弹出「应用信息」。
        // 这个坑不好靠肉眼发现，所以在这里钉死。
        val activityStart = manifest.indexOf("android:name=\".ui.MainActivity\"")
        val activityEnd = manifest.indexOf("</activity>", activityStart)
        assertTrue("没找到 MainActivity 的声明", activityStart >= 0 && activityEnd > activityStart)
        val activityBlock = manifest.substring(activityStart, activityEnd)
        assertTrue(
            "android.app.shortcuts 必须挂在 activity 上",
            activityBlock.contains("android.app.shortcuts"),
        )
        val applicationBlock = manifest.replace(activityBlock, "")
        assertTrue(
            "android.app.shortcuts 不该挂在 application 上",
            !applicationBlock.contains("android.app.shortcuts"),
        )
    }

    @Test
    fun `三个快捷方式都在`() {
        listOf("run_all", "status", "record").forEach { id ->
            assertTrue("缺少快捷方式 $id", shortcuts.contains("android:shortcutId=\"$id\""))
        }
    }

    @Test
    fun `快捷方式都指向 MainActivity 并带区分用的 extra`() {
        assertTrue(
            "快捷方式没有指向 MainActivity",
            shortcuts.contains("com.heybox.checkin.ui.MainActivity"),
        )
        assertTrue("快捷方式没有区分用的 extra", shortcuts.contains("android:name=\"shortcut\""))
    }

    @Test
    fun `快捷方式的图标资源都在`() {
        listOf("ic_shortcut_run", "ic_shortcut_status", "ic_shortcut_record").forEach { name ->
            assertTrue("缺少图标 $name", shortcuts.contains("@drawable/$name"))
            assertTrue(
                "图标 $name 不存在",
                File(findRepoRoot(), "app/src/main/res/drawable/$name.xml").exists(),
            )
        }
    }
}
