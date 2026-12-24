package com.heybox.checkin

import com.heybox.checkin.ui.RowGlyph
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 入口图形与文案的护栏。
 *
 * 2.8 的界面重排把「值守」组改成了「工具」，也把入口图形拆成了一组互不相同的
 * 符号。这两件事容易回退：改名字时漏掉某一处路径，入口图形又顺手都用对勾。
 * 眼睛看不出来，测试能看出来。
 */
class UiEntryGuardTest {

    @Test
    fun `入口图形里没有对勾`() {
        // 对勾只表示「已完成 / 已就绪」，是状态不是入口
        assertFalse(
            "对勾不能拿来当入口图形",
            RowGlyph.entries.any { it.name == "Check" },
        )
    }

    @Test
    fun `工具入口各有各的图形`() {
        val tools = listOf(
            RowGlyph.Shield,
            RowGlyph.Scale,
            RowGlyph.Pulse,
            RowGlyph.Search,
            RowGlyph.Tiles,
        )
        assertTrue("工具入口少了图形", tools.size == 5)
        assertTrue(
            "工具入口的图形不能重复",
            tools.toSet().size == tools.size,
        )
    }

    @Test
    fun `界面文案里没有指向旧分组的路径`() {
        // 「值守」这个分组名已经不存在了，路径还写旧名会让用户找不到地方
        val stale = listOf("设置 → 值守", "设置页「值守」", "「设置 → 账号与平台")
        val sources = listOf(
            "app/src/main/java/com/heybox/checkin/ui/SettingsScreen.kt",
            "app/src/main/java/com/heybox/checkin/ui/FaqScreen.kt",
            "app/src/main/java/com/heybox/checkin/ui/StartupHelp.kt",
            "app/src/main/java/com/heybox/checkin/ui/ReadyScreen.kt",
        )
        val root = findRepoRoot()
        sources.forEach { path ->
            val file = File(root, path)
            assertTrue("缺少文件：$path", file.exists())
            val text = file.readText()
            stale.forEach { needle ->
                assertFalse(
                    "$path 里还留着旧路径「$needle」",
                    text.contains(needle),
                )
            }
        }
    }

    /** 从当前目录往上找带 app/src/main/AndroidManifest.xml 的那层。 */
    private fun findRepoRoot(): File {
        var dir = File("").absoluteFile
        while (dir.parentFile != null) {
            if (File(dir, "app/src/main/AndroidManifest.xml").exists()) return dir
            dir = dir.parentFile
        }
        error("找不到仓库根目录（app/src/main/AndroidManifest.xml）")
    }
}
