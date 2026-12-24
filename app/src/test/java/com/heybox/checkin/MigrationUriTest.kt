package com.heybox.checkin

import com.heybox.checkin.data.MigrationCrypto
import com.heybox.checkin.data.MigrationUri
import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MigrationUriTest {

    private val key = ByteArray(MigrationCrypto.KEY_BYTES) { it.toByte() }
    private val token = MigrationUri.randomToken(SecureRandom())

    @Test
    fun `迁移码往返`() {
        val raw = MigrationUri.build("192.168.1.23", 51234, token, key)
        val parsed = MigrationUri.parse(raw)

        assertNotNull(parsed)
        assertEquals("192.168.1.23", parsed!!.host)
        assertEquals(51234, parsed.port)
        assertEquals(token, parsed.token)
        assertArrayEquals(key, parsed.key)
        assertTrue(raw.startsWith("heybox-migrate://v1?"))
        assertTrue(raw.contains("key="))
    }

    @Test
    fun `非法地址一律拒绝`() {
        val good = MigrationUri.build("192.168.1.23", 51234, token, key)
        val bad = listOf(
            "",
            "https://192.168.1.23:51234/?token=$token&key=${MigrationUri.encodeKey(key)}",
            "heybox-migrate://v2?host=192.168.1.23&port=51234&token=$token&key=${MigrationUri.encodeKey(key)}",
            "heybox-migrate://v1?host=999.1.1.1&port=51234&token=$token&key=${MigrationUri.encodeKey(key)}",
            "heybox-migrate://v1?host=192.168.1.23&port=0&token=$token&key=${MigrationUri.encodeKey(key)}",
            "heybox-migrate://v1?host=192.168.1.23&port=70000&token=$token&key=${MigrationUri.encodeKey(key)}",
            "heybox-migrate://v1?host=192.168.1.23&port=51234&token=short&key=${MigrationUri.encodeKey(key)}",
            "heybox-migrate://v1?host=192.168.1.23&port=51234&token=$token&key=short",
            "heybox-migrate://v1?host=192.168.1.23&port=51234&token=$token",
            "heybox-migrate://v1?host=192.168.1.23&port=51234&token=$token&key=${MigrationUri.encodeKey(key)}&extra=1",
            "heybox-migrate://v1/path?host=192.168.1.23&port=51234&token=$token&key=${MigrationUri.encodeKey(key)}",
            good + "x".repeat(600),
        )
        bad.forEach { assertNull(it, MigrationUri.parse(it)) }
    }

    @Test
    fun `token 是 URL 安全字符且长度足够`() {
        val token = MigrationUri.randomToken(SecureRandom())
        assertTrue(token.length >= 20)
        assertTrue(token.all { it.isLetterOrDigit() || it == '-' || it == '_' })
    }

    @Test
    fun `端口边界可用`() {
        assertNotNull(MigrationUri.parse(MigrationUri.build("10.0.0.1", 1, token, key)))
        assertNotNull(MigrationUri.parse(MigrationUri.build("10.0.0.1", 65535, token, key)))
    }
}
