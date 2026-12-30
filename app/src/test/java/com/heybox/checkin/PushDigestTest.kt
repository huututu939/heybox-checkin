package com.heybox.checkin

import com.heybox.checkin.data.DigestAccount
import com.heybox.checkin.data.PushDigest
import com.heybox.checkin.data.PushEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 汇总推送：攒结果、判断该不该发、拼汇总。 */
class PushDigestTest {

    private fun entry(
        id: String,
        label: String = id,
        success: Boolean = true,
        text: String = "成长值 +2",
        at: Long = 1L,
        streak: Int = 0,
        runDay: Int = 20261222,
    ) = PushEntry(
        id = id,
        at = at,
        runDay = runDay,
        label = label,
        success = success,
        text = text,
        hint = if (success) null else "打开 App 重新登录",
        streak = streak,
    )

    private fun account(
        id: String,
        expected: Boolean = true,
        hasResult: Boolean = true,
        triggerPending: Boolean = false,
    ) = DigestAccount(
        id = id,
        label = id,
        expected = expected,
        hasResult = hasResult,
        triggerPending = triggerPending,
    )

    @Test
    fun `攒着的结果落盘再读回来一样`() {
        val entries = listOf(entry("netease:0", label = "月为剑"), entry("heybox:1", success = false, at = 2L))

        assertEquals(entries, PushDigest.decode(PushDigest.encode(entries)))
    }

    @Test
    fun `坏掉的存档只丢坏掉的那条`() {
        assertTrue(PushDigest.decode(null).isEmpty())
        assertTrue(PushDigest.decode("not json").isEmpty())
        // JSON null 读出来不能变成字符串 "null"
        val raw = """[${entry("a:0").toJson()},{"nonsense":1}]"""
        assertEquals(listOf(entry("a:0")), PushDigest.decode(raw))
    }

    @Test
    fun `同一账号以最新一次为准`() {
        val failed = entry("netease:0", success = false, at = 1L)
        val recovered = entry("netease:0", at = 2L)

        assertEquals(listOf(recovered), PushDigest.merge(listOf(failed), recovered))
    }

    @Test
    fun `旧日期残留与今天的结果各留一条`() {
        val old = entry("netease:0", at = 1L, runDay = 20261221)
        val today = entry("netease:0", success = false, at = 2L, runDay = 20261222)
        assertEquals(listOf(old, today), PushDigest.merge(listOf(old), today))
    }

    @Test
    fun `成功过的账号不被之后的失败或空跑替换`() {
        // 手动重试没成、或者再点一次只看到「今天已完成」，都不能把真正签到那次的奖励挤掉
        val ok = entry("netease:0", text = "成长值 +2 · 云贝 +50")

        assertEquals(listOf(ok), PushDigest.merge(listOf(ok), entry("netease:0", success = false, at = 2L)))
        assertEquals(
            listOf(ok),
            PushDigest.merge(listOf(ok), entry("netease:0", text = "今天已完成，跳过", at = 3L)),
        )
    }

    @Test
    fun `还要等的是该跑却没结果或还有排定的账号`() {
        val waiting = PushDigest.waiting(
            listOf(
                account("a:0"),                          // 跑完了
                account("b:0", hasResult = false),       // 该跑，还没出结果
                account("c:0", triggerPending = true),   // 出了结果，但重试还排着
                account("d:0", expected = false, hasResult = false), // 暂停了，不等
            ),
        )

        assertEquals(listOf("b:0", "c:0"), waiting.map { it.id })
    }

    @Test
    fun `都跑完或者到了兜底时刻才发`() {
        assertTrue(PushDigest.shouldFlush(emptyList(), now = 100L, deadline = 200L))
        assertFalse(PushDigest.shouldFlush(listOf(account("b:0")), now = 100L, deadline = 200L))
        assertTrue(PushDigest.shouldFlush(listOf(account("b:0")), now = 200L, deadline = 200L))
    }

    @Test
    fun `汇总一行一个账号按出结果的先后排`() {
        val message = PushDigest.message(
            listOf(
                entry("netease:0", label = "网易云音乐·月为剑", text = "成长值 +2 · 云贝 +50", at = 2L),
                entry("heybox:0", label = "小黑盒·账号 1", success = false, text = "登录已过期", at = 1L),
            ),
            now = 99L,
        )

        assertEquals("盒签 · 今日 1/2 完成", message.title)
        assertFalse(message.success)
        assertEquals(99L, message.time)
        assertNull(message.hint)
        assertEquals(
            listOf(
                "✗ 小黑盒·账号 1　登录已过期｜打开 App 重新登录",
                "✓ 网易云音乐·月为剑　成长值 +2 · 云贝 +50",
            ),
            message.lines,
        )
    }

    @Test
    fun `全部成功时标题说全部完成`() {
        val message = PushDigest.message(listOf(entry("a:0"), entry("b:0")), now = 1L)

        assertEquals("盒签 · 今日全部完成 · 2 个账号", message.title)
        assertTrue(message.success)
    }

    @Test
    fun `连续漏签写进那一行`() {
        val message = PushDigest.message(
            listOf(entry("heybox:0", success = false, text = "要求人机验证", streak = 3)),
        )

        assertEquals("✗ heybox:0（连续 3 天没签上）　要求人机验证｜打开 App 重新登录", message.lines.single())
    }

    @Test
    fun `到了兜底时刻还没出结果的账号各占一行`() {
        val message = PushDigest.message(
            listOf(entry("a:0")),
            stuck = listOf(account("b:0", hasResult = false)),
            now = 1L,
        )

        assertEquals("盒签 · 今日 1/2 完成", message.title)
        assertEquals(listOf("✓ a:0　成长值 +2", "… b:0　今天还没执行"), message.lines)
    }

    @Test
    fun `账号多时每行截短且不带建议`() {
        val entries = (1..12).map { entry("p:$it", success = false, text = "很".repeat(80)) }

        // 先把每个账号的结果列全：正文塞不进渠道的字节上限时，尾巴会整段被截掉
        assertEquals(
            (1..12).map { "✗ p:$it　${"很".repeat(40)}…" },
            PushDigest.message(entries).lines,
        )
    }

    @Test
    fun `超过字节预算时明确提示还有几个账号未展示`() {
        val entries = (1..80).map { entry("p:$it", success = false, text = "很".repeat(80)) }

        val lines = PushDigest.message(entries).lines
        assertTrue(lines.size < 80)
        assertTrue(lines.last().contains("还有"))
        assertTrue(lines.last().contains("个账号未展示"))
    }
}
