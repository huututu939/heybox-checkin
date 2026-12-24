package com.heybox.checkin.core.platform.quark

import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 夸克网盘的凭据信封。
 *
 * 夸克的请求带着一组 wg 三元组（kps / sign / vcode），服务端用同一把密钥解开
 * 才能认出是哪个账号。这组参数**不需要抓包**：密钥与算法是公开协议，可以在本地现算。
 *
 * 算法来自 `nircikt/magpie-kbot`（MIT）——照着它的 `src/wsg.mjs`、`src/signer.mjs`
 * 移植到 Kotlin，见 THIRD_PARTY_NOTICES.md。
 *
 * 两把密钥都在用：`SECRET` 是移动端这套（网盘接口认它），`SECRET_PC` 是 PC 客户端那套。
 */
internal object QuarkCrypto {

    /** 移动端信封密钥（网盘接口用这套）。 */
    private const val SECRET = "64b6dab569294b3e99ad04e140b66302"

    /** PC 客户端那把密钥；留着是因为夸克随时可能换。 */
    private const val SECRET_PC = "C88EAC2B-F07C-4FE2-ABDF-C8F049C46C7B"

    /** 信封头部的两字节大端序号。 */
    private const val SECURE_NO = 0x3714

    /** UOP 通道签名的固定盐。 */
    private const val UOP_SALT = "cti30uk26JyjgDQI"

    /** 签名结果前面带的固定前缀。 */
    private const val SECURE_NO_HEX = "3714"

    fun md5Hex(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun hmacSha1Hex(key: String, text: String): String {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA1"))
        return mac.doFinal(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /**
     * UOP 通道的请求签名。
     *
     * 注意签名的 key 是**排序后**拼的，而真正发出去的 query 是**插入顺序**——
     * 两者不一样，少写这一层服务端会当成没签名。
     */
    fun uopSign(params: Map<String, String>): String {
        val text = params.keys.sorted().joinToString("") { "$it=${params[it]}" } + UOP_SALT
        return SECURE_NO_HEX + hmacSha1Hex(SECRET, text)
    }

    /** 把明文装进信封：两字节序号 + AES-128-CBC，整体 base64。 */
    fun encrypt(plain: String, secret: String = SECRET): String {
        val init = keyIv(secret)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(init, "AES"), IvParameterSpec(init))
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val prefix = byteArrayOf((SECURE_NO ushr 8).toByte(), (SECURE_NO and 0xFF).toByte())
        return Base64.getEncoder().encodeToString(prefix + body)
    }

    /**
     * 拆信封。
     *
     * 服务端的响应体开头带一段标记，base64 解出来会整体错位，
     * 所以两种切法都试一遍，返回能解出明文的那次。
     */
    fun decryptAny(value: String, secret: String = SECRET): String? {
        val trimmed = value.trim()
        val candidates = listOf(trimmed, trimmed.removePrefix("Nx"))
        for (candidate in candidates) {
            runCatching {
                val raw = Base64.getDecoder().decode(candidate)
                if (raw.size <= 2) return@runCatching null
                val init = keyIv(secret)
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(init, "AES"), IvParameterSpec(init))
                String(cipher.doFinal(raw.copyOfRange(2, raw.size)), Charsets.UTF_8)
            }.getOrNull()?.let { return it }
        }
        return null
    }

    /** key 与 iv 都是密钥的 MD5 前 16 位（当 ASCII 用）。 */
    private fun keyIv(secret: String): ByteArray =
        md5Hex(secret).substring(0, 16).toByteArray(Charsets.US_ASCII)

    /**
     * 现算一组 wg 三元组。
     *
     * `vcode` 是当前毫秒时间戳；换一组值就是换一次身份，
     * 所以签到前现算一次就行，不用缓存。
     */
    fun mint(ticket: String, uid: String, nickname: String, vcode: String): Wg {
        val kps = encrypt("token=$ticket&uid=$uid&nickname=$nickname")
        val source = "${vcode.substring(0, 5)}$ticket$uid$nickname${vcode.last()}"
        val sign = encrypt(md5Hex(source).uppercase())
        return Wg(kps = kps, sign = sign, vcode = vcode)
    }

    /** 现算出来的凭据三元组。 */
    data class Wg(val kps: String, val sign: String, val vcode: String)

    /** 备用密钥的指纹，调试时用来判断服务端换了哪一套。 */
    fun pcSecretFingerprint(): String = md5Hex(SECRET_PC).substring(0, 8)
}
