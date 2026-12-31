package com.heybox.checkin

import com.heybox.checkin.data.InboxMessage
import com.heybox.checkin.data.UpdateCheck
import com.heybox.checkin.data.sanitizeFeedbackEmail
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 发版内容自检。
 *
 * 发版说明与收件箱公告是用户唯一能看到的「这版改了什么」：
 * 写错了格式，App 里的更新弹窗会解析不出分节，用户看到的就是一坨文本。
 * 这里把格式规则钉死，发版前跑一次单测就能发现。
 */
class ReleaseContentTest {

    private val version: String = BuildConfig.VERSION_NAME

    private val repoRoot: File by lazy { findRepoRoot() }

    /** 从当前目录往上找带 docs/inbox.json 的那层。 */
    private fun findRepoRoot(): File {
        var dir = File("").absoluteFile
        while (dir.parentFile != null) {
            if (File(dir, "docs/inbox.json").exists()) return dir
            dir = dir.parentFile
        }
        error("找不到仓库根目录（docs/inbox.json）")
    }

    private val notes: String by lazy {
        val file = File(repoRoot, "docs/release-notes/v$version.md")
        assertTrue("缺少发版说明：${file.path}", file.exists())
        file.readText()
    }

    private fun inboxJson(): JSONObject = JSONObject(File(repoRoot, "docs/inbox.json").readText())

    @Test
    fun `发版说明的标题与版本号一致`() {
        val first = notes.trim().lineSequence().first()
        assertEquals("## 盒签 v$version", first)
    }

    @Test
    fun `发版说明按新增 修复 优化分节且顺序固定`() {
        val index = notes.indexOf("### 新增")
        val fix = notes.indexOf("### 修复")
        val optimize = notes.indexOf("### 优化")

        assertTrue("缺少「新增」分节", index >= 0)
        // 没有修复的版本可以省掉「修复」分节（见 changelog 约定），但一旦写了就必须排在正确位置
        if (fix >= 0) assertTrue("顺序应为 新增 → 修复 → 优化", index < fix)
        if (optimize >= 0) {
            assertTrue("顺序应为 新增 → 修复 → 优化", index < optimize)
            if (fix >= 0) assertTrue("顺序应为 新增 → 修复 → 优化", fix < optimize)
        }
        // 只加了新平台的版本可以只有「新增」分节，不在修复 / 优化上硬造条目
        assertTrue("至少要有一节内容", index >= 0 || fix >= 0 || optimize >= 0)
    }

    @Test
    fun `发版说明的条目都用列表格式`() {
        // 「安装 / 校验」这两节是散文，只有内容分节要求一行一条
        val contentSections = setOf("新增", "修复", "优化")
        var section: String? = null
        notes.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.startsWith("### ")) {
                section = line.removePrefix("### ").trim()
                return@forEach
            }
            if (section == null || section !in contentSections) return@forEach
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("---")) return@forEach
            assertTrue("「$line」不是列表条目（应为 - 开头）", line.startsWith("- "))
        }
    }

    @Test
    fun `App 里的更新弹窗能解析出这一版的分节`() {
        val changes = UpdateCheck.parseChanges(notes)
        assertTrue("更新弹窗解析不出条目", changes.isNotEmpty())
        assertTrue(
            "解析不到「新增」分节",
            changes.any { it.section == "新增" },
        )
    }

    @Test
    fun `收件箱里必须有当前版本的公告`() {
        val array = inboxJson().getJSONArray("messages")
        val ids = (0 until array.length()).map { array.getJSONObject(it).optString("id") }
        assertTrue(
            "收件箱里没有 release-$version 公告",
            ids.contains("release-$version"),
        )
    }

    @Test
    fun `收件箱下发的反馈邮箱与反馈公告一致`() {
        val root = inboxJson()
        val email = sanitizeFeedbackEmail(root.optString("feedback_email"))
        assertNotNull("docs/inbox.json 缺少合法的 feedback_email", email)
        val array = root.getJSONArray("messages")
        val feedback = (0 until array.length())
            .map { array.getJSONObject(it) }
            .firstOrNull { it.optString("id") == "feedback-channel" }
        assertNotNull("缺少 feedback-channel 公告（旧版本 App 靠它拉起新邮箱）", feedback)
        assertEquals("mailto:$email", feedback!!.optString("link"))
    }

    @Test
    fun `收件箱的每条公告都合法`() {
        val array = inboxJson().getJSONArray("messages")
        val seen = mutableSetOf<String>()
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            val id = item.optString("id")
            assertTrue("公告 id 重复：$id", seen.add(id))
            assertNotNull("公告不合法：$id", InboxMessage.fromJson(item))
        }
    }

    @Test
    fun `当前版本的公告与发版说明用同一套分节`() {
        val array = inboxJson().getJSONArray("messages")
        val release = (0 until array.length())
            .map { array.getJSONObject(it) }
            .first { it.optString("id") == "release-$version" }
        val body = release.optString("body")
        // 只要求与发版说明实际写到的分节一致：没有修复的版本不必硬造「修复」小节
        listOf("### 新增", "### 修复", "### 优化").forEach { section ->
            if (notes.contains(section)) {
                assertTrue("公告缺少「$section」分节", body.contains(section))
            }
        }
        assertTrue("公告缺少「新增」分节", body.contains("### 新增"))
    }
}
