package com.heybox.checkin.data

import org.json.JSONObject
import java.io.Closeable
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Agent 模式的局域网监听与连接循环。
 *
 * 与 Android 无关：AgentService 负责把它绑在 Wi-Fi 地址上并做前台通知；
 * 单测可以直接用 127.0.0.1 的临时端口验证握手、帧与配额。
 */
internal class AgentServer(
    private val api: AgentApi,
    private val token: String,
    bindAddress: InetAddress? = null,
    port: Int = 0,
    private val onConnectionChanged: (String?) -> Unit = {},
    private val onError: (String) -> Unit = {},
) : Closeable {

    private val server = ServerSocket(port, 8, bindAddress)
    val port: Int = server.localPort
    val host: String = bindAddress?.hostAddress ?: "127.0.0.1"
    val pairingUri: String = AgentProtocol.buildPairing(host, this.port, token)

    @Volatile
    private var running = true
    private var acceptThread: Thread? = null
    private val activeLock = Any()
    private var activeSocket: Socket? = null
    private var connectionSeq = 0

    fun start() {
        if (!running) return
        acceptThread = Thread({ acceptLoop() }, "agent-accept").apply {
            isDaemon = true
            start()
        }
    }

    private fun acceptLoop() {
        while (running) {
            val socket = try {
                server.accept()
            } catch (e: Exception) {
                if (running) onError("监听失败：${e.javaClass.simpleName}")
                break
            }
            connectionSeq++
            Thread({ handleSocket(socket) }, "agent-conn-$connectionSeq").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handleSocket(socket: Socket) {
        try {
            if (!handshake(socket)) {
                runCatching { socket.close() }
                return
            }
            promote(socket)
            serve(socket)
        } catch (e: Exception) {
            // 连接阶段的异常不打断服务；主动停止时 running=false
        } finally {
            clearActive(socket)
            runCatching { socket.close() }
        }
    }

    private fun handshake(socket: Socket): Boolean {
        socket.soTimeout = 5_000
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        output.write("${AgentProtocol.PROTOCOL}\n".toByteArray(Charsets.US_ASCII))
        val nonce = AgentProtocol.generateNonce()
        output.write("NONCE $nonce\n".toByteArray(Charsets.US_ASCII))
        output.flush()
        val line = AgentProtocol.readLine(input, AgentProtocol.HANDSHAKE_LINE_LIMIT) ?: return false
        val parts = line.trim().split(' ')
        val ok = parts.size == 2 && parts[0] == "AUTH" && AgentProtocol.verifyAuth(token, nonce, parts[1])
        if (!ok) {
            runCatching {
                output.write("DENIED\n".toByteArray(Charsets.US_ASCII))
                output.flush()
            }
            return false
        }
        output.write("OK\n".toByteArray(Charsets.US_ASCII))
        output.flush()
        return true
    }

    private fun promote(socket: Socket) {
        val old = synchronized(activeLock) {
            val previous = activeSocket
            activeSocket = socket
            previous
        }
        old?.let { runCatching { it.close() } }
        onConnectionChanged(socket.inetAddress?.hostAddress)
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 0
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        var perConnection = 0
        while (running && !socket.isClosed) {
            val frame = try {
                AgentProtocol.readFrame(input)
            } catch (e: AgentProtocol.FrameException) {
                runCatching { respondError(output, "", AgentApiException("BAD_REQUEST", e.message ?: "帧不合法")) }
                break
            } catch (e: Exception) {
                break
            } ?: break
            if (frame.kind != "REQ") {
                runCatching { respondError(output, "", AgentApiException("BAD_REQUEST", "请求帧必须以 REQ 开头")) }
                break
            }
            perConnection++
            if (perConnection > AgentProtocol.REQUESTS_PER_CONNECTION) {
                runCatching {
                    respondError(
                        output,
                        "",
                        AgentApiException("QUOTA_EXCEEDED", "每连接请求超过 ${AgentProtocol.REQUESTS_PER_CONNECTION} 次"),
                    )
                }
                break
            }
            val request = runCatching { JSONObject(frame.payload) }.getOrNull()
            if (request == null) {
                runCatching { respondError(output, "", AgentApiException("BAD_REQUEST", "请求不是合法 JSON")) }
                continue
            }
            val id = request.optString("id", "")
            val method = request.optString("method", "")
            if (method.isBlank()) {
                runCatching { respondError(output, id, AgentApiException("BAD_REQUEST", "缺少 method")) }
                continue
            }
            val params = when {
                !request.has("params") || request.isNull("params") -> JSONObject()
                else -> request.optJSONObject("params")
                    ?: run {
                        runCatching { respondError(output, id, AgentApiException("BAD_REQUEST", "params 必须是对象")) }
                        continue
                    }
            }
            val outcome = api.handle(method, params)
            val response = JSONObject().put("id", id)
            when (outcome) {
                is AgentOutcome.Ok -> response.put("ok", true).put("result", outcome.result)
                is AgentOutcome.Failed -> {
                    val error = JSONObject()
                        .put("code", outcome.error.code)
                        .put("message", outcome.error.message ?: "请求失败")
                    outcome.error.details?.let { error.put("details", it) }
                    response.put("ok", false).put("error", error)
                }
            }
            try {
                AgentProtocol.writeFrame(output, "RES", response.toString())
            } catch (e: Exception) {
                break
            }
        }
    }

    private fun respondError(output: OutputStream, id: String, error: AgentApiException) {
        val response = JSONObject()
            .put("id", id)
            .put("ok", false)
            .put("error", JSONObject().put("code", error.code).put("message", error.message ?: "请求失败"))
        AgentProtocol.writeFrame(output, "RES", response.toString())
    }

    private fun clearActive(socket: Socket) {
        val cleared = synchronized(activeLock) {
            if (activeSocket === socket) {
                activeSocket = null
                true
            } else {
                false
            }
        }
        if (cleared) onConnectionChanged(null)
    }

    override fun close() {
        running = false
        runCatching { server.close() }
        val active = synchronized(activeLock) {
            val current = activeSocket
            activeSocket = null
            current
        }
        active?.let { runCatching { it.close() } }
        runCatching { acceptThread?.join(500) }
        onConnectionChanged(null)
    }
}
