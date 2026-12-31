package com.heybox.checkin

import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.recipe.CredentialSpec
import com.heybox.checkin.core.recipe.RecipeValidationException
import com.heybox.checkin.core.recipe.RecipeYaml
import com.heybox.checkin.data.AgentAccountSummary
import com.heybox.checkin.data.AgentApi
import com.heybox.checkin.data.AgentAuditLog
import com.heybox.checkin.data.AgentOutcome
import com.heybox.checkin.data.AgentRecipeSummary
import com.heybox.checkin.data.AgentRepository
import com.heybox.checkin.core.recipe.ProbeHttpResponse
import com.heybox.checkin.data.AgentProtocol
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress

class AgentApiTest {

    private class FakeRepo : AgentRepository {
        val drafts = LinkedHashMap<String, AgentRecipeSummary>()
        val enabled = LinkedHashMap<String, AgentRecipeSummary>()
        val credentials = mutableMapOf<String, MutableMap<String, String>>()
        val accounts = mutableListOf<AgentAccountSummary>()
        var allowHttp: Set<String> = emptySet()
        var savedCredentialCalls = 0

        private fun summary(id: String, yaml: String, enabled: Boolean, slot: Int? = null, pending: Boolean = false): AgentRecipeSummary {
            val recipe = runCatching { RecipeYaml.parse(yaml) }.getOrNull()
            val spec = recipe?.credential ?: CredentialSpec()
            val origin = recipe?.origin
            val stored = if (origin != null) credentials["$id@$origin"].orEmpty() else emptyMap()
            return AgentRecipeSummary(
                id = id,
                name = recipe?.name ?: id,
                baseUrl = recipe?.baseUrl ?: "",
                yaml = yaml,
                enabled = enabled,
                pendingUpdate = pending,
                credentialKeys = spec,
                hasCredentials = spec.allKeys.isEmpty() || spec.allKeys.all { !stored[it].isNullOrBlank() },
                slot = slot,
            )
        }

        fun seedDraft(yaml: String, pending: Boolean = false): AgentRecipeSummary {
            val id = RecipeYaml.parse(yaml).id
            val s = summary(id, yaml, enabled = false, pending = pending)
            drafts[id] = s
            return s
        }

        fun seedEnabled(yaml: String, slot: Int): AgentRecipeSummary {
            val id = RecipeYaml.parse(yaml).id
            val s = summary(id, yaml, enabled = true, slot = slot)
            enabled[id] = s
            accounts += AgentAccountSummary(slot, id, s.name, s.baseUrl, s.hasCredentials, false, "积分 +10", 1781517600000L)
            return s
        }

        override fun drafts(): List<AgentRecipeSummary> = drafts.values.toList()
        override fun enabled(): List<AgentRecipeSummary> = enabled.values.toList()
        override fun draft(id: String): AgentRecipeSummary? = drafts[id]
        override fun enabledById(id: String): AgentRecipeSummary? = enabled[id]

        override fun putDraft(yaml: String): AgentRecipeSummary {
            val id = RecipeYaml.parse(yaml).id
            val existing = drafts[id]
            val pending = enabled.containsKey(id) || (existing?.pendingUpdate ?: false)
            val s = summary(id, yaml, enabled = false, pending = pending)
            drafts[id] = s
            return s
        }

        override fun deleteDraft(id: String): Boolean = drafts.remove(id) != null

        override fun credentials(recipeId: String, origin: String): Map<String, String> =
            credentials["$recipeId@$origin"].orEmpty()

        override fun setCredentials(recipeId: String, origin: String, values: Map<String, String>) {
            savedCredentialCalls++
            credentials["$recipeId@$origin"] = values.toMutableMap()
        }

        override fun allowHttpDomains(): Set<String> = allowHttp
        override fun accounts(): List<AgentAccountSummary> = accounts
    }

    private class FakeTransport(
        private val handler: (PreparedRequest) -> TransportResponse,
    ) : Transport {
        val requests = mutableListOf<PreparedRequest>()
        override fun execute(request: PreparedRequest): String = executeWithHeaders(request).body
        override fun executeWithHeaders(request: PreparedRequest): TransportResponse {
            requests += request
            return handler(request)
        }
    }

    private class FakeProbeHttp(
        private val handler: (String, String) -> ProbeHttpResponse,
    ) : com.heybox.checkin.core.recipe.ProbeHttp {
        val calls = mutableListOf<String>()
        override fun send(
            method: String,
            url: String,
            headers: Map<String, String>,
            body: String?,
            connectTimeoutMs: Int,
            readTimeoutMs: Int,
        ): ProbeHttpResponse {
            calls += url
            return handler(method, url)
        }
    }

    private val t0Yaml = """
        schema: heybox-recipe/1
        id: example-site.daily
        name: 示例站签到
        baseUrl: https://example.com
        credential:
          cookies: [session]
          secrets: [sign_key]
        steps:
          - name: status
            method: GET
            path: /api/user/sign/status
            expect: { http: 200, json: { code: 0 } }
            save:
              signed: "$.data.signed"
          - name: sign
            if: "vars.signed != true"
            method: POST
            path: /api/user/sign
            headers:
              X-Sign: "{{ md5(cred.sign_key + env.now_ms) }}"
            body:
              type: json
              content:
                date: "{{ env.today }}"
            expect: { http: 200, json: { code: 0 } }
            save:
              gained: "$.data.points"
            save_credential:
              sign_key: "$.data.next_key"
        success:
          all: ["vars.gained != null"]
        rewards:
          - key: points
            label: 积分
            unit: 分
            from: vars.gained
        failures:
          - when: "$.code == 10001"
            kind: other
            message: 今天已经签过了
            as: already
        summary: "积分 +{{ vars.gained }}"
        balance:
          from: "$.data.balance"
    """.trimIndent()

    private lateinit var repo: FakeRepo
    private fun org.json.JSONArray.listStrings(): List<String> =
        (0 until length()).map { getString(it) }

    private val public = InetAddress.getByName("93.184.216.34")

    @Before
    fun setup() {
        repo = FakeRepo()
        AgentAuditLog.clear()
    }

    private fun okTransport(): FakeTransport = FakeTransport { request ->
        when {
            request.url.endsWith("/api/user/sign/status") ->
                TransportResponse("""{"code":0,"data":{"signed":false}}""")
            else -> TransportResponse("""{"code":0,"data":{"points":10,"balance":99,"next_key":"new-secret"}}""")
        }
    }

    private fun api(
        transport: Transport = okTransport(),
        probeHttp: com.heybox.checkin.core.recipe.ProbeHttp = FakeProbeHttp { _, _ ->
            ProbeHttpResponse(200, mapOf("content-type" to listOf("application/json")), "ok", false)
        },
        resolve: (String) -> List<InetAddress> = { listOf(public) },
        now: () -> Long = { 1781517600000L },
    ) = AgentApi(
        repo = repo,
        appVersion = "2.14.0",
        transport = transport,
        probeHttp = probeHttp,
        resolve = resolve,
        now = now,
    )

    private fun ok(outcome: AgentOutcome): JSONObject {
        assertTrue("期望成功，实际：${(outcome as? AgentOutcome.Failed)?.error?.message}", outcome is AgentOutcome.Ok)
        return (outcome as AgentOutcome.Ok).result
    }

    private fun failed(outcome: AgentOutcome): com.heybox.checkin.data.AgentApiException {
        assertTrue("期望失败，实际成功", outcome is AgentOutcome.Failed)
        return (outcome as AgentOutcome.Failed).error
    }

    @Test
    fun `PING 返回协议、方法与限制`() {
        val result = ok(api().handle("PING", JSONObject()))
        assertEquals("heybox-checkin", result.getString("app"))
        assertEquals("2.14.0", result.getString("version"))
        assertEquals("HEYBOX-AGENT/1", result.getString("protocol"))
        val methods = result.getJSONArray("methods")
        assertEquals(9, methods.length())
        assertEquals("PING", methods.getString(0))
        val limits = result.getJSONObject("limits")
        assertEquals(60, limits.getInt("requestsPerMinute"))
        assertEquals(600, limits.getInt("requestsPerWindow"))
        assertEquals(20, limits.getInt("slotsMax"))
    }

    @Test
    fun `未知方法返回 METHOD_NOT_FOUND`() {
        val error = failed(api().handle("ENABLE_RECIPE", JSONObject()))
        assertEquals("METHOD_NOT_FOUND", error.code)
    }

    @Test
    fun `PUT_RECIPE 校验失败带字段路径，成功后再提交是更新`() {
        val a = api()
        val bad = failed(a.handle("PUT_RECIPE", JSONObject().put("yaml", t0Yaml.replace("schema: heybox-recipe/1", "schema: nope"))))
        assertEquals("VALIDATION_FAILED", bad.code)
        assertEquals("schema", bad.details?.optString("field"))

        val first = ok(a.handle("PUT_RECIPE", JSONObject().put("yaml", t0Yaml)))
        assertEquals("example-site.daily", first.getString("id"))
        assertEquals("draft_created", first.getString("status"))

        val second = ok(a.handle("PUT_RECIPE", JSONObject().put("yaml", t0Yaml)))
        assertEquals("draft_updated", second.getString("status"))

        val missingYaml = failed(a.handle("PUT_RECIPE", JSONObject()))
        assertEquals("BAD_REQUEST", missingYaml.code)
    }

    @Test
    fun `LIST_RECIPES 与 GET_RECIPE 不回显凭据值`() {
        repo.seedDraft(t0Yaml)
        repo.seedEnabled(t0Yaml, slot = 2)
        repo.credentials["example-site.daily@https://example.com:443"] = mutableMapOf("session" to "secret-session-val")
        val a = api()
        val listed = ok(a.handle("LIST_RECIPES", JSONObject()))
        assertFalse(listed.toString().contains("secret-session-val"))
        assertEquals(1, listed.getJSONArray("drafts").length())
        assertEquals(1, listed.getJSONArray("enabled").length())
        assertEquals(1, listed.getInt("slotsUsed"))
        assertEquals(20, listed.getInt("slotsMax"))
        assertEquals("example-site.daily", listed.getJSONArray("drafts").getJSONObject(0).getString("id"))
        assertEquals(2, listed.getJSONArray("enabled").getJSONObject(0).getInt("slot"))

        val draft = ok(a.handle("GET_RECIPE", JSONObject().put("id", "example-site.daily")))
        assertEquals("draft", draft.getString("status"))
        assertEquals(true, draft.getBoolean("enabled"))
        assertFalse(draft.toString().contains("secret-session-val"))
        assertEquals("session", draft.getJSONObject("credentialKeys").getJSONArray("cookies").getString(0))

        repo.deleteDraft("example-site.daily")
        val enabled = ok(a.handle("GET_RECIPE", JSONObject().put("id", "example-site.daily")))
        assertEquals("enabled", enabled.getString("status"))
        assertEquals(true, enabled.getBoolean("enabled"))

        val nf = failed(a.handle("GET_RECIPE", JSONObject().put("id", "nope")))
        assertEquals("NOT_FOUND", nf.code)
    }

    @Test
    fun `DELETE_RECIPE 只能删草稿`() {
        val a = api()
        repo.seedDraft(t0Yaml)
        val deleted = ok(a.handle("DELETE_RECIPE", JSONObject().put("id", "example-site.daily")))
        assertTrue(deleted.getBoolean("deleted"))
        assertTrue(repo.drafts.isEmpty())

        val enabledYaml = t0Yaml.replace("example-site.daily", "enabled-site")
        repo.seedEnabled(enabledYaml, slot = 0)
        val error = failed(a.handle("DELETE_RECIPE", JSONObject().put("id", "enabled-site")))
        assertEquals("ENABLED_RECIPE", error.code)
        val nf = failed(a.handle("DELETE_RECIPE", JSONObject().put("id", "missing")))
        assertEquals("NOT_FOUND", nf.code)
    }

    @Test
    fun `SET_CREDENTIAL 只接受声明过的键，值不回显`() {
        val a = api()
        repo.seedDraft(t0Yaml)
        val saved = ok(
            a.handle(
                "SET_CREDENTIAL",
                JSONObject().put("id", "example-site.daily").put(
                    "cookies",
                    JSONObject().put("session", "secret-session-val"),
                ).put(
                    "secrets",
                    JSONObject().put("sign_key", "secret-sign-key-val"),
                ),
            ),
        )
        assertFalse(saved.toString().contains("secret-session-val"))
        assertFalse(saved.toString().contains("secret-sign-key-val"))
        assertEquals(listOf("cookies.session", "secrets.sign_key"), saved.getJSONArray("saved").listStrings())
        assertTrue(repo.credentials["example-site.daily@https://example.com:443"]!!.containsKey("session"))

        val badKey = failed(
            a.handle(
                "SET_CREDENTIAL",
                JSONObject().put("id", "example-site.daily").put("cookies", JSONObject().put("other", "x")),
            ),
        )
        assertEquals("VALIDATION_FAILED", badKey.code)
        assertEquals("credential.cookies.other", badKey.details?.optString("field"))

        val cleared = ok(
            a.handle(
                "SET_CREDENTIAL",
                JSONObject().put("id", "example-site.daily").put("cookies", JSONObject().put("session", "")),
            ),
        )
        assertEquals(listOf("cookies.session"), cleared.getJSONArray("cleared").listStrings())
        assertFalse(repo.credentials["example-site.daily@https://example.com:443"]!!.containsKey("session"))
        assertTrue(repo.credentials["example-site.daily@https://example.com:443"]!!.containsKey("sign_key"))
    }

    @Test
    fun `TEST_RECIPE 干跑成功并且不写回凭据`() {
        repo.seedDraft(t0Yaml)
        repo.credentials["example-site.daily@https://example.com:443"] =
            mutableMapOf("session" to "s1", "sign_key" to "k")
        val callsBefore = repo.savedCredentialCalls
        val transport = okTransport()
        val result = ok(api(transport).handle("TEST_RECIPE", JSONObject().put("id", "example-site.daily")))
        assertTrue(result.getBoolean("success"))
        assertEquals("积分 +10", result.getString("summary"))
        assertEquals(10L, result.getJSONObject("rewards").getLong("points"))
        assertEquals(99L, result.getLong("balance"))
        assertEquals(2, result.getJSONArray("steps").length())
        assertEquals("status", result.getJSONArray("steps").getJSONObject(0).getString("name"))
        assertTrue(result.isNull("error"))

        // save_credential 的结果在试跑里被忽略：没有调用 setCredentials
        assertEquals(callsBefore, repo.savedCredentialCalls)
        assertFalse(result.toString().contains("new-secret"))
        assertFalse(result.toString().contains("s1"))
    }

    @Test
    fun `TEST_RECIPE 缺少凭据时给出失败结果`() {
        repo.seedDraft(t0Yaml)
        val result = ok(api().handle("TEST_RECIPE", JSONObject().put("id", "example-site.daily")))
        assertFalse(result.getBoolean("success"))
        val error = result.getJSONObject("error")
        assertTrue(error.getString("message").contains("缺少凭据"))
    }

    @Test
    fun `PROBE 走守卫与禁用头检查`() {
        val fake = FakeProbeHttp { _, _ -> ProbeHttpResponse(200, mapOf("Content-Type" to listOf("text/plain")), "hello", false) }
        val a = api(probeHttp = fake)
        val result = ok(
            a.handle("PROBE", JSONObject().put("method", "GET").put("url", "https://example.com/api")),
        )
        assertEquals(200, result.getInt("status"))
        assertEquals("hello", result.getString("body"))
        assertEquals("https://example.com/api", result.getString("url"))

        val banned = failed(
            a.handle(
                "PROBE",
                JSONObject().put("url", "https://example.com/").put("headers", JSONObject().put("Cookie", "a=b")),
            ),
        )
        assertEquals("BAD_REQUEST", banned.code)

        val privateApi = api(resolve = { listOf(InetAddress.getByName("10.0.0.5")) })
        val blocked = failed(
            privateApi.handle("PROBE", JSONObject().put("url", "https://example.com/")),
        )
        assertEquals("NETWORK_BLOCKED", blocked.code)
    }

    @Test
    fun `PROBE 单窗口最多 20 个域名`() {
        val fake = FakeProbeHttp { _, _ -> ProbeHttpResponse(200, emptyMap(), "ok", false) }
        val a = api(probeHttp = fake)
        repeat(20) { index ->
            ok(a.handle("PROBE", JSONObject().put("url", "https://h$index.example.com/")))
        }
        val exceeded = failed(a.handle("PROBE", JSONObject().put("url", "https://h20.example.com/")))
        assertEquals("QUOTA_EXCEEDED", exceeded.code)
    }

    @Test
    fun `LIST_CUSTOM_ACCOUNTS 只回摘要`() {
        repo.seedEnabled(t0Yaml, slot = 3)
        val result = ok(api().handle("LIST_CUSTOM_ACCOUNTS", JSONObject()))
        val accounts = result.getJSONArray("accounts")
        assertEquals(1, accounts.length())
        val item = accounts.getJSONObject(0)
        assertEquals(3, item.getInt("slot"))
        assertEquals("example-site.daily", item.getString("recipeId"))
        assertEquals("积分 +10", item.getString("lastResult"))
        assertFalse(result.toString().contains("secret-session"))
    }

    @Test
    fun `每分钟配额限制请求次数`() {
        var clock = 1_000L
        val a = api(now = { clock })
        repeat(60) { ok(a.handle("PING", JSONObject())) }
        val err = failed(a.handle("PING", JSONObject()))
        assertEquals("QUOTA_EXCEEDED", err.code)
        clock += 60_000
        ok(a.handle("PING", JSONObject()))
    }

    @Test
    fun `审计日志只记方法与结果`() {
        val a = api()
        repo.seedDraft(t0Yaml)
        a.handle("PUT_RECIPE", JSONObject().put("yaml", t0Yaml))
        a.handle("GET_RECIPE", JSONObject().put("id", "example-site.daily"))
        val entries = AgentAuditLog.recent()
        assertEquals(2, entries.size)
        assertEquals("PUT_RECIPE", entries[0].method)
        assertEquals("example-site.daily", entries[0].target)
        assertTrue(entries[0].ok)
        assertEquals("GET_RECIPE", entries[1].method)
        assertEquals("example-site.daily", entries[1].target)
    }
}
