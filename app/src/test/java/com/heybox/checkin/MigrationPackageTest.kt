package com.heybox.checkin

import com.heybox.checkin.data.MigrationAccount
import com.heybox.checkin.data.MigrationHeyboxCredential
import com.heybox.checkin.data.MigrationPackage
import com.heybox.checkin.data.MigrationPayload
import com.heybox.checkin.data.MigrationPush
import com.heybox.checkin.data.MigrationSettings
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.data.PushKind
import com.heybox.checkin.data.RunRecord
import java.util.Calendar
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MigrationPackageTest {

    private fun at(day: Int, hour: Int = 9): Long =
        Calendar.getInstance().apply {
            clear()
            set(2026, 11, day, hour, 10)
        }.timeInMillis

    private fun heyboxRecord(day: Int) = RunRecord.fromPlatform(
        at = at(day),
        platform = Platform.HEYBOX,
        success = true,
        summary = "H币 +100",
        rewards = mapOf("coin" to 100L),
    )

    private fun biliRecord(day: Int) = RunRecord.fromPlatform(
        at = at(day),
        platform = Platform.BILIBILI,
        success = true,
        summary = "经验 +15",
        rewards = mapOf("exp" to 15L),
    )

    private fun heyboxAccount(
        slot: Int = 0,
        id: String = "10001",
        alias: String = "夜航",
        records: List<RunRecord> = listOf(heyboxRecord(1)),
    ) = MigrationAccount(
        platform = Platform.HEYBOX,
        slot = slot,
        accountId = id,
        displayName = null,
        alias = alias,
        paused = false,
        expiresAt = null,
        heybox = MigrationHeyboxCredential(id, "pkey-secret", "device-id", "token-id"),
        cookies = null,
        options = null,
        shares = setOf("1", "19"),
        records = records,
    )

    private fun biliAccount(
        slot: Int = 0,
        id: String = "20002",
        records: List<RunRecord> = listOf(biliRecord(1)),
    ) = MigrationAccount(
        platform = Platform.BILIBILI,
        slot = slot,
        accountId = id,
        displayName = "哔哩用户",
        alias = "B站号",
        paused = true,
        expiresAt = 1_800_000_000_000L,
        heybox = null,
        cookies = mapOf("SESSDATA" to "sess-secret", "DedeUserID" to id),
        options = PlatformOptions(share = true),
        shares = emptySet(),
        records = records,
    )

    private fun customRecord(day: Int) = RunRecord.fromPlatform(
        at = at(day),
        platform = Platform.CUSTOM,
        success = true,
        summary = "积分 +10",
        rewards = mapOf("points" to 10L),
    )

    private val customYaml = """
        schema: heybox-recipe/1
        id: example-site.daily
        name: 示例站签到
        baseUrl: https://example.com
        credential:
          cookies: [session]
        steps:
          - name: sign
            path: /api/sign
            expect: { http: 200 }
        success:
          all: ["http_status == 200"]
        summary: "积分 +10"
    """.trimIndent()

    private fun customAccount(
        slot: Int = 0,
        cookies: Map<String, String> = mapOf("session" to "s1"),
        records: List<RunRecord> = listOf(customRecord(1)),
    ) = MigrationAccount(
        platform = Platform.CUSTOM,
        slot = slot,
        accountId = "example-site.daily",
        displayName = "示例站签到",
        alias = "我的示例站",
        paused = false,
        expiresAt = null,
        heybox = null,
        cookies = cookies,
        options = null,
        shares = emptySet(),
        records = records,
        recipeYaml = customYaml,
    )

    private fun settings(
        push: List<MigrationPush> = listOf(
            MigrationPush(PushKind.WeCom, "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=abc123", null, true),
        ),
    ) = MigrationSettings(
        scheduled = true,
        startHour = 9,
        endHour = 21,
        windowBias = "early",
        hideFromRecents = true,
        appearance = "dark",
        successNotify = false,
        nightQuiet = true,
        pushDigest = true,
        push = push,
    )

    private fun payload(
        accounts: List<MigrationAccount> = listOf(heyboxAccount(), biliAccount()),
        settings: MigrationSettings = settings(),
        order: List<String> = listOf("bilibili:20002", "heybox:10001"),
        deviceIds: Map<String, String> = mapOf("mihoyo" to "mihoyo-device", "skland" to "skland-device"),
    ) = MigrationPayload(
        version = "2.7.0",
        createdAt = 1_766_000_000_000L,
        accounts = accounts,
        settings = settings,
        order = order,
        deviceIds = deviceIds,
    )

    @Test
    fun `完整迁移包往返`() {
        val original = payload()
        val text = MigrationPackage.encode(original)
        val decoded = MigrationPackage.decode(text)

        assertEquals(original, decoded)
        assertEquals(2, decoded!!.accounts.size)
        val heybox = decoded.accounts.first { it.platform == Platform.HEYBOX }
        assertEquals("pkey-secret", heybox.heybox?.pkey)
        assertEquals(setOf("1", "19"), heybox.shares)
        val bili = decoded.accounts.first { it.platform == Platform.BILIBILI }
        assertEquals("sess-secret", bili.cookies?.get("SESSDATA"))
        assertTrue(bili.options?.share == true)
        assertEquals(1_800_000_000_000L, bili.expiresAt)
        assertEquals("early", decoded.settings.windowBias)
        assertEquals(1, decoded.settings.push.size)
        assertEquals("mihoyo-device", decoded.deviceIds["mihoyo"])
        assertEquals(listOf("bilibili:20002", "heybox:10001"), decoded.order)
    }

    @Test
    fun `编码结果不包含设备指纹与官方身份字段`() {
        val text = MigrationPackage.encode(payload())
        listOf("device_token", "official_device_id", "official_token", "width_dp", "next_trigger").forEach {
            assertFalse("不应包含 $it", text.contains(it))
        }
    }

    @Test
    fun `不是迁移包与版本过新分开识别`() {
        assertTrue(MigrationPackage.inspect("不是 JSON") is MigrationPackage.Inspection.Invalid)
        assertTrue(MigrationPackage.inspect("""{"app":"other","schema":1}""") is MigrationPackage.Inspection.Invalid)

        val root = JSONObject(MigrationPackage.encode(payload()))
        root.put("schema", 3)
        val result = MigrationPackage.inspect(root.toString())
        assertTrue(result is MigrationPackage.Inspection.Unsupported)
        assertEquals(3, (result as MigrationPackage.Inspection.Unsupported).schema)

        // 旧版盒签发出的 schema 1 仍然可读
        val old = JSONObject(MigrationPackage.encode(payload()))
        old.put("schema", 1)
        val decoded = MigrationPackage.decode(old.toString())
        assertEquals(2, decoded!!.accounts.size)
    }

    @Test
    fun `自定义配方账号往返保留结构与凭据`() {
        val text = MigrationPackage.encode(
            payload(accounts = listOf(customAccount()), order = listOf("custom:example-site.daily")),
        )
        assertTrue(text.contains("\"schema\": 2"))
        val decoded = MigrationPackage.decode(text)!!
        val custom = decoded.accounts.single()
        assertEquals(Platform.CUSTOM, custom.platform)
        assertEquals(customYaml, custom.recipeYaml)
        assertEquals("s1", custom.cookies?.get("session"))
        assertEquals("我的示例站", custom.alias)
        assertEquals(listOf("custom:example-site.daily"), decoded.order)
        assertEquals(1, custom.records.size)
    }

    @Test
    fun `自定义配方可以没有凭据且槽位最多二十`() {
        val noCreds = MigrationPackage.decode(
            MigrationPackage.encode(payload(accounts = listOf(customAccount(cookies = emptyMap())))),
        )!!
        assertTrue(noCreds.accounts.single().cookies!!.isEmpty())

        val slot19 = MigrationPackage.decode(
            MigrationPackage.encode(payload(accounts = listOf(customAccount(slot = 19)))),
        )!!
        assertEquals(19, slot19.accounts.single().slot)

        val badSlot = JSONObject(MigrationPackage.encode(payload(accounts = listOf(customAccount()))))
        badSlot.getJSONArray("accounts").getJSONObject(0).put("slot", 20)
        assertNull(MigrationPackage.decode(badSlot.toString()))
    }

    @Test
    fun `自定义配方缺少配方结构整包拒绝`() {
        val account = customAccount().copy(recipeYaml = null)
        assertNull(MigrationPackage.decode(MigrationPackage.encode(payload(accounts = listOf(account)))))

        val root = JSONObject(MigrationPackage.encode(payload(accounts = listOf(customAccount()))))
        root.getJSONArray("accounts").getJSONObject(0).put("recipe", "not: [valid")
        assertNull(MigrationPackage.decode(root.toString()))
    }

    @Test
    fun `重复账号或重复槽位整包拒绝`() {
        val duplicateId = payload(
            accounts = listOf(heyboxAccount(slot = 0), heyboxAccount(slot = 1)),
        )
        assertNull(MigrationPackage.decode(MigrationPackage.encode(duplicateId)))

        val duplicateSlot = payload(
            accounts = listOf(
                biliAccount(slot = 0, id = "20002"),
                biliAccount(slot = 0, id = "20003"),
            ),
        )
        assertNull(MigrationPackage.decode(MigrationPackage.encode(duplicateSlot)))
    }

    @Test
    fun `账号字段非法时整包拒绝`() {
        val badPlatform = JSONObject(MigrationPackage.encode(payload()))
        badPlatform.getJSONArray("accounts").getJSONObject(0).put("platform", "unknown")
        assertNull(MigrationPackage.decode(badPlatform.toString()))

        val badSlot = JSONObject(MigrationPackage.encode(payload()))
        badSlot.getJSONArray("accounts").getJSONObject(0).put("slot", 2)
        assertNull(MigrationPackage.decode(badSlot.toString()))

        val badId = JSONObject(MigrationPackage.encode(payload()))
        badId.getJSONArray("accounts").getJSONObject(0).put("accountId", "")
        assertNull(MigrationPackage.decode(badId.toString()))

        val badCredential = JSONObject(MigrationPackage.encode(payload()))
        badCredential.getJSONArray("accounts").getJSONObject(0).put("credential", JSONObject())
        assertNull(MigrationPackage.decode(badCredential.toString()))
    }

    @Test
    fun `平台账号的 Cookie 不能为空`() {
        val account = biliAccount().copy(cookies = emptyMap())
        assertNull(MigrationPackage.decode(MigrationPackage.encode(payload(accounts = listOf(account)))))
    }

    @Test
    fun `记录过多整包拒绝而坏记录被丢弃`() {
        val tooMany = List(401) { heyboxRecord(1) }
        assertNull(
            MigrationPackage.decode(
                MigrationPackage.encode(payload(accounts = listOf(heyboxAccount(records = tooMany)))),
            ),
        )

        val future = RunRecord.fromPlatform(
            at = System.currentTimeMillis() + 48L * 3600_000L,
            platform = Platform.HEYBOX,
            success = true,
            summary = "来自未来",
        )
        val mismatched = biliRecord(2)
        val duplicateDay = heyboxRecord(1).copy(summary = "同一天后来写的")
        val account = heyboxAccount(records = listOf(heyboxRecord(1), future, mismatched, duplicateDay))
        val decoded = MigrationPackage.decode(
            MigrationPackage.encode(payload(accounts = listOf(account))),
        )!!

        val records = decoded.accounts.single().records
        assertEquals(1, records.size)
        assertEquals("同一天后来写的", records.single().summary)
    }

    @Test
    fun `设置越界时回退或夹紧`() {
        val root = JSONObject(MigrationPackage.encode(payload()))
        val settings = root.getJSONObject("settings")
        settings.put("startHour", 23)
        settings.put("endHour", 3)
        settings.put("appearance", "neon")
        settings.put("windowBias", "random")
        settings.put("push", org.json.JSONArray().put(
            JSONObject()
                .put("kind", "wecom")
                .put("url", "http://evil.example/hook?key=abc")
                .put("enabled", true),
        ))
        val decoded = MigrationPackage.decode(root.toString())!!
        val parsed = decoded.settings
        assertEquals(23, parsed.startHour)
        assertEquals(24, parsed.endHour)
        assertEquals("auto", parsed.appearance)
        assertEquals("uniform", parsed.windowBias)
        assertTrue(parsed.push.isEmpty())
    }

    @Test
    fun `order 只保留迁移包里的账号`() {
        val decoded = MigrationPackage.decode(
            MigrationPackage.encode(
                payload(order = listOf("bilibili:20002", "heybox:99999", "bilibili:20002")),
            ),
        )!!
        assertEquals(listOf("bilibili:20002"), decoded.order)
    }

    @Test
    fun `超过大小上限拒绝`() {
        val huge = " ".repeat(16 * 1024 * 1024 + 1)
        assertTrue(MigrationPackage.inspect(huge) is MigrationPackage.Inspection.Invalid)
    }
    @Test
    fun `自定义脚本账号往返保留版本与源码`() {
        val scriptYaml = """
            schema: heybox-script/1
            id: user-script
            name: 用户脚本
            version: 2
            domains: [api.example.com]
            credential:
              cookies: [session]
            script: |
              return { summary: "完成" };
        """.trimIndent()
        val user = MigrationAccount(
            platform = Platform.CUSTOM,
            slot = 0,
            accountId = "user-script",
            displayName = "用户脚本",
            alias = "我的脚本",
            paused = false,
            expiresAt = null,
            heybox = null,
            cookies = mapOf("session" to "s1"),
            options = null,
            shares = emptySet(),
            records = listOf(customRecord(1)),
            recipeYaml = scriptYaml,
            script = com.heybox.checkin.data.MigrationScript(builtin = false, version = 2),
        )
        val decoded = MigrationPackage.decode(
            MigrationPackage.encode(payload(accounts = listOf(user), order = listOf("custom:user-script"))),
        )!!
        val got = decoded.accounts.single()
        assertEquals(scriptYaml, got.recipeYaml)
        assertEquals(false, got.script?.builtin)
        assertEquals(2, got.script?.version)

        val builtin = user.copy(
            accountId = "builtin-demo",
            displayName = "内置示例",
            recipeYaml = null,
            cookies = emptyMap(),
            script = com.heybox.checkin.data.MigrationScript(builtin = true, version = 3),
        )
        val decodedBuiltin = MigrationPackage.decode(
            MigrationPackage.encode(payload(accounts = listOf(builtin), order = listOf("custom:builtin-demo"))),
        )!!
        val gotBuiltin = decodedBuiltin.accounts.single()
        assertNull(gotBuiltin.recipeYaml)
        assertTrue(gotBuiltin.script?.builtin == true)
        assertEquals(3, gotBuiltin.script?.version)

        // 用户脚本缺少源码整包拒绝
        assertNull(
            MigrationPackage.decode(
                MigrationPackage.encode(payload(accounts = listOf(user.copy(recipeYaml = null)), order = listOf("custom:user-script"))),
            ),
        )
    }

}
