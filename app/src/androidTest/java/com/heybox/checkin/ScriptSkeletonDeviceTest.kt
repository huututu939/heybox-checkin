package com.heybox.checkin

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.platform.Platforms
import com.heybox.checkin.core.script.ScriptRunner
import com.heybox.checkin.core.script.ScriptYaml
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AgentApi
import com.heybox.checkin.data.AgentOutcome
import com.heybox.checkin.data.AndroidAgentRepository
import com.heybox.checkin.data.BackupRestore
import com.heybox.checkin.data.HistoryBackup
import com.heybox.checkin.data.MigrationImport
import com.heybox.checkin.data.MigrationPackage
import com.heybox.checkin.data.MigrationPlanner
import com.heybox.checkin.data.MigrationSnapshot
import com.heybox.checkin.data.localMigrationAccounts
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.CustomKind
import com.heybox.checkin.data.CustomStore
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.data.PlatformStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** 接入骨架的设备验证：脚本执行契约、CUSTOM 存储与 Platforms 分流。 */
@RunWith(AndroidJUnit4::class)
class ScriptSkeletonDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private val scriptYaml = """
        schema: heybox-script/1
        id: skel-test-script
        name: 骨架测试脚本
        version: 1
        domains: [api.example.com]
        credential:
          cookies: [session]
          secrets: [token]
        timeout_ms: 2000
        script: |
          const t = host.credentials.token || "";
          return {
            summary: "脚本完成 " + t.length,
            tasks: { checkin: "finish", share: "waiting" },
            rewards: { exp: 5, coin: 10 },
            balance: 99
          };
    """.trimIndent()

    @Test
    fun 脚本同步结果映射到PlatformRunResult() {
        val script = ScriptYaml.parse(scriptYaml)
        val result = runBlocking { ScriptRunner.runDaily(context, script, mapOf("session" to "s", "token" to "abcd")) }
        assertTrue(result.success)
        assertEquals("脚本完成 4", result.summary)
        assertEquals(mapOf("checkin" to "finish", "share" to "waiting"), result.tasks)
        assertEquals(mapOf("exp" to 5L, "coin" to 10L), result.rewards)
        assertEquals(99L, result.balance)
    }

    @Test
    fun 缺少凭据与脚本报错都归类失败() {
        val script = ScriptYaml.parse(scriptYaml)
        val missing = runBlocking { ScriptRunner.runDaily(context, script, mapOf("session" to "s")) }
        assertFalse(missing.success)
        assertTrue(missing.summary.contains("缺少凭据"))
        assertTrue(missing.summary.contains("token"))

        val boom = ScriptYaml.parse(scriptYaml.replace("skel-test-script", "skel-boom"))
            .copy(script = "throw new Error('boom');")
        val failed = runBlocking { ScriptRunner.runDaily(context, boom, mapOf("session" to "s", "token" to "t")) }
        assertFalse(failed.success)
        assertTrue(failed.summary.contains("脚本错误"))
        assertTrue(failed.summary.contains("boom"))
    }

    @Test
    fun 脚本死循环按元信息超时() {
        val script = ScriptYaml.parse(scriptYaml.replace("skel-test-script", "skel-timeout"))
            .copy(script = "while (true) {}", timeoutMs = 1000)
        val started = System.nanoTime()
        val result = runBlocking { ScriptRunner.runDaily(context, script, mapOf("session" to "s", "token" to "t")) }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertFalse(result.success)
        assertEquals("脚本执行超时", result.summary)
        assertEquals(com.heybox.checkin.data.FailureKind.STALLED, result.errorKind)
        assertTrue("超时打断太慢：${elapsedMs}ms", elapsedMs < 3_000)
    }

    @Test
    fun 用户脚本走CustomStore与Platforms分流() {
        val store = CustomStore(context)
        val slot = AccountRegistry.freeSlot(context, Platform.CUSTOM)
        assertNotNull("没有空闲的自定义槽位", slot)
        val script = ScriptYaml.parse(scriptYaml)
        val ref = AccountRef(Platform.CUSTOM, slot!!)
        try {
            val account = store.enableScript(script, scriptYaml, slot, builtin = false)
            assertNotNull("脚本应该能启用", account)
            val stored = store.account(ref)
            assertNotNull(stored)
            assertFalse(stored!!.builtin)
            assertEquals(script.id, stored.recipeId)
            assertEquals(script.baseUrl, stored.baseUrl)
            assertNull("脚本账号不能按配方解析", store.recipeFor(ref))
            assertEquals(script.id, store.scriptFor(ref)?.id)
            assertFalse("凭据未填时不算就绪", store.hasCredentials(ref))

            store.setCredentials(script.id, script.origin, mapOf("session" to "s", "token" to "t"))
            assertTrue("凭据填齐后应该就绪", store.hasCredentials(ref))
            assertEquals(mapOf("session" to "s", "token" to "t"), store.credentials(ref))

            val entries = AccountRegistry.all(context)
            assertTrue(entries.any { it.ref == ref && it.label == script.name && it.hasCredentials })

            val result = runBlocking {
                Platforms.runDaily(
                    context = context,
                    platform = Platform.CUSTOM,
                    cookies = AccountRegistry.cookies(context, ref).orEmpty(),
                    options = PlatformOptions(),
                    ref = ref,
                )
            }
            assertTrue(result.success)
            assertEquals("脚本完成 1", result.summary)
        } finally {
            store.remove(ref)
        }
        assertNull(store.account(ref))
    }

    @Test
    fun 配方与脚本共享命名空间冲突时拒绝() {
        val store = CustomStore(context)
        val slot = AccountRegistry.freeSlot(context, Platform.CUSTOM)
        assertNotNull(slot)
        val script = ScriptYaml.parse(scriptYaml)
        val ref = AccountRef(Platform.CUSTOM, slot!!)
        try {
            assertNotNull(store.enableScript(script, scriptYaml, slot, builtin = false))
            // 同一个 id 再当配方启用：被共享命名空间拦截
            val recipeYaml = """
                schema: heybox-recipe/1
                id: skel-test-script
                name: 同名配方
                baseUrl: https://api.example.com
                steps:
                  - name: checkin
                    method: GET
                    path: /checkin
                success:
                  all: ["1 == 1"]
                summary: 完成
            """.trimIndent()
            val recipe = store.parseRecipe(recipeYaml)
            assertNotNull(recipe)
            assertNull(store.enable(recipe!!, recipeYaml, slot))
        } finally {
            store.remove(ref)
        }
    }
    @Test
    fun Agent支持脚本草稿与凭据但配方接口仍隔离() {
        val store = CustomStore(context)
        val slot = AccountRegistry.freeSlot(context, Platform.CUSTOM)
        assertNotNull(slot)
        val agentYaml = scriptYaml.replace("skel-test-script", "skel-agent-script")
        val script = ScriptYaml.parse(agentYaml)
        val ref = AccountRef(Platform.CUSTOM, slot!!)
        val draftYaml = scriptYaml.replace("skel-test-script", "skel-agent-draft")
        try {
            assertNotNull(store.enableScript(script, agentYaml, slot, builtin = false))
            val repo = AndroidAgentRepository(context)
            // 配方接口只看得到配方
            assertTrue(repo.enabled().none { it.id == script.id })
            // 脚本接口看得到已启用脚本；账号列表里带 kind
            assertEquals(script.id, repo.scriptEnabledById(script.id)?.id)
            assertTrue(repo.accounts().any { it.recipeId == script.id && it.kind == CustomKind.SCRIPT })
            // 脚本凭据可通过 Agent 读写
            repo.setCredentials(script.id, script.origin, mapOf("token" to "agent-token"))
            assertEquals("agent-token", repo.credentials(script.id, script.origin)["token"])

            // Agent 写的脚本草稿进草稿区并按 kind 区分：配方接口看不到，脚本接口可读可删
            val saved = repo.putScriptDraft(draftYaml)
            assertEquals("skel-agent-draft", saved.id)
            assertEquals(CustomKind.SCRIPT, store.drafts().first { it.recipeId == saved.id }.kind)
            assertTrue(repo.drafts().none { it.id == saved.id })
            assertEquals(saved.id, repo.scriptDraft(saved.id)?.id)
            assertTrue(repo.deleteScriptDraft(saved.id))
            assertNull(repo.scriptDraft(saved.id))

            // 配方接口仍拒绝脚本 YAML
            try {
                store.putDraft(draftYaml)
                fail("配方草稿接口应该拒绝脚本 YAML")
            } catch (e: com.heybox.checkin.core.recipe.RecipeValidationException) {
                assertTrue(e.field.isNotEmpty())
            }
        } finally {
            store.remove(ref)
            store.removeDraft("skel-agent-draft")
        }
    }

    @Test
    fun Agent脚本接口能写草稿设凭据试运行并删掉() {
        val store = CustomStore(context)
        val id = "skel-agent-api-${System.currentTimeMillis()}"
        val yaml = scriptYaml.replace("skel-test-script", id)
        val transport = object : Transport {
            override fun execute(request: PreparedRequest): String = executeWithHeaders(request).body
            override fun executeWithHeaders(request: PreparedRequest): TransportResponse =
                TransportResponse("""{"ok":true}""", emptyMap(), 200)
        }
        val api = AgentApi(
            repo = AndroidAgentRepository(context),
            appVersion = "2.14.0",
            transport = transport,
            resolve = { listOf(java.net.InetAddress.getByName("93.184.216.34")) },
            runScript = { script, creds -> runBlocking { ScriptRunner.runDaily(context, script, creds, transport) } },
        )
        try {
            val put = api.handle("PUT_SCRIPT", JSONObject().put("yaml", yaml))
            assertTrue((put as AgentOutcome.Ok).result.getString("id") == id)
            val creds = api.handle(
                "SET_CREDENTIAL",
                JSONObject().put("id", id)
                    .put("cookies", JSONObject().put("session", "s1"))
                    .put("secrets", JSONObject().put("token", "abcd")),
            )
            assertTrue(creds is AgentOutcome.Ok)
            val test = api.handle("TEST_SCRIPT", JSONObject().put("id", id))
            val result = (test as AgentOutcome.Ok).result
            assertTrue(result.getString("summary"), result.getBoolean("success"))
            assertEquals("脚本完成 4", result.getString("summary"))
            assertEquals("finish", result.getJSONObject("tasks").getString("checkin"))
            assertEquals(99L, result.getLong("balance"))
            // 试运行不落成账号；删掉草稿后草稿区干净
            assertNull(store.accounts().firstOrNull { it.recipeId == id })
            val del = api.handle("DELETE_SCRIPT", JSONObject().put("id", id))
            assertTrue((del as AgentOutcome.Ok).result.getBoolean("deleted"))
            assertNull(store.drafts().firstOrNull { it.recipeId == id })
        } finally {
            store.removeDraft(id)
            val script = ScriptYaml.parse(yaml)
            store.setCredentials(id, script.origin, emptyMap())
            store.accounts().filter { it.recipeId == id }.forEach { account ->
                val ref = AccountRef(Platform.CUSTOM, account.slot)
                store.remove(ref)
                PlatformStore(context).remove(ref)
            }
        }
    }

    @Test
    fun 用户脚本历史备份可以恢复账号与脚本结构() {
        val store = CustomStore(context)
        val id = "skel-backup-${System.currentTimeMillis()}"
        val yaml = scriptYaml.replace("skel-test-script", id)
        val record = com.heybox.checkin.data.RunRecord.fromPlatform(
            at = System.currentTimeMillis(),
            platform = Platform.CUSTOM,
            success = true,
            summary = "备份恢复",
        )
        val backupText = HistoryBackup.groupsJson(
            groups = mapOf("custom:$id" to listOf(record)),
            recipes = mapOf("custom:$id" to yaml),
        )
        val plan = BackupRestore.planFromText(context, backupText)
        assertNotNull(plan)
        val match = plan!!.matches.single { it.key == "custom:$id" }
        try {
            BackupRestore.apply(context, plan.copy(matches = listOf(match)), overwrite = true)
            val ref = match.ref
            val account = store.account(ref)
            assertNotNull("应该按备份里的脚本结构建出账号", account)
            assertEquals(CustomKind.SCRIPT, account!!.kind)
            assertEquals(id, account.recipeId)
            assertEquals(id, store.scriptFor(ref)?.id)
            assertTrue(AccountRegistry.history(context, ref).any { it.summary == "备份恢复" })
        } finally {
            runCatching { store.remove(match.ref) }
        }
    }

    @Test
    fun 用户脚本可以随换机迁移带走并还原() {
        val store = CustomStore(context)
        val platformStore = PlatformStore(context)
        val slot = AccountRegistry.freeSlot(context, Platform.CUSTOM)
        assertNotNull(slot)
        val id = "skel-migrate-${System.currentTimeMillis()}"
        val yaml = scriptYaml.replace("skel-test-script", id)
        val script = ScriptYaml.parse(yaml)
        val ref = AccountRef(Platform.CUSTOM, slot!!)
        try {
            assertNotNull(store.enableScript(script, yaml, slot, builtin = false))
            store.setCredentials(script.id, script.origin, mapOf("session" to "mig-session", "token" to "mig-token"))
            val record = com.heybox.checkin.data.RunRecord.fromPlatform(
                at = System.currentTimeMillis(),
                platform = Platform.CUSTOM,
                success = true,
                summary = "迁移脚本记录",
            )
            platformStore.mergeHistory(ref, listOf(record))

            val payload = MigrationSnapshot.capture(context)
            val mine = payload.copy(
                accounts = payload.accounts.filter { it.platform == Platform.CUSTOM && it.accountId == id },
                order = emptyList(),
                deviceIds = emptyMap(),
            )
            assertEquals(1, mine.accounts.size)
            val custom = mine.accounts.single()
            assertTrue(custom.script?.builtin == false)
            assertEquals(1, custom.script?.version)
            val decoded = MigrationPackage.decode(MigrationPackage.encode(mine))!!
            assertEquals(yaml, decoded.accounts.single().recipeYaml)

            store.remove(ref)
            platformStore.remove(ref)
            val plan = MigrationPlanner.build(localMigrationAccounts(context), decoded)
            val result = MigrationImport.apply(context, decoded, plan)
            assertEquals(1, result.added)
            assertEquals(0, result.failed.size)
            val restored = store.accounts().firstOrNull { it.recipeId == id }
            assertNotNull(restored)
            val restoredRef = AccountRef(Platform.CUSTOM, restored!!.slot)
            assertEquals(CustomKind.SCRIPT, restored.kind)
            assertEquals(script.id, store.scriptFor(restoredRef)?.id)
            assertEquals("mig-session", store.credentials(restoredRef)?.get("session"))
            assertEquals("mig-token", store.credentials(restoredRef)?.get("token"))
            assertTrue(AccountRegistry.history(context, restoredRef).any { it.summary == "迁移脚本记录" })
            store.remove(restoredRef)
            platformStore.remove(restoredRef)
        } finally {
            store.remove(ref)
            platformStore.remove(ref)
            store.accounts().filter { it.recipeId == id }.forEach { account ->
                val leftoverRef = AccountRef(Platform.CUSTOM, account.slot)
                store.remove(leftoverRef)
                platformStore.remove(leftoverRef)
            }
        }
    }

}
