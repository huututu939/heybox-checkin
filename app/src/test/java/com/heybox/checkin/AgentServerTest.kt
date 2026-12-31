package com.heybox.checkin

import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.recipe.CredentialSpec
import com.heybox.checkin.data.AgentAccountSummary
import com.heybox.checkin.data.AgentApi
import com.heybox.checkin.data.AgentAuditLog
import com.heybox.checkin.data.AgentProtocol
import com.heybox.checkin.data.AgentRecipeSummary
import com.heybox.checkin.data.AgentRepository
import com.heybox.checkin.data.AgentServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList

class AgentServerTest {

    private class EmptyRepo : AgentRepository {
        override fun drafts(): List<AgentRecipeSummary> = emptyList()
        override fun enabled(): List<AgentRecipeSummary> = emptyList()
        override fun draft(id: String): AgentRecipeSummary? = null
        override fun enabledById(id: String): AgentRecipeSummary? = null
        override fun putDraft(yaml: String): AgentRecipeSummary = throw UnsupportedOperationException()
        override fun deleteDraft(id: String): Boolean = false
        override fun credentials(recipeId: String, origin: String): Map<String, String> = emptyMap()
        override fun setCredentials(recipeId: String, origin: String, values: Map<String, String>) {}
        override fun allowHttpDomains(): Set<String> = emptySet()
        override fun accounts(): List<AgentAccountSummary> = emptyList()
    }

    private class NoopTransport : Transport {
        override fun execute(request: PreparedRequest): String = TransportResponse("{}").body
        override fun executeWithHeaders(request: PreparedRequest): TransportResponse = TransportResponse("{}")
    }

    private val token = AgentProtocol.generateToken()
    private var clock = 0L
    private lateinit var server: AgentServer
    private val events = CopyOnWriteArrayList<String?>()

    @Before
    fun setup() {
        AgentAuditLog.clear()
        val api = AgentApi(EmptyRepo(), "2.14.0", transport = NoopTransport(), now = { clock })
        server = AgentServer(
            api = api,
            token = token,
            bindAddress = InetAddress.getByName("127.0.0.1"),
            onConnectionChanged = { events += it },
        )
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun connect(): Socket = Socket("127.0.0.1", server.port).apply {
        soTimeout = 3_000
    }

    private fun auth(socket: Socket): Pair<java.io.InputStream, java.io.OutputStream> {
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        assertEquals(AgentProtocol.PROTOCOL, AgentProtocol.readLine(input, 128))
        val nonceLine = AgentProtocol.readLine(input, 128)!!
        assertTrue(nonceLine.startsWith("NONCE "))
        val nonce = nonceLine.removePrefix("NONCE ")
        output.write("AUTH ${AgentProtocol.authFor(token, nonce)}\n".toByteArray(Charsets.US_ASCII))
        output.flush()
        assertEquals("OK", AgentProtocol.readLine(input, 128))
        return input to output
    }

    private fun findLine(input: java.io.InputStream): String? =
        AgentProtocol.readLine(input, 128)

    private fun request(output: java.io.OutputStream, input: java.io.InputStream, json: String): JSONObject {
        AgentProtocol.writeFrame(output, "REQ", json)
        val frame = AgentProtocol.readFrame(input)
        assertNotNull(frame)
        assertEquals("RES", frame!!.kind)
        return JSONObject(frame.payload)
    }

    @Test
    fun `配对串包含本机地址与端口`() {
        val parsed = AgentProtocol.parsePairing(server.pairingUri)
        assertNotNull("pairingUri=${server.pairingUri}", parsed)
        assertEquals("127.0.0.1", parsed!!.host)
        assertEquals(server.port, parsed.port)
        assertEquals(token, parsed.token)
    }

    @Test
    fun `错误 token 被拒绝并关闭连接`() {
        connect().use { socket ->
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            assertEquals(AgentProtocol.PROTOCOL, AgentProtocol.readLine(input, 128))
            val nonceLine = AgentProtocol.readLine(input, 128)!!
            val nonce = nonceLine.removePrefix("NONCE ")
            output.write("AUTH ${"0".repeat(64)}\n".toByteArray(Charsets.US_ASCII))
            output.flush()
            assertEquals("DENIED", AgentProtocol.readLine(input, 128))
            // 连接被关闭
            assertEquals(-1, input.read())
        }
        assertTrue(events.isEmpty())
    }

    @Test
    fun `握手成功后能调用 PING 与错误方法`() {
        connect().use { socket ->
            val (input, output) = auth(socket)
            val ping = request(output, input, """{"id":"r1","method":"PING","params":{}}""")
            assertEquals("r1", ping.getString("id"))
            assertTrue(ping.getBoolean("ok"))
            assertEquals("heybox-checkin", ping.getJSONObject("result").getString("app"))

            val unknown = request(output, input, """{"id":"r2","method":"NOPE","params":{}}""")
            assertEquals("r2", unknown.getString("id"))
            assertEquals(false, unknown.getBoolean("ok"))
            assertEquals("METHOD_NOT_FOUND", unknown.getJSONObject("error").getString("code"))

            val badJson = request(output, input, "not json")
            assertEquals(true, badJson.has("error"))

            // 缺少 params 当空对象处理
            val noParams = request(output, input, """{"id":"r3","method":"PING"}""")
            assertTrue(noParams.getBoolean("ok"))
        }
        assertTrue(events.any { it == "127.0.0.1" })
    }

    @Test
    fun `新连接认证成功后替换旧连接`() {
        val first = connect()
        auth(first)
        val second = connect()
        auth(second)
        try {
            // 旧连接应被服务端关闭
            first.soTimeout = 2_000
            val firstClosed = try {
                first.getInputStream().read() == -1
            } catch (e: Exception) {
                true
            }
            assertTrue("旧连接应被关闭", firstClosed)

            // 新连接仍正常
            val input = second.getInputStream()
            val output = second.getOutputStream()
            val ping = request(output, input, """{"id":"x","method":"PING","params":{}}""")
            assertTrue(ping.getBoolean("ok"))
        } finally {
            runCatching { first.close() }
            runCatching { second.close() }
        }
    }

    @Test
    fun `每连接最多 200 次请求`() {
        connect().use { socket ->
            val (input, output) = auth(socket)
            for (index in 1..AgentProtocol.REQUESTS_PER_CONNECTION) {
                // 每 2 秒一次，避免先撞上 60 次/分钟的总配额，只测每连接上限
                clock += 2_000
                val response = request(output, input, """{"id":"$index","method":"PING","params":{}}""")
                assertTrue(response.getBoolean("ok"))
            }
            val exceeded = request(output, input, """{"id":"last","method":"PING","params":{}}""")
            assertEquals(false, exceeded.getBoolean("ok"))
            assertEquals("QUOTA_EXCEEDED", exceeded.getJSONObject("error").getString("code"))
            try {
                val frame = AgentProtocol.readFrame(input)
                assertEquals(null, frame)
            } catch (e: SocketTimeoutException) {
                // 服务端随后关闭连接；允许在读到 EOF 前等待
            }
        }
    }
}
