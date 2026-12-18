package com.heybox.checkin.core.platform.netease

import java.math.BigInteger
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 网易云 web 端接口的加密（社区叫 weapi）。
 *
 * 请求体是两个字段：`params`（加密后的 JSON）和 `encSecKey`（加密后的随机密钥）。
 * 流程：
 * 1. 取一个 16 位随机字符串 `secretKey`
 * 2. 用固定 key 把 JSON 做一次 AES-128-CBC，输出 Base64
 * 3. 用 `secretKey` 再做一次 AES-128-CBC，输出 Base64 —— 这是 `params`
 * 4. 把 `secretKey` **倒序**后用 RSA 公钥做模幂，输出 512 位十六进制 —— 这是 `encSecKey`
 *
 * 这些常量是网易云前端公开的，接口本身是私有协议：
 * 用它有风控风险，所以只在「续期」和「领 VIP 奖励」这类低频请求上用。
 */
internal object WeApi {

    /** 两层 AES 都用它。 */
    private const val IV = "0102030405060708"

    /** 第一层 AES 的固定 key。 */
    private const val PRESET_KEY = "0CoJUm6Qyw8W8jud"

    /** 加密 encSecKey 用的 RSA 公钥（网易云前端公开的那把，1024 位）。 */
    private const val PUBLIC_KEY = """-----BEGIN PUBLIC KEY-----
MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDgtQn2JZ34ZC28NWYpAUd98iZ37
BUrX/aKzmFbt7clFSs6sXqHauqKWqdtLkF2KexO40H1YTX8z2lSgBBOAxLsvaklV8k
4cBFK9snQXE9/DDaFt6Rr7iVZMldczhC0JNgTz+SHXT6CBHuX3e9SdB1Ua44oncaTW
z7OBGLbCiK45wIDAQAB
-----END PUBLIC KEY-----"""

    private val random = SecureRandom()

    private val rsaModulus: BigInteger by lazy {
        val der = PUBLIC_KEY
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace(Regex("\\s"), "")
        val spec = X509EncodedKeySpec(Base64.getDecoder().decode(der))
        (KeyFactory.getInstance("RSA").generatePublic(spec) as RSAPublicKey).modulus
    }

    /** 加密后的请求体：`params` 与 `encSecKey`。 */
    fun encrypt(payload: String): Map<String, String> {
        val secret = randomKey()
        val first = aesCbcBase64(PRESET_KEY, payload.toByteArray(Charsets.UTF_8))
        val second = aesCbcBase64(secret, first.toByteArray(Charsets.UTF_8))
        return mapOf(
            "params" to second,
            "encSecKey" to rsaEncrypt(secret.reversed()),
        )
    }

    /** 16 位随机字母数字。 */
    private fun randomKey(): String {
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        return buildString {
            repeat(16) { append(chars[random.nextInt(chars.length)]) }
        }
    }

    /** AES-128-CBC + PKCS5Padding，输出 Base64。 */
    private fun aesCbcBase64(key: String, data: ByteArray): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec(IV.toByteArray(Charsets.UTF_8)),
        )
        return Base64.getEncoder().encodeToString(cipher.doFinal(data))
    }

    /**
     * RSA 公钥加密：纯模幂，不做填充。
     *
     * 明文只有 16 字节，远小于模数，Java 的 `Cipher`（PKCS1 随机填充 / NoPadding 要求等长）
     * 都不对位；服务端解出来就是一个定长的十六进制串，所以这里自己算模幂。
     */
    private fun rsaEncrypt(plain: String): String {
        val m = BigInteger(1, plain.toByteArray(Charsets.UTF_8))
        val c = m.modPow(BigInteger.valueOf(65537), rsaModulus)
        return c.toString(16).padStart(rsaModulus.bitLength() / 4, '0')
    }
}
