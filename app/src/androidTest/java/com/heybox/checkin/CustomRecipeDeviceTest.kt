package com.heybox.checkin

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import com.heybox.checkin.core.recipe.RecipeYaml
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.AgentApi
import com.heybox.checkin.data.AgentOutcome
import com.heybox.checkin.data.AgentProtocol
import com.heybox.checkin.data.AndroidAgentRepository
import com.heybox.checkin.data.BackupRestore
import com.heybox.checkin.data.CustomStore
import com.heybox.checkin.data.HistoryBackup
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.MigrationImport
import com.heybox.checkin.data.MigrationPackage
import com.heybox.checkin.data.MigrationPlanner
import com.heybox.checkin.data.MigrationSnapshot
import com.heybox.checkin.data.PlatformStore
import com.heybox.checkin.data.localMigrationAccounts
import com.heybox.checkin.data.RunRecord
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 在设备上验证自定义配方的独立存储（Keystore 加密）、Agent 仓库适配与备份恢复。
 * 只建临时槽位的测试配方，结束无论成败都清掉。
 */
@RunWith(AndroidJUnit4::class)
class CustomRecipeDeviceTest {

    private fun yaml(id: String) = """
        schema: heybox-recipe/1
        id: $id
        name: 设备测试配方
        baseUrl: https://example.com
        credential:
          cookies: [session]
          secrets: [sign_key]
        steps:
          - name: sign
            method: POST
            path: /api/sign
            expect: { http: 200, json: { code: 0 } }
            save:
              gained: "${'$'}.data.points"
        success:
          all: ["vars.gained != null"]
        rewards:
          - key: points
            label: 积分
            unit: 分
            from: vars.gained
        summary: "积分 +{{ vars.gained }}"
    """.trimIndent()

    @Test
    fun 自定义配方的凭据加密存储与账号登记() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val slot = AccountRegistry.freeSlot(context, Platform.CUSTOM) ?: 0
        assumeTrue("自定义槽位已被占满，跳过", slot in 0 until 20)
        val id = "device-test-${System.currentTimeMillis()}"
        val text = yaml(id)
        val recipe = RecipeYaml.parse(text)
        val store = CustomStore(context)
        val ref = AccountRef(Platform.CUSTOM, slot)
        try {
            val saved = store.enable(recipe, text, slot)
            assertNotNull(saved)
            store.setCredentials(recipe.id, recipe.origin, mapOf("session" to "secret-session-value", "sign_key" to "secret-key-value"))
            assertTrue(store.hasCredentials(ref))
            val credentials = store.credentials(ref)!!
            assertEquals("secret-session-value", credentials["session"])
            assertEquals("secret-key-value", credentials["sign_key"])

            val entries = AccountRegistry.all(context)
            val entry = entries.firstOrNull { it.ref == ref }
            assertNotNull(entry)
            assertEquals(Platform.CUSTOM, entry!!.platform)
            assertEquals(id, AccountRegistry.identity(context, ref))
            assertTrue(AccountRegistry.hasCredentials(context, ref))
            assertEquals("secret-session-value", AccountRegistry.cookies(context, ref)?.get("session"))

            // 备份恢复：从带配方结构的 JSON 里重建一个待填凭据的自定义账号
            val restoreId = "restore-test-${System.currentTimeMillis()}"
            val restoreYaml = yaml(restoreId)
            val record = RunRecord.fromPlatform(
                at = System.currentTimeMillis(),
                platform = Platform.CUSTOM,
                success = true,
                summary = "积分 +10",
                rewards = mapOf("points" to 10L),
            )
            val backup = HistoryBackup.groupsJson(
                mapOf("custom:$restoreId" to listOf(record)),
                mapOf("custom:$restoreId" to restoreYaml),
            )
            val plan = BackupRestore.planFromText(context, backup)
            assertNotNull(plan)
            val match = plan!!.matches.firstOrNull { it.key == "custom:$restoreId" }
            assertNotNull(match)
            assertNotNull(match!!.customRecipeYaml)
            BackupRestore.apply(context, plan, overwrite = false)
            val restoredAccount = store.accounts().firstOrNull { it.recipeId == restoreId }
            assertNotNull(restoredAccount)
            val restoredRef = AccountRef(Platform.CUSTOM, restoredAccount!!.slot)
            assertTrue(AccountRegistry.history(context, restoredRef).isNotEmpty())
            assertTrue(!store.hasCredentials(restoredRef))
            // 清理恢复测试账号
            store.remove(restoredRef)
            PlatformStore(context).remove(restoredRef)
        } finally {
            store.remove(ref)
            PlatformStore(context).remove(ref)
        }
    }

    @Test
    fun Agent仓库能写草稿试运行并清掉() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = "agent-device-${System.currentTimeMillis()}"
        val text = yaml(id)
        val store = CustomStore(context)
        val transport = object : Transport {
            override fun execute(request: PreparedRequest): String = executeWithHeaders(request).body
            override fun executeWithHeaders(request: PreparedRequest): TransportResponse =
                TransportResponse("""{"code":0,"data":{"points":7}}""", emptyMap(), 200)
        }
        val api = AgentApi(
            repo = AndroidAgentRepository(context),
            appVersion = "2.14.0",
            transport = transport,
            resolve = { listOf(java.net.InetAddress.getByName("93.184.216.34")) },
        )
        try {
            val put = api.handle("PUT_RECIPE", JSONObject().put("yaml", text))
            assertTrue((put as AgentOutcome.Ok).result.getString("id") == id)
            val creds = api.handle(
                "SET_CREDENTIAL",
                JSONObject().put("id", id).put(
                    "cookies",
                    JSONObject().put("session", "s1"),
                ).put(
                    "secrets",
                    JSONObject().put("sign_key", "k1"),
                ),
            )
            assertTrue(creds is AgentOutcome.Ok)
            val test = api.handle("TEST_RECIPE", JSONObject().put("id", id))
            val result = (test as AgentOutcome.Ok).result
            assertTrue(result.getString("summary"), result.getBoolean("success"))
            assertEquals(7L, result.getJSONObject("rewards").getLong("points"))
            // 试运行不写回凭据；保存的仍是用户填的值
            val recipe = RecipeYaml.parse(text)
            val saved = store.credentialsFor(id, recipe.origin)
            assertEquals("s1", saved["session"])
            assertEquals("k1", saved["sign_key"])
            assertNull(store.accounts().firstOrNull { it.recipeId == id })
        } finally {
            store.removeDraft(id)
            val origin = RecipeYaml.parse(text).origin
            store.setCredentials(id, origin, emptyMap())
            val accounts = store.accounts().filter { it.recipeId == id }
            accounts.forEach { account ->
                val ref = AccountRef(Platform.CUSTOM, account.slot)
                store.remove(ref)
                PlatformStore(context).remove(ref)
            }
        }
    }
    @Test
    fun 换机迁移能带走并还原自定义配方与凭据() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val slot = AccountRegistry.freeSlot(context, Platform.CUSTOM) ?: 0
        assumeTrue("自定义槽位已被占满，跳过", slot in 0 until 20)
        val id = "migrate-custom-${System.currentTimeMillis()}"
        val text = yaml(id)
        val recipe = RecipeYaml.parse(text)
        val store = CustomStore(context)
        val platformStore = PlatformStore(context)
        val ref = AccountRef(Platform.CUSTOM, slot)
        try {
            store.enable(recipe, text, slot)
            store.setCredentials(recipe.id, recipe.origin, mapOf("session" to "mig-session", "sign_key" to "mig-key"))
            val record = RunRecord.fromPlatform(
                at = System.currentTimeMillis(),
                platform = Platform.CUSTOM,
                success = true,
                summary = "积分 +5",
                rewards = mapOf("points" to 5L),
            )
            platformStore.mergeHistory(ref, listOf(record))

            val payload = MigrationSnapshot.capture(context)
            val mine = payload.copy(
                accounts = payload.accounts.filter { it.platform == Platform.CUSTOM && it.accountId == id },
                order = emptyList(),
                deviceIds = emptyMap(),
            )
            assertEquals(1, mine.accounts.size)
            val decoded = MigrationPackage.decode(MigrationPackage.encode(mine))!!
            val custom = decoded.accounts.single()
            assertEquals(Platform.CUSTOM, custom.platform)
            assertEquals(text, custom.recipeYaml)
            assertEquals("mig-session", custom.cookies?.get("session"))

            // 模拟新手机：删掉本机账号与凭据，再按迁移包导入
            store.remove(ref)
            platformStore.remove(ref)
            val plan = MigrationPlanner.build(localMigrationAccounts(context), decoded)
            assertEquals(1, plan.addedCount)
            val result = MigrationImport.apply(context, decoded, plan)
            assertEquals(1, result.added)
            assertEquals(0, result.failed.size)

            val restored = store.accounts().firstOrNull { it.recipeId == id }
            assertNotNull(restored)
            val restoredRef = AccountRef(Platform.CUSTOM, restored!!.slot)
            assertEquals(restoredRef, plan.accounts.single().target)
            assertTrue(store.hasCredentials(restoredRef))
            assertEquals("mig-session", store.credentials(restoredRef)?.get("session"))
            assertEquals("mig-key", store.credentials(restoredRef)?.get("sign_key"))
            assertTrue(AccountRegistry.history(context, restoredRef).any { it.summary == "积分 +5" })
            // 清理
            store.remove(restoredRef)
            platformStore.remove(restoredRef)
        } finally {
            store.remove(ref)
            platformStore.remove(ref)
            val leftover = store.accounts().firstOrNull { it.recipeId == id }
            if (leftover != null) {
                val leftoverRef = AccountRef(Platform.CUSTOM, leftover.slot)
                store.remove(leftoverRef)
                platformStore.remove(leftoverRef)
            }
        }
    }
}
