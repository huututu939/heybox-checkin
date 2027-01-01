package com.heybox.checkin

import com.heybox.checkin.core.script.BUILTIN_SCRIPT_ID_PREFIX
import com.heybox.checkin.core.script.ScriptValidationException
import com.heybox.checkin.core.script.ScriptYaml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 脚本 YAML（heybox-script/1）校验。 */
class ScriptYamlTest {

    private val validYaml = """
        schema: heybox-script/1
        id: demo-script
        name: 示例脚本
        version: 2
        domains:
          - API.Example.com
          - other.example.com
        credential:
          cookies: [session]
          secrets: [token]
        timeout_ms: 5000
        note: 只是示例
        script: |
          return { summary: "完成", tasks: { checkin: "finish" } };
    """.trimIndent()

    private fun parseError(yaml: String, builtIn: Boolean = false): ScriptValidationException {
        try {
            ScriptYaml.parse(yaml, builtIn = builtIn)
            fail("应该校验失败")
            throw AssertionError()
        } catch (e: ScriptValidationException) {
            return e
        }
    }

    @Test
    fun 合法脚本解析并归一化域名() {
        val script = ScriptYaml.parse(validYaml)
        assertEquals("demo-script", script.id)
        assertEquals("示例脚本", script.name)
        assertEquals(2, script.version)
        assertEquals(listOf("api.example.com", "other.example.com"), script.domains)
        assertEquals(listOf("session"), script.credential.cookies)
        assertEquals(listOf("token"), script.credential.secrets)
        assertEquals(5000L, script.timeoutMs)
        assertEquals("只是示例", script.note)
        assertTrue(script.script.contains("checkin"))
        assertFalse(script.builtIn)
        assertFalse(script.writableCredentials)
        assertEquals("https://api.example.com", script.baseUrl)
        assertEquals("https://api.example.com:443", script.origin)
    }

    @Test
    fun 用户脚本不能占用内置前缀() {
        val e = parseError(validYaml.replace("id: demo-script", "id: builtin-demo"))
        assertEquals("id", e.field)
        assertTrue(e.message.orEmpty().contains("保留给内置脚本"))
    }

    @Test
    fun 内置脚本必须使用内置前缀() {
        val e = parseError(validYaml, builtIn = true)
        assertEquals("id", e.field)
        assertTrue(e.message.orEmpty().contains(BUILTIN_SCRIPT_ID_PREFIX))
    }

    @Test
    fun 内置脚本可以声明写回凭据而用户脚本不行() {
        val user = parseError(validYaml + "\nwritable_credentials: true")
        assertEquals("writable_credentials", user.field)
        val builtinYaml = validYaml
            .replace("id: demo-script", "id: builtin-demo")
            .replace("version: 2", "writable_credentials: true\nversion: 2")
        val builtin = ScriptYaml.parse(builtinYaml, builtIn = true)
        assertTrue(builtin.builtIn)
        assertTrue(builtin.writableCredentials)
    }

    @Test
    fun 未知字段和非映射顶层被拒绝() {
        val unknown = parseError(validYaml + "\nextra: 1")
        assertEquals("extra", unknown.field)
        val notMap = parseError("- a\n- b")
        assertTrue(notMap.message.orEmpty().contains("顶层必须是映射"))
    }

    @Test
    fun 域名不能带协议端口路径或通配符() {
        for (bad in listOf("https://api.example.com", "api.example.com:8443", "api.example.com/x", "*.example.com")) {
            val yaml = validYaml.replace("- API.Example.com", "- \"$bad\"")
            try {
                val parsed = ScriptYaml.parse(yaml)
                fail("$bad 应该被拒绝，实际域名=${parsed.domains}")
            } catch (e: ScriptValidationException) {
                assertEquals("bad=$bad", "domains[0]", e.field)
            }
        }
        val repeated = parseError(validYaml.replace("other.example.com", "api.example.com"))
        assertEquals("domains", repeated.field)
        val empty = parseError(
            """
            schema: heybox-script/1
            id: demo
            name: 示例
            domains: []
            script: "return { summary: 'x' }"
            """.trimIndent(),
        )
        assertEquals("domains", empty.field)
    }

    @Test
    fun 域名不能写IP地址或全数字主机名() {
        for (bad in listOf("1.2.3.4", "127.0.0.1", "10.0.0.1", "192.168.1.10", "1234")) {
            val yaml = validYaml.replace("- API.Example.com", "- \"$bad\"")
            try {
                val parsed = ScriptYaml.parse(yaml)
                fail("$bad 应该被拒绝，实际域名=${parsed.domains}")
            } catch (e: ScriptValidationException) {
                assertEquals("bad=$bad", "domains[0]", e.field)
                assertTrue("bad=$bad message=${e.message}", e.message.orEmpty().contains("只支持域名"))
            }
        }
    }

    @Test
    fun 超时只能收紧不能超过六十秒() {
        val tooLong = parseError(validYaml.replace("timeout_ms: 5000", "timeout_ms: 60001"))
        assertEquals("timeout_ms", tooLong.field)
        val tooShort = parseError(validYaml.replace("timeout_ms: 5000", "timeout_ms: 500"))
        assertEquals("timeout_ms", tooShort.field)
        val defaultTimeout = ScriptYaml.parse(validYaml.replace("timeout_ms: 5000\n", ""))
        assertEquals(60_000L, defaultTimeout.timeoutMs)
    }

    @Test
    fun 缺少脚本源码或源码为空被拒绝() {
        val blank = parseError(
            """
            schema: heybox-script/1
            id: demo
            name: 示例
            domains: [example.com]
            script: ""
            """.trimIndent(),
        )
        assertEquals("script", blank.field)
        val missing = parseError(
            """
            schema: heybox-script/1
            id: demo
            name: 示例
            domains: [example.com]
            """.trimIndent(),
        )
        assertEquals("script", missing.field)
    }

    @Test
    fun 凭据键校验与重名拦截() {
        val badKey = parseError(validYaml.replace("secrets: [token]", "secrets: [bad key!]"))
        assertEquals("credential.secrets[0]", badKey.field)
        val dup = parseError(validYaml.replace("secrets: [token]", "secrets: [session]"))
        assertEquals("credential", dup.field)
    }

    @Test
    fun `schema 不匹配被拒绝`() {
        val e = parseError(validYaml.replace("heybox-script/1", "heybox-recipe/1"))
        assertEquals("schema", e.field)
    }
}
