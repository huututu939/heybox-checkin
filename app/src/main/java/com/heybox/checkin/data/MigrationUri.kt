package com.heybox.checkin.data

import java.net.URI
import java.security.SecureRandom
import java.util.Base64

/** 旧机出示的局域网迁移码内容；[key] 只留在二维码里，不随网络请求发送。 */
internal data class MigrationInvite(
    val host: String,
    val port: Int,
    val token: String,
    val key: ByteArray,
)

internal object MigrationUri {

    const val SCHEME = "heybox-migrate"
    private const val AUTHORITY = "v1"
    private const val MAX_LENGTH = 512
    private const val TOKEN_BYTES = 16

    fun randomToken(random: SecureRandom = SecureRandom()): String =
        encodeBase64(ByteArray(TOKEN_BYTES).also(random::nextBytes))

    fun encodeKey(key: ByteArray): String = encodeBase64(key)

    fun build(host: String, port: Int, token: String, key: ByteArray): String {
        require(validHost(host)) { "局域网地址无效" }
        require(port in 1..65535) { "端口无效" }
        require(validToken(token)) { "迁移码无效" }
        require(key.size == MigrationCrypto.KEY_BYTES) { "密钥长度无效" }
        return "$SCHEME://$AUTHORITY?host=$host&port=$port&token=$token&key=${encodeKey(key)}"
    }

    fun parse(raw: String): MigrationInvite? {
        if (raw.isBlank() || raw.length > MAX_LENGTH) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (uri.scheme != SCHEME || uri.authority != AUTHORITY) return null
        if (!uri.path.isNullOrEmpty() || uri.fragment != null || uri.userInfo != null) return null
        val query = uri.rawQuery ?: return null
        val params = LinkedHashMap<String, String>()
        query.split('&').forEach { part ->
            val index = part.indexOf('=')
            if (index <= 0) return null
            val name = part.substring(0, index)
            val value = part.substring(index + 1)
            if (name !in setOf("host", "port", "token", "key") || params.put(name, value) != null) return null
        }
        val host = params["host"] ?: return null
        val port = params["port"]?.toIntOrNull() ?: return null
        val token = params["token"] ?: return null
        val keyText = params["key"] ?: return null
        if (!validHost(host) || port !in 1..65535 || !validToken(token)) return null
        val key = decodeBase64(keyText) ?: return null
        if (key.size != MigrationCrypto.KEY_BYTES) return null
        return MigrationInvite(host = host, port = port, token = token, key = key)
    }

    private fun validHost(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it in '0'..'9' } &&
                (part.toIntOrNull() ?: -1) in 0..255
        }
    }

    private fun validToken(token: String): Boolean =
        token.length in 16..64 && token.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    private fun encodeBase64(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun decodeBase64(text: String): ByteArray? = runCatching {
        Base64.getUrlDecoder().decode(text)
    }.getOrNull()
}
