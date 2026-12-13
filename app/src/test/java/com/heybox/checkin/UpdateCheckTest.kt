package com.heybox.checkin

import com.heybox.checkin.data.NoteItem
import com.heybox.checkin.data.UpdateCheck
import com.heybox.checkin.data.UpdateInfo
import com.heybox.checkin.data.decodeUpdateInfo
import com.heybox.checkin.data.encode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckTest {

    @Test
    fun `patch 升级算新版本`() {
        assertTrue(UpdateCheck.isNewer("v1.4.2", "v1.4.1"))
    }

    @Test
    fun `v 前缀不影响比较`() {
        assertFalse(UpdateCheck.isNewer("1.4.1", "v1.4.1"))
        assertFalse(UpdateCheck.isNewer("v1.4.1", "1.4.1"))
    }

    @Test
    fun `段位按数字比较而不是字符串`() {
        assertTrue(UpdateCheck.isNewer("v1.10.0", "v1.9.9"))
        assertFalse(UpdateCheck.isNewer("v1.9.9", "v1.10.0"))
    }

    @Test
    fun `缺省段按 0 处理`() {
        assertFalse(UpdateCheck.isNewer("v1.4", "1.4.0"))
        assertTrue(UpdateCheck.isNewer("v1.5", "1.4.9"))
    }

    @Test
    fun `更旧的版本不算新`() {
        assertFalse(UpdateCheck.isNewer("v1.3.9", "v1.4.1"))
    }

    @Test
    fun `预发布后缀不当作新版本`() {
        assertFalse(UpdateCheck.isNewer("v1.4.1-beta", "v1.4.1"))
        assertTrue(UpdateCheck.isNewer("v1.4.2-beta", "v1.4.1"))
    }

    @Test
    fun `解析 GitHub release 响应`() {
        val info = UpdateCheck.parse(
            """{"tag_name":"v1.5.0","html_url":"https://github.com/huututu939/heybox-checkin/releases/tag/v1.5.0"}"""
        )
        assertEquals("v1.5.0", info.tag)
        assertTrue(info.url.endsWith("/v1.5.0"))
    }

    @Test
    fun `从 assets 里挑出 apk 直链`() {
        val info = UpdateCheck.parse(
            """{"tag_name":"v1.5.1","html_url":"https://github.com/huututu939/heybox-checkin/releases/tag/v1.5.1","assets":[{"name":"app-release.apk.sha256","browser_download_url":"https://example.com/a.sha256"},{"name":"app-release.apk","browser_download_url":"https://example.com/a.apk"}]}"""
        )
        assertEquals("https://example.com/a.apk", info.apkUrl)
    }

    @Test
    fun `解析附件大小和 sha256 直链`() {
        val info = UpdateCheck.parse(
            """{"tag_name":"v1.5.2","assets":[{"name":"app-release.apk","size":8788078,"browser_download_url":"https://example.com/a.apk"},{"name":"app-release.apk.sha256","size":82,"browser_download_url":"https://example.com/a.sha256"}]}"""
        )
        assertEquals(8788078L, info.apkSize)
        assertEquals("https://example.com/a.sha256", info.shaUrl)
    }

    @Test
    fun `发版说明只留前几行正文`() {
        val notes = UpdateCheck.summarizeNotes(
            """## 盒签 v1.5.2

### 新增

- **打开 App 自动查一次**：有新版就弹窗
- 应用内更新

### 安装

1. 下载 app-release.apk"""
        )
        assertTrue(notes!!.startsWith("打开 App 自动查一次"))
        assertFalse(notes.contains("##"))
        assertFalse(notes.contains("**"))
        assertFalse(notes.contains("盒签 v1.5.2"))
        // 只取第一条，别把整段拼成一面墙
        assertFalse(notes.contains("应用内更新"))
    }

    @Test
    fun `分节日志只取第一条新增项`() {
        val notes = UpdateCheck.summarizeNotes(
            """## 盒签 v1.6.0

### 新增

- 失败原因分类：网络、服务、登录、验证、限流、核对六类
- 连续漏签提醒：连续 2 天没签上时发通知

### 修复

- 首页按钮被底栏遮挡"""
        )!!
        assertEquals("失败原因分类：网络、服务、登录、验证、限流、核对六类", notes)
    }

    @Test
    fun `按分节拆出改动条目`() {
        val items = UpdateCheck.parseChanges(
            """## 盒签 v1.6.2

### 新增

- 失败原因分类

- 记录页月历

### 修复

- 首页按钮被底栏遮挡"""
        )
        assertEquals(3, items.size)
        assertEquals("新增", items[0].section)
        assertEquals("失败原因分类", items[0].text)
        assertEquals("修复", items[2].section)
        assertEquals("首页按钮被底栏遮挡", items[2].text)
    }

    @Test
    fun `安装校验和工程分节不进弹窗`() {
        val items = UpdateCheck.parseChanges(
            """### 工程

- 更新流水线

### 优化

- 更新提示更简洁

### 安装

- 下载 app-release.apk

### 校验

- SHA-256 见附件"""
        )
        assertEquals(1, items.size)
        assertEquals("更新提示更简洁", items[0].text)
    }

    @Test
    fun `旧格式没有分节时交给摘要兜底`() {
        assertTrue(UpdateCheck.parseChanges("这版改了不少东西\n\n- 一条没有分节的说明").isEmpty())
    }

    @Test
    fun `可以限制条目数量`() {
        val items = UpdateCheck.parseChanges(
            """### 优化

- 一

- 二

- 三""",
            limit = 2,
        )
        assertEquals(2, items.size)
    }

    @Test
    fun `太长时截断并补省略号`() {
        val long = "- " + "这是一句很长的更新说明".repeat(20)
        val notes = UpdateCheck.summarizeNotes(long, maxChars = 40)!!
        assertEquals(41, notes.length)
        assertTrue(notes.endsWith("…"))
    }

    @Test
    fun `刚好不超长时不加省略号`() {
        val notes = UpdateCheck.summarizeNotes("- 短说明", maxChars = 40)!!
        assertEquals("短说明", notes)
    }

    @Test
    fun `没有 apk 附件时直链为空`() {
        val info = UpdateCheck.parse(
            """{"tag_name":"v1.5.1","assets":[{"name":"notes.txt","browser_download_url":"https://example.com/n.txt"}]}"""
        )
        assertEquals(null, info.apkUrl)
    }

    @Test
    fun `缺少 html_url 时回落到 releases 页`() {
        val info = UpdateCheck.parse("""{"tag_name":"v1.5.0"}""")
        assertEquals(UpdateCheck.RELEASES_URL, info.url)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `缺少 tag_name 直接失败`() {
        UpdateCheck.parse("""{"html_url":"https://example.com"}""")
    }

    @Test
    fun `设备令牌失败文案会提示去下载页`() {
        val message = "发送失败：官网设备令牌组件已更新（SHA-256 不匹配），需要更新程序后再试"
        assertTrue(UpdateCheck.looksOutdated(message))
    }

    @Test
    fun `普通进度文案不触发提示`() {
        assertFalse(UpdateCheck.looksOutdated("正在获取设备令牌并请求短信…"))
        assertFalse(UpdateCheck.looksOutdated("发送失败：HTTP 500"))
        assertFalse(UpdateCheck.looksOutdated(""))
    }

    @Test
    fun `Gitee 响应没有 html_url 时回落到 Gitee 发布页`() {
        val info = UpdateCheck.parse(
            """{"tag_name":"v1.15.5","assets":[{"name":"app-release.apk","browser_download_url":"https://gitee.com/hututu00/heybox-checkin/releases/download/v1.15.5/app-release.apk"}]}""",
            UpdateCheck.GITEE_RELEASES_URL,
        )
        assertEquals(UpdateCheck.GITEE_RELEASES_URL, info.url)
        assertTrue(info.apkUrl!!.contains("gitee.com"))
    }

    @Test
    fun `多来源并发时取版本最高的那条`() {
        val old = UpdateInfo(tag = "v1.15.4", url = "https://example.com/old")
        val new = UpdateInfo(tag = "v1.15.5", url = "https://example.com/new")
        assertEquals(new, UpdateCheck.pickNewest(listOf(0 to new, 1 to old)))
        assertEquals(new, UpdateCheck.pickNewest(listOf(0 to old, 1 to new)))
    }

    @Test
    fun `同版本优先用排在前面的 Gitee 直链`() {
        val gitee = UpdateInfo(tag = "v1.15.5", url = "https://gitee.com/x", apkUrl = "https://gitee.com/a.apk")
        val github = UpdateInfo(tag = "v1.15.5", url = "https://github.com/x", apkUrl = "https://github.com/a.apk")
        assertEquals(gitee, UpdateCheck.pickNewest(listOf(0 to gitee, 1 to github)))
        assertEquals(gitee, UpdateCheck.pickNewest(listOf(1 to github, 0 to gitee)))
    }

    @Test
    fun `已知的新版本能存下来再原样读回`() {
        // 进程被杀后靠这份缓存接着预下载 / 提示安装，字段一个都不能丢
        val info = UpdateInfo(
            tag = "v2.2.2",
            url = "https://github.com/huututu939/heybox-checkin/releases/tag/v2.2.2",
            apkUrl = "https://example.com/app-release.apk",
            apkSize = 2_053_159L,
            shaUrl = "https://example.com/app-release.apk.sha256",
            notes = "摘要",
            changes = listOf(NoteItem("新增", "WiFi 自动预下载"), NoteItem("修复", "杉果掉登录")),
        )
        assertEquals(info, decodeUpdateInfo(info.encode()))
    }

    @Test
    fun `坏掉的更新缓存只当没有`() {
        assertEquals(null, decodeUpdateInfo(null))
        assertEquals(null, decodeUpdateInfo(""))
        assertEquals(null, decodeUpdateInfo("not json"))
        // 没有 tag 的记录没法判断版本，直接丢掉
        assertEquals(null, decodeUpdateInfo("""{"url":"https://example.com"}"""))
    }

    private val now = 1_800_000_000_000L

    @Test
    fun `从没查过就查一次`() {
        assertTrue(UpdateCheck.shouldAutoCheck(0L, now = now))
    }

    @Test
    fun `六小时内不重复查`() {
        assertFalse(UpdateCheck.shouldAutoCheck(now - 60_000L, now = now))
        assertFalse(UpdateCheck.shouldAutoCheck(now - 5 * 3600_000L - 59 * 60_000L, now = now))
    }

    @Test
    fun `满六小时再查`() {
        assertTrue(UpdateCheck.shouldAutoCheck(now - 6 * 3600_000L, now = now))
    }

    @Test
    fun `超过六小时再查`() {
        assertTrue(UpdateCheck.shouldAutoCheck(now - 7 * 3600_000L, now = now))
    }

    @Test
    fun `上次失败只等一小时`() {
        assertFalse(UpdateCheck.shouldAutoCheck(now - 10 * 60_000L, lastOk = false, now = now))
        assertTrue(UpdateCheck.shouldAutoCheck(now - 2 * 3600_000L, lastOk = false, now = now))
    }

    @Test
    fun `系统时间被改到过去也不会永久不查`() {
        assertTrue(UpdateCheck.shouldAutoCheck(now + 3600_000L, now = now))
    }

    @Test
    fun `装了新版本立刻检查，不受六小时节流`() {
        // 覆盖安装后 prefs 里的时间戳还是上一个包的：不能拿它挡新版本
        assertTrue(
            UpdateCheck.shouldAutoCheck(
                lastCheckedAt = now - 60_000L,
                now = now,
                checkedVersion = 34,
                currentVersion = 35,
            ),
        )
        assertFalse(
            UpdateCheck.shouldAutoCheck(
                lastCheckedAt = now - 60_000L,
                now = now,
                checkedVersion = 35,
                currentVersion = 35,
            ),
        )
    }
}
