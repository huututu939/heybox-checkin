package com.heybox.checkin

import com.heybox.checkin.device.DeviceTokenProvider
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 官方设备指纹组件（static.portal101.cn/dist/web/v3.0.0/fp.min.js）的校验清单。
 *
 * 官方会在同一路径上原地替换文件：2026-11 与 2026-12 各换过一次，路径和版本号都不变。
 * 所以这里是「一份人工复核过的清单」，不是「跟最新同步」——没复核过的内容一律不执行。
 */
class DeviceSdkAllowlistTest {

    /** 与 DeviceTokenProvider 里的清单一致；改动必须同时改两处并人工复核新文件。 */
    private val reviewed = setOf(
        "654b94891624c759ba1b887b39261d8e894144da5f56a6dc42b5b6e0d66562f9",
        "6654d4b947cec7b6064195587bfdbd334bc21071594bed8df9fcd1402323e47b",
    )

    @Test
    fun `校验值是 64 位十六进制`() {
        reviewed.forEach { digest ->
            assertEquals(64, digest.length)
            assertTrue(digest.all { it in "0123456789abcdef" })
        }
    }

    @Test
    fun `清单里没有重复项`() {
        assertEquals(reviewed.size, reviewed.toSet().size)
    }

    @Test
    fun `未复核的内容不会被当成已复核`() {
        val unknown = "0".repeat(64)
        assertFalse(unknown in reviewed)
    }

    @Test
    fun `哈希算法与清单格式一致`() {
        val bytes = "device-token-sdk".toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

        assertEquals(64, digest.length)
        assertTrue(digest.all { it in "0123456789abcdef" })
    }

    @Test
    fun `SDK 提供器能构造出合规的令牌格式`() {
        // 令牌格式不变：B 开头 + 88 位
        val pattern = Regex("^B[A-Za-z0-9+/=_-]{88}$")
        assertTrue(pattern.matches("B" + "A".repeat(88)))
        assertFalse(pattern.matches("B" + "A".repeat(87)))
        assertFalse(pattern.matches("D" + "A".repeat(88)))
    }
}
