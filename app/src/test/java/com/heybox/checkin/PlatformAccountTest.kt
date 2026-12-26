package com.heybox.checkin

import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.PlatformAccountMeta
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.data.decodePlatformAccounts
import com.heybox.checkin.data.encodePlatformAccounts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformAccountTest {

    @Test
    fun `账号引用的整数编码不和小黑盒冲突`() {
        assertEquals(0, AccountRef(Platform.HEYBOX, 0).lockCode)
        assertEquals(1, AccountRef(Platform.HEYBOX, 1).lockCode)
        assertEquals(10, AccountRef(Platform.BILIBILI, 0).lockCode)
        assertEquals(11, AccountRef(Platform.BILIBILI, 1).lockCode)
        assertEquals(20, AccountRef(Platform.TIEBA, 0).lockCode)
        assertEquals("bilibili:1", AccountRef(Platform.BILIBILI, 1).id)
    }

    @Test
    fun `账号引用解析拒绝坏槽位`() {
        assertEquals(AccountRef(Platform.TIEBA, 0), AccountRef.parse("tieba:0"))
        assertNull(AccountRef.parse("tieba:2"))
        assertNull(AccountRef.parse("tieba"))
        assertNull(AccountRef.parse("tieba:x"))
        assertNull(AccountRef.parse(null))
    }

    @Test
    fun `平台账号往返保留昵称与备注`() {
        val list = listOf(
            PlatformAccountMeta(Platform.BILIBILI, 0, "12345", "星野", "主号", 100L),
            PlatformAccountMeta(Platform.TIEBA, 1, "67890", "阿岚", "备用", 200L),
        )
        val restored = decodePlatformAccounts(encodePlatformAccounts(list))
        assertEquals(list, restored)
    }

    @Test
    fun `平台账号解码跳过小黑盒和坏槽位`() {
        val raw = """
            [
              {"p":"heybox","slot":0,"id":"1"},
              {"p":"bilibili","slot":0,"id":"2"},
              {"p":"bilibili","slot":2,"id":"3"},
              {"p":"tieba","slot":0,"id":""},
              {"p":"unknown","slot":0,"id":"4"}
            ]
        """.trimIndent()
        val restored = decodePlatformAccounts(raw)
        assertEquals(1, restored.size)
        assertEquals(Platform.BILIBILI, restored[0].platform)
        assertEquals("2", restored[0].accountId)
    }

    @Test
    fun `平台选项默认保守且数值有边界`() {
        val defaults = PlatformOptions.fromJson(null)
        assertTrue(defaults.watch)
        assertTrue(!defaults.share)

        val parsed = PlatformOptions.fromJson(
            """{"share":true,"coin":99,"max_forums":999}""",
        )
        assertTrue(parsed.share)
        assertEquals(100, parsed.maxForums)
    }

    @Test
    fun `旧配置升级时只补一次新游戏开关`() {
        // v2.0.x 存下来的米游社配置没有 v 字段，也没有崩坏3和社区打卡
        val old = PlatformOptions.fromJson("""{"games":["genshin","hkrpg","zzz"]}""")
        assertEquals(1, old.version)
        val mihoyo = old.migratedFor(Platform.MIHOYO)
        assertTrue("bh3" in mihoyo.games)
        assertTrue("hyg" in mihoyo.games)
        assertTrue(!mihoyo.bbsSign)
        assertEquals(5, mihoyo.version)

        // 库街区以前只有鸣潮；升级后补成鸣潮 + 战双
        val kuro = PlatformOptions.fromJson(
            """{"games":["genshin","hkrpg","zzz","arknights","endfield"]}""",
        ).migratedFor(Platform.KURO)
        assertTrue(kuro.games.containsAll(setOf("wuthering", "pgr")))

        // 用户在 v2 里手动关掉崩坏3，升到 v3 不会被重新打开
        val custom = PlatformOptions(games = setOf("genshin"), version = 2)
        val migrated = custom.migratedFor(Platform.MIHOYO)
        assertTrue("bh3" !in migrated.games)
        assertTrue(!migrated.bbsSign)
        assertEquals(5, migrated.version)
    }

    @Test
    fun `星布谷地默认开且用户关掉后不会被重新打开`() {
        // v4 的老配置升到 v5 时自动补上星布谷地
        val old = PlatformOptions(games = setOf("genshin", "hkrpg", "zzz", "bh3"), version = 4)
        assertTrue("hyg" in old.migratedFor(Platform.MIHOYO).games)
        // 新账号默认也是开的
        assertTrue("hyg" in PlatformOptions.defaultFor(Platform.MIHOYO).games)
        // 用户自己关掉之后，版本已经是 v5，迁移不会再把它打开
        val off = PlatformOptions(games = setOf("genshin", "hkrpg", "zzz", "bh3"), version = 5)
        assertTrue("hyg" !in off.migratedFor(Platform.MIHOYO).games)
    }

    @Test
    fun `社区打卡默认关且能往返`() {
        assertTrue(!PlatformOptions.defaultFor(Platform.MIHOYO).bbsSign)
        val on = PlatformOptions(bbsSign = true)
        val parsed = PlatformOptions.fromJson(on.toJson().toString())
        assertTrue(parsed.bbsSign)
        assertEquals(5, parsed.version)
        // v3 里用户主动打开后，再次读取不会被迁移覆盖
        assertTrue(parsed.migratedFor(Platform.MIHOYO).bbsSign)
    }
}
