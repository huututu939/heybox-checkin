package com.heybox.checkin.core.recipe

import java.math.BigDecimal
import java.security.MessageDigest
import java.util.Base64
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 配方表达式与模板。
 *
 * 刻意保持「小到一眼看全」：没有循环、递归、自定义函数、脚本求值；
 * 只做取值、比较、逻辑、字符串、摘要与编码函数。
 */
internal class RecipeExprException(message: String) : Exception(message)

internal class ExprContext(
    val response: Any? = null,
    val vars: Map<String, Any?> = emptyMap(),
    val cred: Map<String, String> = emptyMap(),
    val env: Map<String, Any?> = emptyMap(),
    val httpStatus: Int? = null,
    val body: String? = null,
) {
    /** 本次求值有没有碰到 cred.*：同源守卫据此判断是否允许这次请求。 */
    var usedCred: Boolean = false
}

internal object Expr {

    const val MAX_EXPRESSION_LENGTH = 4096

    private val ROOT_NAMES = setOf("vars", "cred", "env", "http_status", "body")

    private val FUNCTION_ARITY = mapOf(
        "int" to 1..1,
        "floor" to 1..1,
        "ceil" to 1..1,
        "round" to 1..1,
        "len" to 1..1,
        "lower" to 1..1,
        "upper" to 1..1,
        "trim" to 1..1,
        "contains" to 2..2,
        "startsWith" to 2..2,
        "endsWith" to 2..2,
        "replace" to 3..3,
        "split" to 2..2,
        "join" to 2..2,
        "md5" to 1..1,
        "sha1" to 1..1,
        "sha256" to 1..1,
        "hmac_md5" to 2..2,
        "hmac_sha256" to 2..2,
        "base64" to 1..1,
        "base64url" to 1..1,
        "urlencode" to 1..1,
        "json" to 1..1,
    )

    private val FUNCTIONS = FUNCTION_ARITY.keys

    fun validateExpression(expression: String) {
        Parser(expression).parse()
    }

    fun validateTemplate(template: String) {
        forEachTemplateExpr(template) { expression -> validateExpression(expression) }
    }

    /**
     * 表达式里引用到的 `cred.<key>` 键。遇到动态下标（如 `cred[var]`）时保守返回全部声明键。
     */
    fun credentialRefs(expression: String, declared: Set<String>): Set<String> {
        if (declared.isEmpty()) return emptySet()
        val out = LinkedHashSet<String>()
        collectCredentialRefs(Parser(expression).parse(), declared, out)
        return out
    }

    /** 模板里所有 `{{ ... }}` 表达式引用到的 `cred.<key>` 键。 */
    fun credentialRefsInTemplate(template: String, declared: Set<String>): Set<String> {
        if (declared.isEmpty()) return emptySet()
        val out = LinkedHashSet<String>()
        forEachTemplateExpr(template) { expression ->
            out += credentialRefs(expression, declared)
        }
        return out
    }

    private fun collectCredentialRefs(node: Node, declared: Set<String>, out: MutableSet<String>) {
        when (node) {
            is Field -> {
                val base = node.base
                if (base is Root && base.name == "cred") {
                    if (node.name in declared) out += node.name
                } else {
                    collectCredentialRefs(base, declared, out)
                }
            }
            is Index -> {
                val base = node.base
                if (base is Root && base.name == "cred") {
                    val literal = (node.key as? Lit)?.value
                    if (literal is String && literal in declared) out += literal else out += declared
                } else {
                    collectCredentialRefs(base, declared, out)
                }
                collectCredentialRefs(node.key, declared, out)
            }
            is Unary -> collectCredentialRefs(node.operand, declared, out)
            is Binary -> {
                collectCredentialRefs(node.left, declared, out)
                collectCredentialRefs(node.right, declared, out)
            }
            is Call -> node.args.forEach { collectCredentialRefs(it, declared, out) }
            is Group -> collectCredentialRefs(node.inner, declared, out)
            else -> Unit
        }
    }

    fun eval(expression: String, ctx: ExprContext): Any? = evalNode(Parser(expression).parse(), ctx)

    fun render(template: String, ctx: ExprContext): String {
        val out = StringBuilder()
        var index = 0
        while (index < template.length) {
            val open = template.indexOf("{{", index)
            if (open < 0) {
                out.append(template, index, template.length)
                break
            }
            out.append(template, index, open)
            val close = template.indexOf("}}", open + 2)
            if (close < 0) throw RecipeExprException("模板缺少 }}")
            val expression = template.substring(open + 2, close)
            out.append(toTemplateText(eval(expression.trim(), ctx)))
            index = close + 2
        }
        return out.toString()
    }

    private fun forEachTemplateExpr(template: String, action: (String) -> Unit) {
        var index = 0
        while (index < template.length) {
            val open = template.indexOf("{{", index)
            if (open < 0) break
            val close = template.indexOf("}}", open + 2)
            if (close < 0) throw RecipeExprException("模板缺少 }}")
            action(template.substring(open + 2, close).trim())
            index = close + 2
        }
    }

    private fun toTemplateText(value: Any?): String = when (value) {
        null -> ""
        is String -> value
        is Boolean -> value.toString()
        is Long, is Int, is Short, is Byte -> value.toString()
        is Double -> if (value.isFinite() && value == Math.floor(value) && kotlin.math.abs(value) < 9e15) {
            value.toLong().toString()
        } else {
            value.toString()
        }
        else -> jsonStringify(value)
    }

    fun buildEnv(nowMs: Long, slot: Long, ua: String?): Map<String, Any?> {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"), Locale.ROOT).apply {
            timeInMillis = nowMs
        }
        val year = cal.get(Calendar.YEAR).toString()
        val month = (cal.get(Calendar.MONTH) + 1).toString().padStart(2, '0')
        val day = cal.get(Calendar.DAY_OF_MONTH).toString().padStart(2, '0')
        return mapOf(
            "now_ms" to nowMs,
            "today" to "$year-$month-$day",
            "year" to year,
            "month" to month,
            "day" to day,
            "ua" to (ua ?: ""),
            "slot" to slot,
        )
    }

    /* ------------------------------------------------------------ 值语义 */

    fun truthy(value: Any?): Boolean = when (value) {
        null -> false
        is Boolean -> value
        is Number -> value.toDouble() != 0.0
        is String -> value.isNotEmpty()
        is Collection<*> -> value.isNotEmpty()
        is Map<*, *> -> value.isNotEmpty()
        else -> true
    }

    fun toText(value: Any?): String = when (value) {
        null -> ""
        is String -> value
        is Boolean -> value.toString()
        is Number -> toPlainNumber(value)
        else -> jsonStringify(value)
    }

    private fun toPlainNumber(value: Number): String = when (value) {
        is Long, is Int, is Short, is Byte -> value.toString()
        is Double -> if (value.isFinite() && value == Math.floor(value) && kotlin.math.abs(value) < 9e15) {
            value.toLong().toString()
        } else {
            value.toString()
        }
        is Float -> value.toString()
        else -> value.toString()
    }

    fun toLongOrNull(value: Any?): Long? = when (value) {
        null -> null
        is Long -> value
        is Int -> value.toLong()
        is Short -> value.toLong()
        is Byte -> value.toLong()
        is Double -> if (value.isFinite() && value >= Long.MIN_VALUE && value <= Long.MAX_VALUE) {
            Math.round(value)
        } else {
            null
        }
        is Float -> toLongOrNull(value.toDouble())
        is String -> value.trim().let { it.toLongOrNull() ?: it.toDoubleOrNull()?.let(::roundToLong) }
        is BigDecimal -> runCatching { value.toLong() }.getOrNull()
        else -> null
    }

    private fun roundToLong(value: Double): Long? =
        if (value.isFinite() && value >= Long.MIN_VALUE && value <= Long.MAX_VALUE) Math.round(value) else null

    fun jsonEquals(a: Any?, b: Any?): Boolean {
        if (a == null && b == null) return true
        if (a == null || b == null) return false
        if (a is Number && b is Number) {
            val da = numberAsDecimal(a) ?: return false
            val db = numberAsDecimal(b) ?: return false
            return da.compareTo(db) == 0
        }
        if (a is Map<*, *> && b is Map<*, *>) {
            if (a.size != b.size) return false
            for ((key, value) in a) {
                if (!b.containsKey(key)) return false
                if (!jsonEquals(value, b[key])) return false
            }
            return true
        }
        if (a is List<*> && b is List<*>) {
            if (a.size != b.size) return false
            for (index in a.indices) {
                if (!jsonEquals(a[index], b[index])) return false
            }
            return true
        }
        return a == b
    }

    private fun numberAsDecimal(value: Number): BigDecimal? = runCatching {
        when (value) {
            is Long, is Int, is Short, is Byte -> BigDecimal.valueOf(value.toLong())
            is Double -> if (value.isFinite()) BigDecimal.valueOf(value) else null
            is Float -> if (value.isFinite()) BigDecimal.valueOf(value.toDouble()) else null
            else -> BigDecimal(value.toString())
        }
    }.getOrNull()

    /* ------------------------------------------------------------ 函数实现 */

    fun percentEncode(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val code = byte.toInt() and 0xff
            val ch = code.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' ||
                ch == '-' || ch == '_' || ch == '.' || ch == '~'
            ) {
                out.append(ch)
            } else {
                out.append('%')
                out.append(HEX[code shr 4])
                out.append(HEX[code and 0x0f])
            }
        }
        return out.toString()
    }

    private const val HEX = "0123456789ABCDEF"

    fun jsonStringify(value: Any?): String {
        val out = StringBuilder()
        appendJson(out, value)
        return out.toString()
    }

    private fun appendJson(out: StringBuilder, value: Any?) {
        when (value) {
            null -> out.append("null")
            is String -> appendJsonString(out, value)
            is Boolean -> out.append(value)
            is Long, is Int, is Short, is Byte -> out.append(value.toString())
            is Double -> {
                if (!value.isFinite()) throw RecipeExprException("JSON 不支持非有限数字")
                out.append(toPlainNumber(value))
            }
            is Float -> {
                if (!value.isFinite()) throw RecipeExprException("JSON 不支持非有限数字")
                out.append(value)
            }
            is Number -> out.append(value)
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((key, item) in value) {
                    if (key !is String) throw RecipeExprException("JSON 对象的键必须是字符串")
                    if (!first) out.append(',')
                    first = false
                    appendJsonString(out, key)
                    out.append(':')
                    appendJson(out, item)
                }
                out.append('}')
            }
            is List<*> -> {
                out.append('[')
                value.forEachIndexed { index, item ->
                    if (index > 0) out.append(',')
                    appendJson(out, item)
                }
                out.append(']')
            }
            else -> appendJsonString(out, value.toString())
        }
    }

    private fun appendJsonString(out: StringBuilder, value: String) {
        out.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (ch.code < 0x20) {
                    out.append("\\u")
                    out.append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    out.append(ch)
                }
            }
        }
        out.append('"')
    }

    private fun callFunction(name: String, args: List<Any?>): Any? {
        fun arity(vararg expected: Int) {
            if (args.size !in expected) {
                throw RecipeExprException("$name() 参数个数不对：期望 ${expected.joinToString("/")}，实际 ${args.size}")
            }
        }
        fun text(index: Int): String = toText(args[index])
        fun number(index: Int): Number = toNumber(args[index])
            ?: throw RecipeExprException("$name() 第 ${index + 1} 个参数不是数字")

        return when (name) {
            "int" -> {
                arity(1)
                val n = args[0] ?: return null
                when (n) {
                    is Long -> n
                    is Int -> n.toLong()
                    is Short -> n.toLong()
                    is Byte -> n.toLong()
                    is Double -> if (n.isFinite()) n.toLong() else throw RecipeExprException("int() 参数不是有限数字")
                    is Float -> n.toLong()
                    is String -> n.trim().toLongOrNull()
                        ?: n.trim().toDoubleOrNull()?.toLong()
                        ?: throw RecipeExprException("int() 参数不是数字")
                    else -> throw RecipeExprException("int() 参数不是数字")
                }
            }
            "floor" -> {
                arity(1)
                val n = number(0)
                if (n is Long) n else Math.floor(n.toDouble()).toLong()
            }
            "ceil" -> {
                arity(1)
                val n = number(0)
                if (n is Long) n else Math.ceil(n.toDouble()).toLong()
            }
            "round" -> {
                arity(1)
                val n = number(0)
                if (n is Long) n else Math.round(n.toDouble())
            }
            "len" -> {
                arity(1)
                when (val v = args[0]) {
                    null -> 0L
                    is String -> v.length.toLong()
                    is Collection<*> -> v.size.toLong()
                    is Map<*, *> -> v.size.toLong()
                    else -> toText(v).length.toLong()
                }
            }
            "lower" -> { arity(1); text(0).lowercase(Locale.ROOT) }
            "upper" -> { arity(1); text(0).uppercase(Locale.ROOT) }
            "trim" -> { arity(1); text(0).trim() }
            "contains" -> { arity(2); text(0).contains(text(1)) }
            "startsWith" -> { arity(2); text(0).startsWith(text(1)) }
            "endsWith" -> { arity(2); text(0).endsWith(text(1)) }
            "replace" -> { arity(3); text(0).replace(text(1), text(2)) }
            "split" -> {
                arity(2)
                val sep = text(1)
                if (sep.isEmpty()) throw RecipeExprException("split() 分隔符不能为空")
                text(0).split(sep)
            }
            "join" -> {
                arity(2)
                val list = args[0] as? List<*>
                    ?: throw RecipeExprException("join() 第 1 个参数必须是数组")
                val sep = text(1)
                list.joinToString(sep) { toText(it) }
            }
            "md5" -> { arity(1); digestHex("MD5", text(0)) }
            "sha1" -> { arity(1); digestHex("SHA-1", text(0)) }
            "sha256" -> { arity(1); digestHex("SHA-256", text(0)) }
            "hmac_md5" -> { arity(2); hmacHex("HmacMD5", text(0), text(1)) }
            "hmac_sha256" -> { arity(2); hmacHex("HmacSHA256", text(0), text(1)) }
            "base64" -> {
                arity(1)
                Base64.getEncoder().encodeToString(text(0).toByteArray(Charsets.UTF_8))
            }
            "base64url" -> {
                arity(1)
                Base64.getUrlEncoder().withoutPadding().encodeToString(text(0).toByteArray(Charsets.UTF_8))
            }
            "urlencode" -> { arity(1); percentEncode(text(0)) }
            "json" -> { arity(1); jsonStringify(args[0]) }
            else -> throw RecipeExprException("未知函数：$name")
        }
    }

    private fun digestHex(algorithm: String, value: String): String {
        val bytes = MessageDigest.getInstance(algorithm).digest(value.toByteArray(Charsets.UTF_8))
        return bytes.toHexLower()
    }

    private fun hmacHex(algorithm: String, value: String, key: String): String {
        val mac = Mac.getInstance(algorithm)
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), algorithm))
        return mac.doFinal(value.toByteArray(Charsets.UTF_8)).toHexLower()
    }

    private fun ByteArray.toHexLower(): String = joinToString("") { "%02x".format(it) }

    private fun toNumber(value: Any?): Number? = when (value) {
        is Number -> value
        is String -> value.trim().let { it.toLongOrNull() ?: it.toDoubleOrNull() }
        else -> null
    }

    /* ------------------------------------------------------------ 求值 */

    private fun evalNode(node: Node, ctx: ExprContext): Any? = when (node) {
        is Lit -> node.value
        is Root -> rootValue(node.name, ctx)
        is Field -> {
            val base = evalNode(node.base, ctx)
            when (base) {
                is Map<*, *> -> base[node.name]
                else -> null
            }
        }
        is Index -> {
            val base = evalNode(node.base, ctx)
            val key = evalNode(node.key, ctx)
            when (base) {
                is Map<*, *> -> base[key]
                is List<*> -> {
                    val index = toLongOrNull(key) ?: return null
                    if (index < 0 || index >= base.size) null else base[index.toInt()]
                }
                is String -> {
                    val index = toLongOrNull(key) ?: return null
                    if (index < 0 || index >= base.length) null else base[index.toInt()].toString()
                }
                else -> null
            }
        }
        is Unary -> when (node.op) {
            "!" -> !truthy(evalNode(node.operand, ctx))
            "-" -> {
                val value = evalNode(node.operand, ctx)
                when (value) {
                    is Long -> -value
                    is Int -> -value.toLong()
                    is Double -> -value
                    is Float -> -value.toDouble()
                    else -> throw RecipeExprException("一元 - 需要数字")
                }
            }
            else -> throw RecipeExprException("未知一元运算：${node.op}")
        }
        is Binary -> evalBinary(node, ctx)
        is Call -> {
            val args = node.args.map { evalNode(it, ctx) }
            callFunction(node.name, args)
        }
        is Group -> evalNode(node.inner, ctx)
    }

    private fun rootValue(name: String, ctx: ExprContext): Any? = when (name) {
        "$" -> ctx.response
        "vars" -> ctx.vars
        "cred" -> {
            ctx.usedCred = true
            ctx.cred
        }
        "env" -> ctx.env
        "http_status" -> ctx.httpStatus?.toLong()
        "body" -> ctx.body
        else -> throw RecipeExprException("未知变量：$name")
    }

    private fun evalBinary(node: Binary, ctx: ExprContext): Any? {
        when (node.op) {
            "&&" -> {
                if (!truthy(evalNode(node.left, ctx))) return false
                return truthy(evalNode(node.right, ctx))
            }
            "||" -> {
                if (truthy(evalNode(node.left, ctx))) return true
                return truthy(evalNode(node.right, ctx))
            }
        }
        val left = evalNode(node.left, ctx)
        val right = evalNode(node.right, ctx)
        return when (node.op) {
            "==" -> jsonEquals(left, right)
            "!=" -> !jsonEquals(left, right)
            ">" -> compareOrNull(left, right)?.let { it > 0 } ?: false
            ">=" -> compareOrNull(left, right)?.let { it >= 0 } ?: false
            "<" -> compareOrNull(left, right)?.let { it < 0 } ?: false
            "<=" -> compareOrNull(left, right)?.let { it <= 0 } ?: false
            "+" -> {
                if (left is Number && right is Number) {
                    if (left is Double || right is Double || left is Float || right is Float) {
                        left.toDouble() + right.toDouble()
                    } else {
                        left.toLong() + right.toLong()
                    }
                } else {
                    toText(left) + toText(right)
                }
            }
            "-", "*", "/", "%" -> {
                val a = toNumber(left) ?: throw RecipeExprException("$node.op 需要数字")
                val b = toNumber(right) ?: throw RecipeExprException("$node.op 需要数字")
                arithmetic(node.op, a, b)
            }
            else -> throw RecipeExprException("未知运算符：${node.op}")
        }
    }

    private fun arithmetic(op: String, a: Number, b: Number): Any {
        val integral = a !is Double && a !is Float && b !is Double && b !is Float
        return when (op) {
            "-" -> if (integral) a.toLong() - b.toLong() else a.toDouble() - b.toDouble()
            "*" -> if (integral) a.toLong() * b.toLong() else a.toDouble() * b.toDouble()
            "/" -> {
                if (b.toDouble() == 0.0) throw RecipeExprException("除数不能为 0")
                a.toDouble() / b.toDouble()
            }
            "%" -> {
                if (integral) {
                    val divisor = b.toLong()
                    if (divisor == 0L) throw RecipeExprException("除数不能为 0")
                    a.toLong() % divisor
                } else {
                    val divisor = b.toDouble()
                    if (divisor == 0.0) throw RecipeExprException("除数不能为 0")
                    a.toDouble() % divisor
                }
            }
            else -> throw RecipeExprException("未知运算符：$op")
        }
    }

    private fun compareOrNull(left: Any?, right: Any?): Int? = when {
        left is Number && right is Number -> {
            val a = numberAsDecimal(left) ?: return null
            val b = numberAsDecimal(right) ?: return null
            a.compareTo(b)
        }
        left is String && right is String -> left.compareTo(right)
        else -> null
    }

    /* ------------------------------------------------------------ 语法树与解析 */

    private sealed interface Node
    private data class Lit(val value: Any?) : Node
    private data class Root(val name: String) : Node
    private data class Field(val base: Node, val name: String) : Node
    private data class Index(val base: Node, val key: Node) : Node
    private data class Unary(val op: String, val operand: Node) : Node
    private data class Binary(val op: String, val left: Node, val right: Node) : Node
    private data class Call(val name: String, val args: List<Node>) : Node
    private data class Group(val inner: Node) : Node

    private enum class TokenType { NUMBER, STRING, IDENT, DOLLAR, DOT, LBRACKET, RBRACKET, LPAREN, RPAREN, COMMA, OP, EOF }
    private data class Token(val type: TokenType, val text: String, val pos: Int)

    private class Lexer(private val source: String) {
        private var index = 0

        fun tokenize(): List<Token> {
            if (source.length > MAX_EXPRESSION_LENGTH) throw RecipeExprException("表达式过长")
            val tokens = ArrayList<Token>()
            while (true) {
                skipWhitespace()
                if (index >= source.length) {
                    tokens += Token(TokenType.EOF, "", index)
                    return tokens
                }
                if (tokens.size > 512) throw RecipeExprException("表达式过于复杂")
                val pos = index
                val ch = source[index]
                when {
                    ch.isDigit() -> tokens += number(pos)
                    ch == '"' || ch == '\'' -> tokens += string(pos, ch)
                    ch.isLetter() || ch == '_' -> tokens += identifier(pos)
                    ch == '$' -> { tokens += Token(TokenType.DOLLAR, "$", pos); index++ }
                    ch == '.' -> { tokens += Token(TokenType.DOT, ".", pos); index++ }
                    ch == '[' -> { tokens += Token(TokenType.LBRACKET, "[", pos); index++ }
                    ch == ']' -> { tokens += Token(TokenType.RBRACKET, "]", pos); index++ }
                    ch == '(' -> { tokens += Token(TokenType.LPAREN, "(", pos); index++ }
                    ch == ')' -> { tokens += Token(TokenType.RPAREN, ")", pos); index++ }
                    ch == ',' -> { tokens += Token(TokenType.COMMA, ",", pos); index++ }
                    else -> tokens += operator(pos)
                }
            }
        }

        private fun skipWhitespace() {
            while (index < source.length && source[index].isWhitespace()) index++
        }

        private fun number(pos: Int): Token {
            val start = index
            while (index < source.length && source[index].isDigit()) index++
            if (index < source.length && source[index] == '.') {
                index++
                while (index < source.length && source[index].isDigit()) index++
            }
            val text = source.substring(start, index)
            if (text.startsWith(".") || text.endsWith(".")) throw RecipeExprException("数字格式不正确，位置 $pos")
            return Token(TokenType.NUMBER, text, pos)
        }

        private fun string(pos: Int, quote: Char): Token {
            index++
            val out = StringBuilder()
            while (index < source.length) {
                val ch = source[index++]
                if (ch == quote) return Token(TokenType.STRING, out.toString(), pos)
                if (ch == '\\') {
                    if (index >= source.length) throw RecipeExprException("字符串转义不完整，位置 $pos")
                    when (val escaped = source[index++]) {
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        '\\' -> out.append('\\')
                        '"' -> out.append('"')
                        '\'' -> out.append('\'')
                        'u' -> {
                            if (index + 4 > source.length) throw RecipeExprException("\\u 转义不完整，位置 $pos")
                            val hex = source.substring(index, index + 4)
                            val code = hex.toIntOrNull(16) ?: throw RecipeExprException("\\u 转义不合法，位置 $pos")
                            out.append(code.toChar())
                            index += 4
                        }
                        else -> out.append(escaped)
                    }
                } else {
                    out.append(ch)
                }
            }
            throw RecipeExprException("字符串没有闭合，位置 $pos")
        }

        private fun identifier(pos: Int): Token {
            val start = index
            while (index < source.length && (source[index].isLetterOrDigit() || source[index] == '_')) index++
            return Token(TokenType.IDENT, source.substring(start, index), pos)
        }

        private fun operator(pos: Int): Token {
            val two = source.substring(index, minOf(index + 2, source.length))
            if (two in setOf("==", "!=", ">=", "<=", "&&", "||")) {
                index += 2
                return Token(TokenType.OP, two, pos)
            }
            val ch = source[index]
            if (ch in "+-*/%><!") {
                index++
                return Token(TokenType.OP, ch.toString(), pos)
            }
            throw RecipeExprException("表达式里有不支持的字符 '$ch'（位置 $pos）")
        }
    }

    private class Parser(expression: String) {
        private val tokens: List<Token>
        private var pos = 0
        private var depth = 0

        init {
            if (expression.isBlank()) throw RecipeExprException("表达式为空")
            tokens = Lexer(expression.trim()).tokenize()
        }

        fun parse(): Node {
            val node = parseOr()
            if (peek().type != TokenType.EOF) {
                throw RecipeExprException("表达式末尾有多余内容（位置 ${peek().pos}）")
            }
            return node
        }

        private fun peek(): Token = tokens[pos]

        private fun advance(): Token = tokens[pos++]

        private fun expect(type: TokenType, what: String): Token {
            if (peek().type != type) throw RecipeExprException("此处需要 $what（位置 ${peek().pos}）")
            return advance()
        }

        private fun nested(block: () -> Node): Node {
            depth++
            if (depth > 48) throw RecipeExprException("括号嵌套过深")
            try {
                return block()
            } finally {
                depth--
            }
        }

        private fun parseOr(): Node {
            var left = parseAnd()
            while (peek().type == TokenType.OP && peek().text == "||") {
                advance()
                left = Binary("||", left, parseAnd())
            }
            return left
        }

        private fun parseAnd(): Node {
            var left = parseEquality()
            while (peek().type == TokenType.OP && peek().text == "&&") {
                advance()
                left = Binary("&&", left, parseEquality())
            }
            return left
        }

        private fun parseEquality(): Node {
            var left = parseCompare()
            while (peek().type == TokenType.OP && (peek().text == "==" || peek().text == "!=")) {
                val op = advance().text
                left = Binary(op, left, parseCompare())
            }
            return left
        }

        private fun parseCompare(): Node {
            var left = parseAdd()
            while (peek().type == TokenType.OP && peek().text in setOf("<", "<=", ">", ">=")) {
                val op = advance().text
                left = Binary(op, left, parseAdd())
            }
            return left
        }

        private fun parseAdd(): Node {
            var left = parseMul()
            while (peek().type == TokenType.OP && (peek().text == "+" || peek().text == "-")) {
                val op = advance().text
                left = Binary(op, left, parseMul())
            }
            return left
        }

        private fun parseMul(): Node {
            var left = parseUnary()
            while (peek().type == TokenType.OP && peek().text in setOf("*", "/", "%")) {
                val op = advance().text
                left = Binary(op, left, parseUnary())
            }
            return left
        }

        private fun parseUnary(): Node {
            if (peek().type == TokenType.OP && (peek().text == "!" || peek().text == "-")) {
                val op = advance().text
                return Unary(op, nested { parseUnary() })
            }
            return parsePostfix()
        }

        private fun parsePostfix(): Node {
            var node = parsePrimary()
            while (true) {
                when (peek().type) {
                    TokenType.DOT -> {
                        advance()
                        val name = expect(TokenType.IDENT, "字段名").text
                        node = Field(node, name)
                    }
                    TokenType.LBRACKET -> {
                        advance()
                        val key = nested { parseOr() }
                        expect(TokenType.RBRACKET, "]")
                        node = Index(node, key)
                    }
                    else -> return node
                }
            }
        }

        private fun parsePrimary(): Node = nested {
            val token = peek()
            when (token.type) {
                TokenType.NUMBER -> {
                    advance()
                    val value = if (token.text.contains('.')) {
                        token.text.toDoubleOrNull() ?: throw RecipeExprException("数字不合法：${token.text}")
                    } else {
                        token.text.toLongOrNull() ?: throw RecipeExprException("数字过大：${token.text}")
                    }
                    Lit(value)
                }
                TokenType.STRING -> {
                    advance()
                    Lit(token.text)
                }
                TokenType.DOLLAR -> {
                    advance()
                    Root("$")
                }
                TokenType.LPAREN -> {
                    advance()
                    val inner = parseOr()
                    expect(TokenType.RPAREN, ")")
                    Group(inner)
                }
                TokenType.IDENT -> {
                    advance()
                    when (token.text) {
                        "true" -> Lit(true)
                        "false" -> Lit(false)
                        "null" -> Lit(null)
                        else -> {
                            if (peek().type == TokenType.LPAREN) {
                                advance()
                                if (token.text !in FUNCTIONS) throw RecipeExprException("未知函数：${token.text}")
                                val args = ArrayList<Node>()
                                if (peek().type != TokenType.RPAREN) {
                                    args += parseOr()
                                    while (peek().type == TokenType.COMMA) {
                                        advance()
                                        args += parseOr()
                                    }
                                }
                                expect(TokenType.RPAREN, ")")
                                val expected = FUNCTION_ARITY.getValue(token.text)
                                if (args.size !in expected) {
                                    throw RecipeExprException("${token.text}() 参数个数不对：期望 ${expected.first} 个，实际 ${args.size}")
                                }
                                Call(token.text, args)
                            } else if (token.text in ROOT_NAMES) {
                                Root(token.text)
                            } else {
                                throw RecipeExprException("未知标识符：${token.text}（位置 ${token.pos}）")
                            }
                        }
                    }
                }
                else -> throw RecipeExprException("表达式此处不完整（位置 ${token.pos}）")
            }
        }
    }
}
