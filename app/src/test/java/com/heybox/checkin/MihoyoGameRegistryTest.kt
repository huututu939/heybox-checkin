package com.heybox.checkin

import com.heybox.checkin.core.platform.mihoyo.MihoyoGame
import com.heybox.checkin.data.MIHOYO_GAMES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 米游社的游戏清单不许漂移。
 *
 * 界面上的开关行、添加平台页的副标题、FAQ 与预览文案都从 [MihoyoGame] 生成，
 * 而账号级选项的开关白名单是 [MIHOYO_GAMES]——两边必须一致。
 * 不一致的后果是「界面有开关但存不进配置」（开关一按就弹回来），
 * 或者反过来：配置里有、界面却没这一行。
 */
class MihoyoGameRegistryTest {

    @Test
    fun `枚举与选项白名单的游戏一致`() {
        assertEquals(
            MIHOYO_GAMES,
            MihoyoGame.entries.map { it.id }.toSet(),
        )
    }

    @Test
    fun `每款游戏的协议参数都填齐了`() {
        MihoyoGame.entries.forEach { game ->
            assertTrue("${game.id} 缺 id", game.id.isNotBlank())
            assertTrue("${game.id} 缺显示名", game.label.isNotBlank())
            assertTrue("${game.id} 缺 game_biz", game.biz.isNotBlank())
            assertTrue("${game.id} 缺 x-rpc-signgame", game.signGame.isNotBlank())
            assertTrue("${game.id} 缺 act_id", game.actId.isNotBlank())
            assertTrue("${game.id} 缺域名", game.host.startsWith("https://"))
            assertTrue("${game.id} 缺路径段", game.path.isNotBlank())
        }
    }

    @Test
    fun `游戏 id 与 act_id 都不重复`() {
        assertEquals(
            MihoyoGame.entries.size,
            MihoyoGame.entries.map { it.id }.toSet().size,
        )
        assertEquals(
            MihoyoGame.entries.size,
            MihoyoGame.entries.map { it.actId }.toSet().size,
        )
    }
}
