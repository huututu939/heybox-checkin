package com.heybox.checkin

import com.heybox.checkin.data.MigrationTransfer
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MigrationTransferTest {

    private fun loopbackServer(): ServerSocket =
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))

    @Test
    fun `直传一次成功`() {
        val payload = ByteArray(4096) { (it % 251).toByte() }
        val host = MigrationTransfer.Host(payload, "token-1234567890", timeoutMs = 5_000, server = loopbackServer())
        val pool = Executors.newSingleThreadExecutor()
        try {
            val result = pool.submit<MigrationTransfer.HostResult> { host.await() }
            val received = MigrationTransfer.receive(
                host = "127.0.0.1",
                port = host.port,
                token = "token-1234567890",
                connectTimeoutMs = 2_000,
                readTimeoutMs = 2_000,
            )
            assertArrayEquals(payload, received)
            assertEquals(MigrationTransfer.HostResult.Delivered, result.get(5, TimeUnit.SECONDS))
        } finally {
            host.close()
            pool.shutdownNow()
        }
    }

    @Test
    fun `错误 token 被拒后仍可用正确 token 接收`() {
        val payload = "迁移包内容".toByteArray()
        val host = MigrationTransfer.Host(payload, "good-token-12345", timeoutMs = 5_000, server = loopbackServer())
        val pool = Executors.newSingleThreadExecutor()
        try {
            val result = pool.submit<MigrationTransfer.HostResult> { host.await() }
            val denied = runCatching {
                MigrationTransfer.receive("127.0.0.1", host.port, "bad-token-123456", 2_000, 2_000)
            }.exceptionOrNull()
            assertTrue(denied is MigrationTransfer.TransferException)
            assertEquals("迁移码不对或已失效", denied?.message)

            val received = MigrationTransfer.receive("127.0.0.1", host.port, "good-token-12345", 2_000, 2_000)
            assertArrayEquals(payload, received)
            assertEquals(MigrationTransfer.HostResult.Delivered, result.get(5, TimeUnit.SECONDS))
        } finally {
            host.close()
            pool.shutdownNow()
        }
    }

    @Test
    fun `成功一次后服务立即关闭`() {
        val host = MigrationTransfer.Host("data".toByteArray(), "token-1234567890", timeoutMs = 5_000, server = loopbackServer())
        val pool = Executors.newSingleThreadExecutor()
        try {
            val result = pool.submit<MigrationTransfer.HostResult> { host.await() }
            MigrationTransfer.receive("127.0.0.1", host.port, "token-1234567890", 2_000, 2_000)
            assertEquals(MigrationTransfer.HostResult.Delivered, result.get(5, TimeUnit.SECONDS))

            val second = runCatching {
                MigrationTransfer.receive("127.0.0.1", host.port, "token-1234567890", 500, 500)
            }.exceptionOrNull()
            assertTrue(second is MigrationTransfer.TransferException)
        } finally {
            host.close()
            pool.shutdownNow()
        }
    }

    @Test
    fun `超时返回过期`() {
        val host = MigrationTransfer.Host("data".toByteArray(), "token-1234567890", timeoutMs = 150, server = loopbackServer())
        assertEquals(MigrationTransfer.HostResult.Expired, host.await())
    }

    @Test
    fun `取消监听返回已取消`() {
        val host = MigrationTransfer.Host("data".toByteArray(), "token-1234567890", timeoutMs = 5_000, server = loopbackServer())
        val pool = Executors.newSingleThreadExecutor()
        try {
            val result = pool.submit<MigrationTransfer.HostResult> { host.await() }
            Thread.sleep(120)
            host.close()
            assertEquals(MigrationTransfer.HostResult.Cancelled, result.get(3, TimeUnit.SECONDS))
        } finally {
            host.close()
            pool.shutdownNow()
        }
    }

    @Test
    fun `连续五次错误 token 后停止监听`() {
        val host = MigrationTransfer.Host("data".toByteArray(), "good-token-12345", timeoutMs = 5_000, server = loopbackServer())
        val pool = Executors.newSingleThreadExecutor()
        try {
            val result = pool.submit<MigrationTransfer.HostResult> { host.await() }
            repeat(MigrationTransfer.MAX_ATTEMPTS) {
                runCatching {
                    MigrationTransfer.receive("127.0.0.1", host.port, "bad-token-123456", 1_000, 1_000)
                }
            }
            val outcome = result.get(5, TimeUnit.SECONDS)
            assertTrue(outcome is MigrationTransfer.HostResult.Failed)
        } finally {
            host.close()
            pool.shutdownNow()
        }
    }

    @Test
    fun `新机拒绝异常大的包`() {
        val server = loopbackServer()
        val thread = Thread {
            runCatching {
                server.accept().use { socket ->
                    val input = socket.getInputStream()
                    var last = 0
                    while (true) {
                        val value = input.read()
                        if (value < 0 || value == '\n'.code) break
                        last++
                    }
                    socket.getOutputStream().write("OK 999999999\n".toByteArray(Charsets.UTF_8))
                    socket.getOutputStream().flush()
                }
            }
            runCatching { server.close() }
        }
        thread.start()
        try {
            val error = runCatching {
                MigrationTransfer.receive("127.0.0.1", server.localPort, "token-1234567890", 2_000, 2_000)
            }.exceptionOrNull()
            assertTrue(error is MigrationTransfer.TransferException)
            assertEquals("迁移包大小异常", error?.message)
        } finally {
            thread.join(2_000)
            runCatching { server.close() }
        }
    }
}
