package com.heybox.checkin

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.HttpTransport
import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.ResponseTooLargeException
import com.heybox.checkin.core.decodeResponseBody
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 森空岛会回 gzip；HttpTransport 必须解成 JSON 文本再交给协议层。 */
class TransportBodyTest {

    private fun gzip(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return out.toByteArray()
    }

    @Test
    fun `gzip 响应会先解压`() {
        val body = """{"code":0,"data":{"records":[]}}"""
        assertEquals(body, decodeResponseBody(gzip(body)))
    }

    @Test
    fun `普通文本原样返回`() {
        assertEquals("plain", decodeResponseBody("plain".toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun `坏掉的 gzip 退化为原文`() {
        val broken = byteArrayOf(0x1f, 0x8b.toByte(), 0x00, 0x01)
        assertEquals(broken.toString(Charsets.UTF_8), decodeResponseBody(broken))
    }

    @Test
    fun `响应体超过上限会在读取过程中中断`() {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val worker = Thread {
            server.accept().use { socket ->
                val input = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                while (true) {
                    val line = input.readLine() ?: break
                    if (line.isEmpty()) break
                }
                val out = socket.getOutputStream()
                out.write(
                    "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nConnection: close\r\n\r\n"
                        .toByteArray(Charsets.US_ASCII),
                )
                out.write(ByteArray(4096) { 'a'.code.toByte() })
                out.flush()
                // 不关连接：如果客户端把整个 body 读完才检查上限，就会卡在这里直到超时
                Thread.sleep(4_000)
            }
        }
        worker.isDaemon = true
        worker.start()
        try {
            val url = "http://127.0.0.1:${server.localPort}/big"
            val started = System.nanoTime()
            try {
                HttpTransport.executeWithHeaders(
                    PreparedRequest(
                        url = url,
                        headers = emptyMap(),
                        maxResponseBytes = 1024,
                        readTimeoutMs = 8_000,
                    ),
                )
                error("应该抛出响应过大异常")
            } catch (e: ResponseTooLargeException) {
                assertEquals(1024, e.maxBytes)
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("应该在读流时中断而不是等 server 关连接：${elapsedMs}ms", elapsedMs < 2_000)
        } finally {
            server.close()
        }
    }

    @Test
    fun `gzip 解压后超过上限也会中断`() {
        val body = "x".repeat(4096)
        try {
            decodeResponseBody(gzip(body), maxBytes = 1024)
            error("应该抛出响应过大异常")
        } catch (e: ResponseTooLargeException) {
            assertEquals(1024, e.maxBytes)
        }
    }

    @Test
    fun `非 2xx 响应保留完整正文给脚本宿主`() {
        val long = """{"code":429,"message":"${"限".repeat(150)}","tail":"END"}"""
        val bytes = long.toByteArray(Charsets.UTF_8)
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val worker = Thread {
            server.accept().use { socket ->
                val input = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                while (true) {
                    val line = input.readLine() ?: break
                    if (line.isEmpty()) break
                }
                val out = socket.getOutputStream()
                out.write(
                    ("HTTP/1.1 429 Too Many Requests\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${bytes.size}\r\n" +
                        "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
                )
                out.write(bytes)
                out.flush()
            }
        }
        worker.isDaemon = true
        worker.start()
        try {
            val url = "http://127.0.0.1:${server.localPort}/limited"
            val error = try {
                HttpTransport.executeWithHeaders(PreparedRequest(url = url, headers = emptyMap()))
                error("应该抛出 HTTP 异常")
            } catch (e: HeyboxHttpException) {
                e
            }
            assertEquals(429, error.status)
            assertEquals(long.take(200), error.body)
            assertEquals(long, error.rawBody)
        } finally {
            server.close()
        }
    }
}