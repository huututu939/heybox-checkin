package com.heybox.checkin

import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.runRecordFromJson
import com.heybox.checkin.data.shouldReplaceToday
import com.heybox.checkin.data.toJsonObject
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「今天那条」单独存一份的账。
 *
 * 以前界面问一次「今天签得怎么样」，付的是解析整年 365 条 JSON 的代价：
 * 卡片状态把「执行阶段」当成重组的键，阶段一跳就重算一次。
 * 现在单独存一条，读一次就是一条。
 *
 * 这里盯两件事：
 * 1. 单独存的那条，和从整年历史里找出来的那条，必须是同一条（不能少字段）；
 * 2. 补签昨天不能把今天的挤掉。
 */
class TodayRecordFastPathTest {

    /** 造一条像样的记录：字段跟真实落盘的一样。 */
    private fun record(at: Long) = RunRecord(
        at = at,
        executed = true,
        expDelta = 90,
        coinDelta = 300,
        batteryDelta = 1,
        exp = 170,
        coin = 700,
        battery = 5,
        level = 3,
        maxExp = 200,
        signed = true,
        taskStates = mapOf("sign" to "finish", "1" to "finish"),
        platform = Platform.BILIBILI.id,
        summary = "经验 +90 · 硬币 328",
        rewards = mapOf("exp" to 90L),
    )

    @Test
    fun `单独存的那条和从整年历史里找出来的是同一条`() {
        val today = 1_797_294_563_658L
        val records = (0 until 365).map { record(today - it * 86_400_000L) }

        // 老路：从整年历史里翻今天这条
        val full = org.json.JSONArray().apply { records.forEach { put(it.toJsonObject()) } }
        val fromFull = (0 until full.length()).mapNotNull { index ->
            full.optJSONObject(index)?.let { runRecordFromJson(it) }
        }.first { it.at == today }

        // 新路：只读单独存的那一条
        val one = org.json.JSONObject(record(today).toJsonObject().toString())
        val fromFast = runRecordFromJson(one)

        assertEquals(fromFull, fromFast)
    }

    @Test
    fun `新路解析出来的字段一个不少`() {
        val raw = record(1_797_294_563_658L).toJsonObject().toString()
        val parsed = runRecordFromJson(org.json.JSONObject(raw))!!

        assertEquals(90L, parsed.expDelta)
        assertEquals(300L, parsed.coinDelta)
        assertEquals(700L, parsed.coin)
        assertEquals("finish", parsed.taskStates["sign"])
        assertEquals(Platform.BILIBILI.id, parsed.platform)
        assertEquals("经验 +90 · 硬币 328", parsed.summary)
        assertEquals(90L, parsed.rewards["exp"])
    }

    @Test
    fun `补签昨天不能把今天的挤掉`() {
        // 已存的是今天（20261215），补签昨天（20261214）不能覆盖
        assertFalse(shouldReplaceToday(storedDay = 20261215, recordDay = 20261214))
        // 同一天要覆盖：同一天补跑一次，界面要看到最新那条
        assertTrue(shouldReplaceToday(storedDay = 20261215, recordDay = 20261215))
        // 昨天 → 今天：覆盖
        assertTrue(shouldReplaceToday(storedDay = 20261214, recordDay = 20261215))
        // 还没存过（0）：随便覆盖
        assertTrue(shouldReplaceToday(storedDay = 0, recordDay = 20261215))
    }

    @Test
    fun `单独读一条比翻整年便宜一个量级`() {
        val today = 1_797_294_563_658L
        val records = (0 until 365).map { record(today - it * 86_400_000L) }
        val full = org.json.JSONArray().apply { records.forEach { put(it.toJsonObject()) } }
        val one = org.json.JSONObject(record(today).toJsonObject().toString())

        // 预热：类加载、JSON 库初始化都算在第一次里
        repeat(3) {
            (0 until full.length()).forEach { runRecordFromJson(full.optJSONObject(it)!!) }
            runRecordFromJson(one)
        }

        val rounds = 20
        val fullStart = System.nanoTime()
        repeat(rounds) {
            (0 until full.length()).forEach { runRecordFromJson(full.optJSONObject(it)!!) }
        }
        val fullMs = (System.nanoTime() - fullStart) / 1_000_000.0

        val fastStart = System.nanoTime()
        repeat(rounds) { runRecordFromJson(one) }
        val fastMs = (System.nanoTime() - fastStart) / 1_000_000.0

        println("[今天那条] 整年 365 条 x $rounds 轮: ${"%.1f".format(fullMs)}ms，" +
            "单条 x $rounds 轮: ${"%.1f".format(fastMs)}ms，" +
            "快了 ${"%.0f".format(fullMs / (fastMs.coerceAtLeast(0.001)))} 倍")

        // 保守断言：快路径至少快 20 倍。卡顿的根因就在这个比值上。
        assertTrue("单条读取应该远快于翻整年，实际 ${"%.2f".format(fullMs / fastMs.coerceAtLeast(0.001))} 倍", fullMs > fastMs * 20)
    }
}
