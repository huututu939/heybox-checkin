package com.heybox.checkin.data

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Agent 协议层的错误：code 对应协议里的固定错误码。 */
internal class AgentApiException(
    val code: String,
    message: String,
    val details: JSONObject? = null,
) : Exception(message)

/**
 * Agent 模式的本机 TCP 协议（HEYBOX-AGENT/1）。
 *
 * 只包含与 Android 无关的编解码、握手与配额逻辑，便于纯 JVM 单测。
 * 明文 TCP 上不传 token：App 发 nonce，Agent 回 HMAC-SHA256(token, nonce)。
 */
internal object AgentProtocol {

    const val PROTOCOL = "HEYBOX-AGENT/1"
    const val MAX_FRAME_BYTES = 512 * 1024
    const val HANDSHAKE_LINE_LIMIT = 128
    const val REQUESTS_PER_MINUTE = 60
    const val REQUESTS_PER_CONNECTION = 200
    const val REQUESTS_PER_WINDOW = 600
    const val PROBE_MAX_DOMAINS = 20
    const val MAX_DRAFTS = 50

    val METHODS = listOf(
        "PING", "LIST_RECIPES", "GET_RECIPE", "PUT_RECIPE", "DELETE_RECIPE",
        "SET_CREDENTIAL", "TEST_RECIPE", "PROBE", "LIST_CUSTOM_ACCOUNTS",
        "LIST_SCRIPTS", "GET_SCRIPT", "PUT_SCRIPT", "DELETE_SCRIPT", "TEST_SCRIPT",
    )

    private val random = SecureRandom()
    private val TOKEN_PATTERN = Regex("^[0-9a-f]{32}$")

    fun generateToken(): String =
        ByteArray(16).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    fun generateNonce(): String =
        ByteArray(32).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    fun authFor(token: String, nonce: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(token.toByteArray(Charsets.US_ASCII), "HmacSHA256"))
        return mac.doFinal(nonce.toByteArray(Charsets.US_ASCII)).joinToString("") { "%02x".format(it) }
    }

    fun verifyAuth(token: String, nonce: String, received: String): Boolean {
        val expected = authFor(token, nonce).toByteArray(Charsets.US_ASCII)
        return MessageDigest.isEqual(expected, received.trim().lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII))
    }

    /* ------------------------------------------------------------ 配对串 */

    data class Pairing(val host: String, val port: Int, val token: String)

    fun buildPairing(host: String, port: Int, token: String): String {
        val normalizedHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        return "heybox-agent://$normalizedHost:$port?t=$token"
    }

    fun parsePairing(raw: String?): Pairing? {
        if (raw.isNullOrBlank()) return null
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase(Locale.ROOT) != "heybox-agent") return null
        val host = uri.host ?: return null
        val port = uri.port
        if (port !in 1..65535) return null
        val query = uri.rawQuery ?: return null
        val token = query.split('&')
            .mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null else part.substring(0, idx) to part.substring(idx + 1)
            }
            .firstOrNull { it.first == "t" }?.second
            ?: return null
        if (!TOKEN_PATTERN.matches(token)) return null
        return Pairing(host, port, token)
    }

    /* ------------------------------------------------------------ 帧 */

    class FrameException(message: String) : Exception(message)

    data class Frame(val kind: String, val payload: String)

    fun readLine(input: InputStream, limit: Int = HANDSHAKE_LINE_LIMIT): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val value = input.read()
            if (value < 0) {
                return if (out.size() == 0) null else out.toString("UTF-8")
            }
            if (value == '\n'.code) return out.toString("UTF-8").trimEnd('\r')
            if (out.size() >= limit) return null
            out.write(value)
        }
    }

    private fun readExact(input: InputStream, length: Int): ByteArray? {
        val bytes = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(bytes, offset, length - offset)
            if (read < 0) return null
            offset += read
        }
        return bytes
    }

    fun readFrame(input: InputStream): Frame? {
        val line = readLine(input, 64) ?: return null
        val parts = line.trim().split(' ')
        if (parts.size != 2) throw FrameException("帧头不合法")
        val kind = parts[0]
        val length = parts[1].toIntOrNull() ?: throw FrameException("帧长度不合法")
        if (length < 0 || length > MAX_FRAME_BYTES) throw FrameException("帧超过大小上限")
        val payload = readExact(input, length) ?: throw FrameException("连接中断")
        return Frame(kind, String(payload, Charsets.UTF_8))
    }

    fun writeFrame(output: OutputStream, kind: String, payload: String) {
        val bytes = payload.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FRAME_BYTES) throw FrameException("帧超过大小上限")
        output.write("$kind ${bytes.size}\n".toByteArray(Charsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    /* ------------------------------------------------------------ 配额 */

    data class QuotaSnapshot(
        val perMinuteUsed: Int,
        val perConnectionUsed: Int,
        val windowUsed: Int,
    )

    /**
     * 整个 Agent 模式窗口内的配额：60 次/分钟、600 次/窗口。
     * 每连接 200 次由连接循环单独计数。
     */
    class WindowQuota(private val now: () -> Long = System::currentTimeMillis) {
        private val minuteStamps = ArrayDeque<Long>()
        private var windowUsed = 0

        @Synchronized
        fun consume() {
            val time = now()
            while (minuteStamps.isNotEmpty() && time - minuteStamps.first() >= 60_000L) {
                minuteStamps.removeFirst()
            }
            if (minuteStamps.size >= REQUESTS_PER_MINUTE) {
                throw AgentApiException("QUOTA_EXCEEDED", "每分钟请求超过 $REQUESTS_PER_MINUTE 次")
            }
            if (windowUsed >= REQUESTS_PER_WINDOW) {
                throw AgentApiException("QUOTA_EXCEEDED", "本次 Agent 模式请求总数超过 $REQUESTS_PER_WINDOW 次")
            }
            minuteStamps.addLast(time)
            windowUsed++
        }

        @Synchronized
        fun snapshot(perConnectionUsed: Int = 0): QuotaSnapshot =
            QuotaSnapshot(minuteStamps.size, perConnectionUsed, windowUsed)

        @Synchronized
        fun windowUsed(): Int = windowUsed
    }
}

/** Agent 模式页的审计日志：只记方法、配方 id/目标域名与结果，不记凭据值。 */
internal data class AgentAuditEntry(
    val at: Long,
    val method: String,
    val target: String,
    val ok: Boolean,
    val note: String,
)

internal object AgentAuditLog {
    private const val MAX_ENTRIES = 200
    private val entries = ArrayDeque<AgentAuditEntry>()

    @Synchronized
    fun record(entry: AgentAuditEntry) {
        entries.addLast(entry)
        while (entries.size > MAX_ENTRIES) entries.removeFirst()
    }

    @Synchronized
    fun recent(limit: Int = MAX_ENTRIES): List<AgentAuditEntry> = entries.takeLast(limit)

    @Synchronized
    fun clear() = entries.clear()
}

/** Agent 模式的运行状态快照（界面与通知用；进程内单例）。 */
internal object AgentModeState {
    @Volatile var running: Boolean = false
    @Volatile var pairingUri: String? = null
    @Volatile var lanAddress: String? = null
    @Volatile var connectedHost: String? = null
    @Volatile var connectedSince: Long = 0L
    @Volatile var lastError: String? = null
    @Volatile var api: AgentApi? = null

    fun reset() {
        running = false
        pairingUri = null
        lanAddress = null
        connectedHost = null
        connectedSince = 0L
        lastError = null
        api = null
    }
}
