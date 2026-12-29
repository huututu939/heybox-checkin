package com.heybox.checkin

import com.heybox.checkin.data.ALIAS_MAX_LENGTH
import com.heybox.checkin.data.accountLabel
import com.heybox.checkin.data.normalizeAlias
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 账号改名。
 *
 * 改名是给同一个平台的多个账号区分用的（主号 / 小号），所以：
 * - 名字要短（最多 20 字）；
 * - 留空表示「不要备注」，显示时回落到平台昵称，再回落到「平台名 + 序号」。
 */
class AccountAliasTest {

    @Test
    fun `去掉首尾空白`() {
        assertEquals("主号", normalizeAlias("  主号  "))
    }

    @Test
    fun `超过 20 个字截断`() {
        val long = "一".repeat(30)
        assertEquals(ALIAS_MAX_LENGTH, normalizeAlias(long).length)
        assertEquals("一".repeat(20), normalizeAlias(long))
    }

    @Test
    fun `只有空白等于留空`() {
        assertEquals("", normalizeAlias("   "))
        assertEquals("", normalizeAlias(""))
    }

    @Test
    fun `留空时回落到平台昵称`() {
        assertEquals("星野", accountLabel("", "星野", "哔哩哔哩 1"))
    }

    @Test
    fun `昵称为空时回落到平台名加序号`() {
        assertEquals("哔哩哔哩 1", accountLabel("", null, "哔哩哔哩 1"))
        assertEquals("哔哩哔哩 1", accountLabel("", "  ", "哔哩哔哩 1"))
    }

    @Test
    fun `备注优先于平台昵称`() {
        assertEquals("小号", accountLabel("小号", "星野", "哔哩哔哩 1"))
    }
}
