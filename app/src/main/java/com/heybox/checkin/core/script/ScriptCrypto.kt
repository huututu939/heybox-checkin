package com.heybox.checkin.core.script

import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** 脚本宿主加密原语：摘要 / HMAC / Base64 / URL 编码 / AES。输入输出都是 UTF-8 文本或 Base64。 */
internal object ScriptCrypto {

    fun md5(value: String): String = digestHex("MD5", value)
    fun sha1(value: String): String = digestHex("SHA-1", value)
    fun sha256(value: String): String = digestHex("SHA-256", value)

    fun hmacMd5(value: String, key: String): String = hmacHex("HmacMD5", value, key)
    fun hmacSha256(value: String, key: String): String = hmacHex("HmacSHA256", value, key)

    fun base64Encode(value: String): String =
        Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))

    fun base64Decode(value: String): String =
        String(Base64.getDecoder().decode(value.trim()), Charsets.UTF_8)

    fun base64UrlEncode(value: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(Charsets.UTF_8))

    fun urlEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    fun aesCbcEncrypt(text: String, key: String, iv: String): String =
        aes("AES/CBC/PKCS5Padding", Cipher.ENCRYPT_MODE, text, key, iv)

    fun aesCbcDecrypt(cipherBase64: String, key: String, iv: String): String =
        aes("AES/CBC/PKCS5Padding", Cipher.DECRYPT_MODE, cipherBase64, key, iv)

    fun aesEcbEncrypt(text: String, key: String): String =
        aes("AES/ECB/PKCS5Padding", Cipher.ENCRYPT_MODE, text, key, null)

    fun aesEcbDecrypt(cipherBase64: String, key: String): String =
        aes("AES/ECB/PKCS5Padding", Cipher.DECRYPT_MODE, cipherBase64, key, null)

    fun randomHex(byteCount: Int): String {
        require(byteCount in 1..64) { "randomHex 字节数必须在 1~64 之间" }
        val bytes = ByteArray(byteCount)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun aes(transformation: String, mode: Int, input: String, key: String, iv: String?): String {
        val cipher = Cipher.getInstance(transformation)
        val keyBytes = key.toByteArray(Charsets.UTF_8)
        require(keyBytes.size == 16 || keyBytes.size == 24 || keyBytes.size == 32) {
            "AES 密钥必须是 16 / 24 / 32 字节（当前 ${keyBytes.size}）"
        }
        val keySpec = SecretKeySpec(keyBytes, "AES")
        if (iv != null) {
            val ivBytes = iv.toByteArray(Charsets.UTF_8)
            require(ivBytes.size == 16) { "AES-CBC 的 iv 必须是 16 字节（当前 ${ivBytes.size}）" }
            cipher.init(mode, keySpec, IvParameterSpec(ivBytes))
        } else {
            cipher.init(mode, keySpec)
        }
        return if (mode == Cipher.ENCRYPT_MODE) {
            Base64.getEncoder().encodeToString(cipher.doFinal(input.toByteArray(Charsets.UTF_8)))
        } else {
            String(cipher.doFinal(Base64.getDecoder().decode(input.trim())), Charsets.UTF_8)
        }
    }

    private fun digestHex(algorithm: String, value: String): String =
        MessageDigest.getInstance(algorithm)
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun hmacHex(algorithm: String, value: String, key: String): String {
        val mac = Mac.getInstance(algorithm)
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), algorithm))
        return mac.doFinal(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
