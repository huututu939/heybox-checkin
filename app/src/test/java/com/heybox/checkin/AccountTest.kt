package com.heybox.checkin

import com.heybox.checkin.data.AccountMeta
import com.heybox.checkin.data.AccountSummary
import com.heybox.checkin.data.accountKey
import com.heybox.checkin.data.decodeAccounts
import com.heybox.checkin.data.defaultAccountAlias
import com.heybox.checkin.data.encodeAccounts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountTest {

    @Test
    fun `槽位 0 沿用旧 key，槽位 1 加前缀`() {
        assertEquals("run_history", accountKey("run_history", 0))
        assertEquals("a1_run_history", accountKey("run_history", 1))
        assertEquals("a1_heybox_id", accountKey("heybox_id", 1))
    }

    @Test
    fun `账号列表编解码保持备注与槽位顺序`() {
        val list = listOf(
            AccountMeta(1, "2222", "小号", 100L),
            AccountMeta(0, "1111", "大号", 50L),
        )
        val decoded = decodeAccounts(encodeAccounts(list))

        assertEquals(listOf(0, 1), decoded.map { it.slot })
        assertEquals("大号", decoded[0].alias)
        assertEquals("小号", decoded[1].alias)
        assertEquals(100L, decoded[1].addedAt)
    }

    @Test
    fun `缺少备注时用默认名`() {
        val decoded = decodeAccounts("""[{"slot":1,"id":"123456"}]""")
        assertEquals(defaultAccountAlias(1), decoded.single().alias)
    }

    @Test
    fun `过滤无效槽位、空 id 与重复槽位`() {
        val decoded = decodeAccounts(
            """[
              {"slot":2,"id":"a"},
              {"slot":0,"id":""},
              {"slot":1,"id":"111"},
              {"slot":1,"id":"222"}
            ]""",
        )

        assertEquals(listOf(1), decoded.map { it.slot })
        assertEquals("111", decoded.single().heyboxId)
    }

    @Test
    fun `坏数据解码成空列表而不是抛异常`() {
        assertTrue(decodeAccounts(null).isEmpty())
        assertTrue(decodeAccounts("不是 JSON").isEmpty())
        assertTrue(decodeAccounts("[]").isEmpty())
    }

    @Test
    fun `摘要短标识带 ID 后四位，太短就只显示备注`() {
        assertEquals(
            "账号 1 · 0777",
            AccountSummary(0, "100000777", "账号 1", expired = false, current = true).label,
        )
        assertEquals(
            "小号",
            AccountSummary(1, "123", "小号", expired = false, current = false).label,
        )
    }
}