package com.heybox.checkin

import com.heybox.checkin.core.recipe.Expr
import com.heybox.checkin.core.recipe.ExprContext
import com.heybox.checkin.core.recipe.RecipeExprException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExprTest {

    private fun ctx(
        response: Any? = null,
        vars: Map<String, Any?> = emptyMap(),
        cred: Map<String, String> = emptyMap(),
        env: Map<String, Any?> = emptyMap(),
        status: Int? = null,
        body: String? = null,
    ) = ExprContext(response, vars, cred, env, status, body)

    @Test
    fun `响应路径与变量取值`() {
        val response = mapOf(
            "data" to mapOf(
                "signed" to false,
                "points" to 10L,
                "items" to listOf(mapOf("id" to "a"), mapOf("id" to "b")),
            ),
        )
        val vars = mapOf("token" to "abc")
        val c = ctx(response = response, vars = vars)
        assertEquals(false, Expr.eval("\$.data.signed", c))
        assertEquals(10L, Expr.eval("\$.data.points", c))
        assertEquals("b", Expr.eval("\$.data.items[1].id", c))
        assertEquals("abc", Expr.eval("vars.token", c))
        assertNull(Expr.eval("\$.data.missing", c))
        assertNull(Expr.eval("\$.data.items[9].id", c))
    }

    @Test
    fun `比较与逻辑运算`() {
        val c = ctx(response = mapOf("code" to 0L, "msg" to "ok"))
        assertEquals(true, Expr.eval("\$.code == 0", c))
        assertEquals(false, Expr.eval("\$.code != 0", c))
        assertEquals(true, Expr.eval("\$.code >= 0 || vars.missing == 1", c))
        assertEquals(false, Expr.eval("\$.code > 0", c))
        assertEquals(true, Expr.eval("\$.msg == \"ok\" && !(null == 1)", c))
        assertEquals(true, Expr.eval("null == null", c))
        assertEquals(false, Expr.eval("null == 0", c))
        assertEquals(true, Expr.eval("\$.code == 0.0", c))
    }

    @Test
    fun `字符串拼接与模板`() {
        val c = ctx(
            vars = mapOf("gained" to 10L),
            cred = mapOf("sign_key" to "key"),
            env = mapOf("now_ms" to 1700000000000L),
        )
        assertEquals("key1700000000000", Expr.eval("cred.sign_key + env.now_ms", c))
        assertEquals("积分 +10", Expr.render("积分 +{{ vars.gained }}", c))
        assertEquals("-", Expr.render("{{ vars.missing }}-", c))
        assertEquals("a 10 b", Expr.render("a {{ 2 + 8 }} b", c))
        assertEquals("false", Expr.render("{{ \$.nope != null }}", c))
    }

    @Test
    fun `字符串函数`() {
        val c = ctx(
            response = mapOf("s" to " Hello, World "),
            vars = mapOf("arr" to listOf("a", "b", "c")),
        )
        assertEquals(12L, Expr.eval("len(trim(\$.s))", c))
        assertEquals("hello, world", Expr.eval("lower(trim(\$.s))", c))
        assertEquals("HELLO, WORLD", Expr.eval("upper(trim(\$.s))", c))
        assertEquals(true, Expr.eval("contains(\$.s, \"World\")", c))
        assertEquals(true, Expr.eval("startsWith(trim(\$.s), \"Hello\")", c))
        assertEquals(true, Expr.eval("endsWith(trim(\$.s), \"World\")", c))
        assertEquals(" Hxllo, World ", Expr.eval("replace(\$.s, \"e\", \"x\")", c))
        assertEquals(listOf("a", "b", "c"), Expr.eval("split(\"a,b,c\", \",\")", c))
        assertEquals("a|b|c", Expr.eval("join(vars.arr, \"|\")", c))
        assertEquals(3L, Expr.eval("len(vars.arr)", c))
    }

    @Test
    fun `数字函数`() {
        val c = ctx(vars = mapOf("n" to "12.9", "m" to 5L))
        assertEquals(12L, Expr.eval("int(vars.n)", c))
        assertEquals(12L, Expr.eval("floor(vars.n)", c))
        assertEquals(13L, Expr.eval("ceil(vars.n)", c))
        assertEquals(13L, Expr.eval("round(vars.n)", c))
        assertEquals(12L, Expr.eval("int(\"12.9\")", c))
        assertEquals(14L, Expr.eval("vars.m + 9", c))
        assertEquals(2.5, Expr.eval("vars.m / 2", c))
        assertEquals(1L, Expr.eval("vars.m % 2", c))
        assertNull(Expr.eval("int(null)", c))
    }

    @Test
    fun `摘要与编码函数`() {
        val c = ctx(
            vars = mapOf(
                "abc" to "abc",
                "msg" to "The quick brown fox jumps over the lazy dog",
                "key" to "key",
            ),
        )
        assertEquals("900150983cd24fb0d6963f7d28e17f72", Expr.eval("md5(vars.abc)", c))
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", Expr.eval("sha1(vars.abc)", c))
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Expr.eval("sha256(vars.abc)", c),
        )
        assertEquals("80070713463e7749b90c2dc24911e275", Expr.eval("hmac_md5(vars.msg, vars.key)", c))
        assertEquals(
            "f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8",
            Expr.eval("hmac_sha256(vars.msg, vars.key)", c),
        )
        assertEquals("YWJj", Expr.eval("base64(vars.abc)", c))
        assertEquals("YWJj", Expr.eval("base64url(vars.abc)", c))
        assertEquals("a%20b%2Bc", Expr.eval("urlencode(\"a b+c\")", c))
        assertEquals("{\"a\":1,\"b\":[true,null]}", Expr.eval("json(vars.j)", ctx(vars = mapOf("j" to mapOf("a" to 1L, "b" to listOf(true, null))))))
    }

    @Test
    fun `环境值与北京时间`() {
        val env = Expr.buildEnv(1781517600000L, 3L, "ua-test") // 2026-06-15 18:00:00 北京时间
        assertEquals("2026-06-15", env["today"])
        assertEquals("2026", env["year"])
        assertEquals("06", env["month"])
        assertEquals("15", env["day"])
        assertEquals(1781517600000L, env["now_ms"])
        assertEquals("ua-test", env["ua"])
        assertEquals(3L, env["slot"])
        val c = ctx(env = env)
        assertEquals(2026L, Expr.eval("int(env.year)", c))
        assertEquals("2026-06-15", Expr.render("{{ env.today }}", c))
    }

    @Test
    fun `http_status 与 body`() {
        val c = ctx(status = 429, body = "too many requests", env = emptyMap())
        assertEquals(true, Expr.eval("http_status == 429", c))
        assertEquals(true, Expr.eval("contains(body, \"many\")", c))
    }

    @Test
    fun `访问 cred 会标记 usedCred`() {
        val c = ctx(cred = mapOf("session" to "s1"))
        val noCred = ctx(cred = mapOf("session" to "s1"))
        assertEquals("s1", Expr.eval("cred.session", c))
        assertTrue(c.usedCred)
        assertEquals("x", Expr.eval("\"x\"", noCred))
        assertFalse(noCred.usedCred)
    }

    @Test
    fun `语法错误抛异常`() {
        val bad = listOf(
            "",
            "\$.data.",
            "vars.x +",
            "unknown.foo",
            "foo(1)",
            "1 2",
            "\"unterminated",
            "md5()",
            "http_status = 401",
            "a && b",
        )
        bad.forEach { expression ->
            try {
                Expr.validateExpression(expression)
                throw AssertionError("应该报错：$expression")
            } catch (e: RecipeExprException) {
                // ok
            }
        }
    }

    @Test
    fun `模板缺少闭合报错`() {
        try {
            Expr.validateTemplate("积分 +{{ vars.gained")
            throw AssertionError("应该报错")
        } catch (e: RecipeExprException) {
            assertTrue(e.message!!.contains("}}"))
        }
    }

    @Test
    fun `相等比较不做跨类型隐式转换`() {
        val c = ctx(response = mapOf("code" to "0"))
        assertEquals(false, Expr.eval("\$.code == 0", c))
        assertEquals(true, Expr.eval("\$.code == \"0\"", c))
    }
}
