package com.heybox.checkin

import com.heybox.checkin.data.AgentApiException
import com.heybox.checkin.data.AgentProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class AgentProtocolTest {

    @Test
    fun `token 与 nonce 格式`() {
        val token = AgentProtocol.generateToken()
        assertTrue(Regex("^[0-9a-f]{32}$").matches(token))
        val nonce = AgentProtocol.generateNonce()
        assertTrue(Regex("^[0-9a-f]{64}$").matches(nonce))
        assertTrue(AgentProtocol.generateToken() != token)
        assertTrue(AgentProtocol.generateNonce() != nonce)
    }

    @Test
    fun `HMAC 挑战校验`() {
        // RFC 4231 Test Case 2 的 key/message 结构，这里只校验算法一致性
        val token = "a7f3b91c2e5d4890a1c6f2b7e3d8c9a1"
        val nonce = "a".repeat(64)
        val auth = AgentProtocol.authFor(token, nonce)
        assertEquals(64, auth.length)
        assertTrue(AgentProtocol.verifyAuth(token, nonce, auth))
        assertTrue(AgentProtocol.verifyAuth(token, nonce, auth.uppercase()))
        assertFalse(AgentProtocol.verifyAuth(token, nonce, "0".repeat(64)))
        assertFalse(AgentProtocol.verifyAuth(token, "b".repeat(64), auth))
        assertFalse(AgentProtocol.verifyAuth("other".padEnd(32, '0').take(32), nonce, auth))
    }

    @Test
    fun `配对串生成与解析`() {
        val token = "a7f3b91c2e5d4890a1c6f2b7e3d8c9a1"
        val raw = AgentProtocol.buildPairing("192.168.1.23", 54321, token)
        assertEquals("heybox-agent://192.168.1.23:54321?t=$token", raw)
        val parsed = AgentProtocol.parsePairing(raw)
        assertNotNull(parsed)
        assertEquals("192.168.1.23", parsed!!.host)
        assertEquals(54321, parsed.port)
        assertEquals(token, parsed.token)

        assertNull(AgentProtocol.parsePairing("http://192.168.1.23:54321?t=$token"))
        assertNull(AgentProtocol.parsePairing("heybox-agent://192.168.1.23:0?t=$token"))
        assertNull(AgentProtocol.parsePairing("heybox-agent://192.168.1.23:54321?t=bad"))
        assertNull(AgentProtocol.parsePairing("heybox-agent://192.168.1.23:54321"))
        assertNull(AgentProtocol.parsePairing(null))
    }

    @Test
    fun `长度前缀帧往返`() {
        val out = ByteArrayOutputStream()
        AgentProtocol.writeFrame(out, "REQ", """{"id":"r1","method":"PING"}""")
        val input = ByteArrayInputStream(out.toByteArray())
        val frame = AgentProtocol.readFrame(input)
        assertEquals("REQ", frame!!.kind)
        assertEquals("""{"id":"r1","method":"PING"}""", frame.payload)
        assertNull(AgentProtocol.readFrame(input))
    }

    @Test
    fun `帧上限与畸形帧`() {
        val tooBig = ByteArrayOutputStream()
        tooBig.write("REQ ${AgentProtocol.MAX_FRAME_BYTES + 1}\n".toByteArray())
        try {
            AgentProtocol.readFrame(ByteArrayInputStream(tooBig.toByteArray()))
            throw AssertionError("应该拒绝超大帧")
        } catch (e: AgentProtocol.FrameException) {
            // ok
        }
        val badHeader = ByteArrayInputStream("XX abc\n".toByteArray())
        try {
            AgentProtocol.readFrame(badHeader)
            throw AssertionError("应该拒绝畸形帧")
        } catch (e: AgentProtocol.FrameException) {
            // ok
        }
    }

    @Test
    fun `窗口配额每分钟与总量上限`() {
        var clock = 0L
        val quota = AgentProtocol.WindowQuota { clock }
        repeat(60) { quota.consume() }
        assertEquals(60, quota.snapshot().perMinuteUsed)
        try {
            quota.consume()
            throw AssertionError("第 61 次应触发每分钟配额")
        } catch (e: AgentApiException) {
            assertEquals("QUOTA_EXCEEDED", e.code)
        }
        // 过 60 秒后每分钟窗口清空，但总量仍记录
        clock += 60_000
        quota.consume()
        assertEquals(61, quota.windowUsed())
        assertEquals(1, quota.snapshot().perMinuteUsed)
    }

    @Test
    fun `窗口总量上限`() {
        var clock = 0L
        val quota = AgentProtocol.WindowQuota { clock }
        repeat(10) {
            repeat(60) { quota.consume() }
            clock += 60_000
        }
        assertEquals(600, quota.windowUsed())
        try {
            quota.consume()
            throw AssertionError("第 601 次应触发窗口配额")
        } catch (e: AgentApiException) {
            assertEquals("QUOTA_EXCEEDED", e.code)
        }
    }
}
