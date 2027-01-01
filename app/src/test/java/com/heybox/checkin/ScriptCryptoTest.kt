package com.heybox.checkin

import com.heybox.checkin.core.script.ScriptCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 脚本宿主加密原语。 */
class ScriptCryptoTest {

    @Test
    fun 摘要与HMAC与表达式引擎一致() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", ScriptCrypto.md5("abc"))
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", ScriptCrypto.sha1("abc"))
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ScriptCrypto.sha256("abc"),
        )
        assertEquals("d2fe98063f876b03193afb49b4979591", ScriptCrypto.hmacMd5("abc", "key"))
        assertEquals(
            "9c196e32dc0175f86f4b1cb89289d6619de6bee699e4c378e68309ed97a1a6ab",
            ScriptCrypto.hmacSha256("abc", "key"),
        )
    }

    @Test
    fun Base64与URL编码往返() {
        val encoded = ScriptCrypto.base64Encode("你好 abc")
        assertEquals("你好 abc", ScriptCrypto.base64Decode(encoded))
        assertEquals("a%20b%2Bc", ScriptCrypto.urlEncode("a b+c"))
    }

    @Test
    fun AES_CBC与ECB往返() {
        val key = "0123456789abcdef"
        val iv = "abcdef0123456789"
        val cipher = ScriptCrypto.aesCbcEncrypt("hello 盒签", key, iv)
        assertEquals("hello 盒签", ScriptCrypto.aesCbcDecrypt(cipher, key, iv))
        val ecb = ScriptCrypto.aesEcbEncrypt("hello 盒签", key)
        assertEquals("hello 盒签", ScriptCrypto.aesEcbDecrypt(ecb, key))
    }

    @Test
    fun randomHex长度与字符集正确() {
        val hex = ScriptCrypto.randomHex(16)
        assertEquals(32, hex.length)
        assertTrue(hex.all { it in '0'..'9' || it in 'a'..'f' })
    }
}
