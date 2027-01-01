package com.heybox.checkin

import com.heybox.checkin.core.recipe.RecipeValidationException
import com.heybox.checkin.core.recipe.RecipeYaml
import com.heybox.checkin.data.FailureKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeYamlTest {

    private val validYaml = """
        schema: heybox-recipe/1
        id: example-site.daily
        name: 示例站签到
        baseUrl: https://example-site.invalid
        note: 每天签到送积分
        credential:
          cookies: [session]
          secrets: [sign_key]
        steps:
          - name: status
            method: GET
            path: /api/user/sign/status
            headers:
              Accept: application/json
            query:
              _t: "{{ env.now_ms }}"
            expect: { http: 200, json: { code: 0 } }
            save:
              signed: "${'$'}.data.signed"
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
                count: 1
            expect:
              http: 200
            save:
              gained: "${'$'}.data.points"
            save_credential:
              sign_key: "${'$'}.data.next_key"
        success:
          all:
            - "vars.gained != null"
        rewards:
          - key: points
            label: 积分
            unit: 分
            from: vars.gained
        failures:
          - when: http_status == 401
            kind: session
            message: 登录已过期，请重新登录
          - when: "${'$'}.code == 10001"
            kind: other
            message: 今天已经签过了
            as: already
        summary: "积分 +{{ vars.gained }}"
        balance:
          from: "${'$'}.data.balance"
    """.trimIndent()

    private fun failure(yaml: String): RecipeValidationException {
        try {
            RecipeYaml.parse(yaml)
        } catch (e: RecipeValidationException) {
            return e
        }
        throw AssertionError("应该校验失败")
    }

    @Test
    fun `解析完整示例`() {
        val recipe = RecipeYaml.parse(validYaml)
        assertEquals("example-site.daily", recipe.id)
        assertEquals("示例站签到", recipe.name)
        assertEquals("https://example-site.invalid", recipe.baseUrl)
        assertEquals("https://example-site.invalid:443", recipe.origin)
        assertEquals(listOf("session"), recipe.credential.cookies)
        assertEquals(listOf("sign_key"), recipe.credential.secrets)
        assertEquals(2, recipe.steps.size)

        val status = recipe.steps[0]
        assertEquals("status", status.name)
        assertEquals("GET", status.method)
        assertEquals(200, status.expect.http)
        assertEquals(1, status.expect.json.size)
        assertEquals("code", status.expect.json[0].path)
        assertEquals(0L, status.expect.json[0].value)

        val sign = recipe.steps[1]
        assertEquals("POST", sign.method)
        assertEquals("vars.signed != true", sign.condition)
        assertEquals("json", sign.body?.type)
        @Suppress("UNCHECKED_CAST")
        val content = sign.body?.content as Map<String, Any?>
        assertEquals("{{ env.today }}", content["date"])
        assertEquals(1L, content["count"])
        assertEquals("{{ md5(cred.sign_key + env.now_ms) }}", sign.headers["X-Sign"])
        assertEquals(mapOf("sign_key" to "\$.data.next_key"), sign.saveCredential)

        assertTrue(recipe.success.all)
        assertEquals(listOf("vars.gained != null"), recipe.success.expressions)
        assertEquals(1, recipe.rewards.size)
        assertEquals("points", recipe.rewards[0].key)
        assertEquals("积分", recipe.rewards[0].label)
        assertEquals("分", recipe.rewards[0].unit)
        assertEquals(2, recipe.failures.size)
        assertEquals(FailureKind.SESSION, recipe.failures[0].kind)
        assertEquals(false, recipe.failures[0].already)
        assertEquals("今天已经签过了", recipe.failures[1].message)
        assertEquals(FailureKind.OTHER, recipe.failures[1].kind)
        assertTrue(recipe.failures[1].already)
        assertEquals("积分 +{{ vars.gained }}", recipe.summary)
        assertEquals("\$.data.balance", recipe.balanceFrom)
        assertNotNull(recipe.note)
    }

    @Test
    fun `仓库里的示例配方都能通过校验`() {
        val dir = listOf(
            java.io.File("../agent-skill/examples"),
            java.io.File("agent-skill/examples"),
        ).firstOrNull { it.isDirectory } ?: error("找不到 agent-skill/examples")
        val files = dir.listFiles { file -> file.extension == "yaml" }?.toList().orEmpty()
        assertTrue(files.isNotEmpty())
        files.forEach { file ->
            val text = file.readText(Charsets.UTF_8)
            if (text.contains("schema: heybox-script/1")) {
                val script = com.heybox.checkin.core.script.ScriptYaml.parse(text, builtIn = false)
                assertTrue(script.id.isNotBlank())
            } else {
                val recipe = RecipeYaml.parse(text)
                assertTrue(recipe.id.isNotBlank())
            }
        }
    }

    @Test
    fun `最小配方可以解析`() {
        val yaml = """
            schema: heybox-recipe/1
            id: minimal
            name: 最小配方
            baseUrl: https://example.com/
            steps:
              - name: sign
                path: /sign
            success:
              any: ["http_status == 200"]
        """.trimIndent()
        val recipe = RecipeYaml.parse(yaml)
        assertEquals("https://example.com", recipe.baseUrl)
        assertEquals("GET", recipe.steps[0].method)
        assertNull(recipe.steps[0].body)
        assertEquals(false, recipe.success.all)
        assertTrue(recipe.credential.cookies.isEmpty())
        assertEquals("https://example.com/sign", recipe.resolveUrl("sign"))
        assertEquals("https://example.com/sign", recipe.resolveUrl("/sign"))
        assertEquals("https://other.example/sign", recipe.resolveUrl("https://other.example/sign"))
    }

    @Test
    fun `缺少必填字段给出字段路径`() {
        val noSchema = validYaml.replace("schema: heybox-recipe/1\n", "")
        assertEquals("schema", failure(noSchema).field)

        val noName = validYaml.replace("name: 示例站签到\n", "")
        assertEquals("name", failure(noName).field)

        val noSteps = validYaml.replace(Regex("(?s)steps:.*?success:"), "success:")
        assertEquals("steps", failure(noSteps).field)
    }

    @Test
    fun `schema 与 id 校验`() {
        val badSchema = validYaml.replace("schema: heybox-recipe/1", "schema: heybox-recipe/2")
        assertEquals("schema", failure(badSchema).field)
        assertTrue(failure(badSchema).message!!.contains("heybox-recipe/1"))

        val badId = validYaml.replace("id: example-site.daily", "id: -bad")
        assertEquals("id", failure(badId).field)
    }

    @Test
    fun `baseUrl 校验`() {
        assertEquals("baseUrl", failure(validYaml.replace("baseUrl: https://example-site.invalid", "baseUrl: ftp://x.com")).field)
        assertEquals("baseUrl", failure(validYaml.replace("baseUrl: https://example-site.invalid", "baseUrl: https://x.com/?a=1")).field)
        assertEquals("baseUrl", failure(validYaml.replace("baseUrl: https://example-site.invalid", "baseUrl: https://user@x.com")).field)
        assertEquals("baseUrl", failure(validYaml.replace("baseUrl: https://example-site.invalid", "baseUrl: https://x.com#frag")).field)
    }

    @Test
    fun `未知字段被拒绝`() {
        val e = failure(validYaml.replace("note: 每天签到送积分", "note: x\nsummry: typo"))
        assertEquals("summry", e.field)
        val stepErr = failure(validYaml.replace("    method: GET\n", "    method: GET\n    unknown_key: 1\n"))
        assertEquals("steps[0].unknown_key", stepErr.field)
    }

    @Test
    fun `重复键与锚点别名被拒绝`() {
        val dup = failure("""schema: heybox-recipe/1
            schema: heybox-recipe/1
            id: a
            name: a
            baseUrl: https://x.com
            steps: []
            success: { all: ["true"] }""".trimIndent())
        assertTrue(dup.message!!.contains("YAML 解析失败"))

        val anchor = failure("""schema: heybox-recipe/1
            id: a
            name: &n hello
            baseUrl: https://x.com
            note: *n
            steps: []
            success: { all: ["true"] }
            """.trimIndent())
        assertTrue(anchor.message!!.contains("YAML 解析失败"))
    }

    @Test
    fun `自定义 tag 被拒绝`() {
        val e = failure("""!!java.util.HashMap
            schema: heybox-recipe/1
            id: a
            name: a
            baseUrl: https://x.com
            steps: []
            success: { all: ["true"] }
        """.trimIndent())
        assertTrue(e.message!!.contains("YAML 解析失败"))
    }

    @Test
    fun `超过大小上限被拒绝`() {
        val huge = validYaml + "\nnote_padding: " + "x".repeat(300_000)
        val e = failure(huge)
        assertTrue(e.message!!.contains("超过"))
    }

    @Test
    fun `凭据键名与重复校验`() {
        val dupKey = validYaml.replace("secrets: [sign_key]", "secrets: [session]")
        assertEquals("credential", failure(dupKey).field)

        val badKey = validYaml.replace("cookies: [session]", "cookies: [\"bad key\"]")
        assertEquals("credential.cookies[0]", failure(badKey).field)
    }

    @Test
    fun `禁止设置受控请求头`() {
        listOf("Cookie", "Host", "Content-Length").forEach { name ->
            val yaml = validYaml.replace(
                "Accept: application/json",
                "$name: x",
            )
            val e = failure(yaml)
            assertEquals("steps[0].headers.$name", e.field)
        }
    }

    @Test
    fun `GET 不支持 body`() {
        val yaml = validYaml.replace(
            "    path: /api/user/sign/status\n",
            "    path: /api/user/sign/status\n    body: { type: text, content: hi }\n",
        )
        assertEquals("steps[0].body", failure(yaml).field)
    }

    @Test
    fun `步骤名唯一且格式受限`() {
        val dup = validYaml.replace("name: sign\n", "name: status\n")
        assertEquals("steps[1].name", failure(dup).field)

        val bad = validYaml.replace("name: status\n", "name: 1-status\n")
        assertEquals("steps[0].name", failure(bad).field)
    }

    @Test
    fun `save_credential 只能写已声明凭据`() {
        val yaml = validYaml.replace("sign_key: \"\$.data.next_key\"", "other_key: \"\$.data.next_key\"")
        val e = failure(yaml)
        assertEquals("steps[1].save_credential.other_key", e.field)
        assertTrue(e.message!!.contains("没有声明"))
    }

    @Test
    fun `expect 与 failures 校验`() {
        assertEquals("steps[0].expect.http", failure(validYaml.replace("expect: { http: 200, json: { code: 0 } }", "expect: { http: 999 }")).field)
        val badKind = failure(validYaml.replace("kind: session", "kind: nope"))
        assertEquals("failures[0].kind", badKind.field)
        val badAs = failure(validYaml.replace("as: already", "as: success"))
        assertEquals("failures[1].as", badAs.field)
        val both = failure(validYaml.replace("success:\n  all:", "success:\n  any:\n    - \"true\"\n  all:"))
        assertEquals("success", both.field)
    }

    @Test
    fun `表达式错误带回字段路径`() {
        val e = failure(validYaml.replace("if: \"vars.signed != true\"", "if: \"vars.signed ++\""))
        assertEquals("steps[1].if", e.field)
        val e2 = failure(validYaml.replace("from: vars.gained", "from: vars.gained +"))
        assertEquals("rewards[0].from", e2.field)
    }

    @Test
    fun `json 内容的模板也会校验`() {
        val yaml = validYaml.replace("date: \"{{ env.today }}\"", "date: \"{{ env.today\"")
        val e = failure(yaml)
        assertEquals("steps[1].body.content.date", e.field)
    }

    @Test
    fun `form 与 text 请求体`() {
        val formYaml = """
            schema: heybox-recipe/1
            id: form-test
            name: form
            baseUrl: https://example.com
            steps:
              - name: a
                method: POST
                path: /a
                body:
                  type: form
                  content:
                    a: 1
                    b: "{{ vars.x }}"
                save: { x: "1" }
            success: { all: ["true"] }
        """.trimIndent()
        val form = RecipeYaml.parse(formYaml)
        assertEquals("form", form.steps[0].body?.type)
        @Suppress("UNCHECKED_CAST")
        val content = form.steps[0].body?.content as Map<String, String>
        assertEquals("1", content["a"])
        assertEquals("{{ vars.x }}", content["b"])

        val textYaml = """
            schema: heybox-recipe/1
            id: text-test
            name: text
            baseUrl: https://example.com
            steps:
              - name: a
                method: POST
                path: /a
                body:
                  type: text
                  content: "hello {{ vars.x }}"
            success: { all: ["true"] }
        """.trimIndent()
        val text = RecipeYaml.parse(textYaml)
        assertEquals("text", text.steps[0].body?.type)
        assertEquals("hello {{ vars.x }}", text.steps[0].body?.content)
    }
}
