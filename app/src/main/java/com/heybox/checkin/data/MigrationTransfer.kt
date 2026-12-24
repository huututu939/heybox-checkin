package com.heybox.checkin.data

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest

/**
 * 局域网换机直传的极简协议。
 *
 * 旧机 [Host] 监听一个随机端口，把已经加密好的迁移包原样发出去；新机 [Client] 用二维码里的
 * token 认证后读取。密钥不在协议里，只在二维码里——即使有人抓到局域网流量也解不开。
 * 走原始 TCP，不走 HTTP，所以不需要放开全局明文流量。
 */
internal object MigrationTransfer {

    const val PROTOCOL = "HEYBOX-MIGRATE/1"
    const val MAX_ATTEMPTS = 5
    const val MAX_PACKAGE_BYTES = 16 * 1024 * 1024
    const val DEFAULT_TIMEOUT_MS = 180_000L
    const val CONNECT_TIMEOUT_MS = 10_000
    const val READ_TIMEOUT_MS = 30_000
    private const val LINE_LIMIT = 128

    class TransferException(message: String) : Exception(message)

    sealed interface HostResult {
        data object Delivered : HostResult
        data object Expired : HostResult
        data object Cancelled : HostResult
        data class Failed(val message: String) : HostResult
    }

    /**
     * 旧机侧。构造时就开始监听；[await] 是阻塞调用，放到 IO 线程上跑。
     * 发完一次就关闭；[close] 可以从其他线程调用（取消/离开页面）。
     */
    class Host(
        private val ciphertext: ByteArray,
        private val token: String,
        private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        private val server: ServerSocket = ServerSocket(0),
    ) : Closeable {

        @Volatile
        private var closed = false

        val port: Int = server.localPort

        init {
            require(ciphertext.isNotEmpty() && ciphertext.size <= MAX_PACKAGE_BYTES) { "迁移包大小异常" }
            require(token.isNotBlank()) { "迁移码为空" }
        }

        fun await(): HostResult {
            val deadline = System.currentTimeMillis() + timeoutMs
            var attempts = 0
            try {
                while (!closed) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) return HostResult.Expired
                    server.soTimeout = remaining.coerceAtMost(500L).toInt().coerceAtLeast(1)
                    val socket = try {
                        server.accept()
                    } catch (e: SocketTimeoutException) {
                        continue
                    } catch (e: IOException) {
                        return if (closed) HostResult.Cancelled else HostResult.Failed("监听失败")
                    }
                    attempts++
                    var delivered = false
                    try {
                        socket.use { s ->
                            s.soTimeout = 5_000
                            val input = s.getInputStream()
                            val line = readLine(input, LINE_LIMIT)
                            val parts = line?.split(' ')
                            val ok = parts != null && parts.size == 2 && parts[0] == PROTOCOL &&
                                MessageDigest.isEqual(
                                    parts[1].toByteArray(Charsets.UTF_8),
                                    token.toByteArray(Charsets.UTF_8),
                                )
                            val out = s.getOutputStream()
                            if (!ok) {
                                out.write("DENIED\n".toByteArray(Charsets.UTF_8))
                                out.flush()
                            } else {
                                out.write("OK ${ciphertext.size}\n".toByteArray(Charsets.UTF_8))
                                out.write(ciphertext)
                                out.flush()
                                delivered = true
                            }
                        }
                    } catch (e: IOException) {
                        if (closed) return HostResult.Cancelled
                    }
                    if (delivered) return HostResult.Delivered
                    if (attempts >= MAX_ATTEMPTS) return HostResult.Failed("尝试次数过多")
                }
                return HostResult.Cancelled
            } finally {
                close()
            }
        }

        override fun close() {
            closed = true
            runCatching { server.close() }
        }
    }

    /**
     * 新机侧：按二维码里的地址取回密文。失败抛出带用户可读文案的 [TransferException]。
     */
    fun receive(
        host: String,
        port: Int,
        token: String,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
    ): ByteArray {
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
                socket.soTimeout = readTimeoutMs
                val out = socket.getOutputStream()
                out.write("$PROTOCOL $token\n".toByteArray(Charsets.UTF_8))
                out.flush()
                val input = socket.getInputStream()
                val status = readLine(input, 64) ?: throw TransferException("旧手机没有回应")
                if (status == "DENIED") throw TransferException("迁移码不对或已失效")
                if (!status.startsWith("OK ")) throw TransferException("旧手机返回的数据不完整")
                val length = status.removePrefix("OK ").toIntOrNull()
                    ?: throw TransferException("旧手机返回的数据不完整")
                if (length <= 0 || length > MAX_PACKAGE_BYTES) throw TransferException("迁移包大小异常")
                return readExactly(input, length) ?: throw TransferException("接收中断，请重试")
            }
        } catch (e: TransferException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw TransferException("连接超时，请确认两台手机在同一个 Wi-Fi")
        } catch (e: IOException) {
            throw TransferException("连接失败，请确认两台手机在同一个 Wi-Fi")
        }
    }

    private fun readLine(input: InputStream, limit: Int): String? {
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val value = input.read()
            if (value < 0) return if (out.size() == 0) null else out.toString("UTF-8")
            if (value == '\n'.code) return out.toString("UTF-8").trimEnd('\r')
            if (out.size() >= limit) return null
            out.write(value)
        }
    }

    private fun readExactly(input: InputStream, length: Int): ByteArray? {
        val data = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(data, offset, length - offset)
            if (read < 0) return null
            offset += read
        }
        return data
    }
}
