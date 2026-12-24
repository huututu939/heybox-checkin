package com.heybox.checkin

import com.heybox.checkin.data.MigrationCrypto
import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MigrationCryptoTest {

    private val random = SecureRandom()

    @Test
    fun `口令模式加密再解密还原原文`() {
        val plain = "盒签迁移包 SESSDATA=very-secret-cookie".toByteArray()
        val passphrase = "correct-horse-1".toCharArray()

        val sealed = MigrationCrypto.sealWithPassphrase(plain, passphrase, iterations = 10_000, random = random)
        val opened = MigrationCrypto.openWithPassphrase(sealed, passphrase)

        assertArrayEquals(plain, opened)
        assertEquals(MigrationCrypto.MODE_PASSPHRASE, MigrationCrypto.modeOf(sealed))
        assertTrue(sealed.size > plain.size)
    }

    @Test
    fun `同一份明文两次加密密文不同`() {
        val plain = "hello".toByteArray()
        val passphrase = "correct-horse-1".toCharArray()
        val a = MigrationCrypto.sealWithPassphrase(plain, passphrase, iterations = 10_000, random = random)
        val b = MigrationCrypto.sealWithPassphrase(plain, passphrase, iterations = 10_000, random = random)

        assertFalse(a.contentEquals(b))
    }

    @Test
    fun `密文里不出现明文`() {
        val marker = "SESSDATA=very-secret-cookie"
        val plain = "前$marker 后".toByteArray()
        val sealed = MigrationCrypto.sealWithPassphrase(
            plain,
            "correct-horse-1".toCharArray(),
            iterations = 10_000,
            random = random,
        )

        val text = String(sealed, Charsets.ISO_8859_1)
        assertFalse(text.contains(marker))
        assertFalse(text.contains("前"))
    }

    @Test
    fun `口令不对报统一错误`() {
        val sealed = MigrationCrypto.sealWithPassphrase(
            "secret".toByteArray(),
            "correct-horse-1".toCharArray(),
            iterations = 10_000,
            random = random,
        )
        val error = runCatching {
            MigrationCrypto.openWithPassphrase(sealed, "wrong-password".toCharArray())
        }.exceptionOrNull()

        assertTrue(error is MigrationCrypto.MigrationCryptoException)
        assertEquals("口令不对或文件已损坏", error?.message)
    }

    @Test
    fun `篡改密文或头部都会失败`() {
        val sealed = MigrationCrypto.sealWithPassphrase(
            "secret".toByteArray(),
            "correct-horse-1".toCharArray(),
            iterations = 10_000,
            random = random,
        )
        val passphrase = "correct-horse-1".toCharArray()

        val tamperedBody = sealed.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x01).toByte() }
        val tamperedHeader = sealed.copyOf().also { it[20] = (it[20].toInt() xor 0x01).toByte() }

        assertTrue(runCatching { MigrationCrypto.openWithPassphrase(tamperedBody, passphrase) }.isFailure)
        assertTrue(runCatching { MigrationCrypto.openWithPassphrase(tamperedHeader, passphrase) }.isFailure)
    }

    @Test
    fun `截断和空内容都拒绝`() {
        val sealed = MigrationCrypto.sealWithPassphrase(
            "secret".toByteArray(),
            "correct-horse-1".toCharArray(),
            iterations = 10_000,
            random = random,
        )
        val passphrase = "correct-horse-1".toCharArray()

        assertTrue(runCatching { MigrationCrypto.openWithPassphrase(sealed.copyOf(sealed.size - 1), passphrase) }.isFailure)
        assertTrue(runCatching { MigrationCrypto.openWithPassphrase(ByteArray(0), passphrase) }.isFailure)
        assertNull(MigrationCrypto.modeOf(ByteArray(4)))
    }

    @Test
    fun `口令长度有下限`() {
        val error = runCatching {
            MigrationCrypto.sealWithPassphrase("secret".toByteArray(), "short".toCharArray())
        }.exceptionOrNull()

        assertTrue(error is MigrationCrypto.MigrationCryptoException)
        assertTrue(error?.message?.contains("至少 8 位") == true)
    }

    @Test
    fun `随机密钥模式往返且错误密钥失败`() {
        val plain = "直传内容".toByteArray()
        val key = MigrationCrypto.randomKey(random)

        val sealed = MigrationCrypto.sealWithKey(plain, key, random)
        assertArrayEquals(plain, MigrationCrypto.openWithKey(sealed, key))
        assertEquals(MigrationCrypto.MODE_RAW_KEY, MigrationCrypto.modeOf(sealed))
        assertFalse(sealed.contentEquals(plain))

        val otherKey = MigrationCrypto.randomKey(random)
        assertNotEquals(key.toList(), otherKey.toList())
        assertTrue(runCatching { MigrationCrypto.openWithKey(sealed, otherKey) }.isFailure)
        assertTrue(runCatching { MigrationCrypto.openWithPassphrase(sealed, "correct-horse-1".toCharArray()) }.isFailure)
        assertTrue(runCatching { MigrationCrypto.openWithKey(sealed, ByteArray(16)) }.isFailure)
    }

    @Test
    fun `迭代次数超出范围拒绝`() {
        assertTrue(
            runCatching {
                MigrationCrypto.sealWithPassphrase(
                    "secret".toByteArray(),
                    "correct-horse-1".toCharArray(),
                    iterations = 999,
                )
            }.isFailure,
        )
        assertTrue(
            runCatching {
                MigrationCrypto.sealWithPassphrase(
                    "secret".toByteArray(),
                    "correct-horse-1".toCharArray(),
                    iterations = 3_000_000,
                )
            }.isFailure,
        )
    }
}
