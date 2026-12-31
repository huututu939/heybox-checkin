package com.heybox.checkin.core.recipe

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.HttpStatusException
import com.heybox.checkin.core.PlatformHttpException
import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.RunTimeoutException
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.HttpTransport
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.FailureKind
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import java.net.InetAddress
import java.util.LinkedHashMap

internal data class RecipeStepOutcome(
    val name: String,
    val method: String,
    val url: String,
    val httpStatus: Int?,
    val ok: Boolean,
    val skipped: Boolean = false,
    val savedKeys: List<String> = emptyList(),
    val note: String? = null,
)

internal data class RecipeResult(
    val success: Boolean,
    val summary: String,
    val rewards: Map<String, Long> = emptyMap(),
    val balance: Long? = null,
    val steps: List<RecipeStepOutcome> = emptyList(),
    /** 声明过的 Cookie 有变化时返回完整的新 Cookie 集合；没变化为 null。 */
    val refreshedCookies: Map<String, String>? = null,
    /** 声明过的 secret 有变化时返回完整的新 secret 集合；没变化为 null。 */
    val refreshedSecrets: Map<String, String>? = null,
    val error: String? = null,
    val errorKind: FailureKind? = null,
    val sessionExpired: Boolean = false,
)

/**
 * 配方执行器。
 *
 * 按步骤顺序执行，支持条件、HTTP/JSON 断言、save、同源 Set-Cookie 写回、
 * 显式 save_credential 写回、失败映射（`as: already` 视为正常结果）。
 */
internal object RecipeEngine {

    fun run(
        recipe: Recipe,
        credentials: Map<String, String>,
        transport: Transport = HttpTransport,
        allowHttpDomains: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis(),
        slot: Long = 0L,
        userAgent: String? = null,
        totalTimeoutMs: Long? = null,
        resolve: (String) -> List<InetAddress> = NetworkGuard::defaultResolve,
    ): RecipeResult = AppLog.withRuntimeSecrets(credentials.values.toList()) {
        Runner(
            recipe = recipe,
            initialCredentials = credentials,
            transport = transport,
            allowHttpDomains = allowHttpDomains,
            nowMs = nowMs,
            slot = slot,
            userAgent = userAgent,
            totalTimeoutMs = totalTimeoutMs,
            resolve = resolve,
        ).run()
    }

    private class Runner(
        private val recipe: Recipe,
        initialCredentials: Map<String, String>,
        private val transport: Transport,
        private val allowHttpDomains: Set<String>,
        nowMs: Long,
        slot: Long,
        userAgent: String?,
        private val totalTimeoutMs: Long?,
        private val resolve: (String) -> List<InetAddress>,
    ) {
        private val startedAt = System.currentTimeMillis()
        private val creds = initialCredentials.toMutableMap()
        private val vars = mutableMapOf<String, Any?>()
        private val env = Expr.buildEnv(nowMs, slot, userAgent)
        private val declaredCredentials = recipe.credential.allKeys.toSet()
        private val steps = mutableListOf<RecipeStepOutcome>()
        private var cookiesChanged = false
        private var secretsChanged = false
        private var lastCtx: ExprContext? = null

        fun run(): RecipeResult {
            val missing = recipe.initiallyRequiredCredentialKeys().filter { initialMissing(it) }
            if (missing.isNotEmpty()) {
                return failureResult(
                    message = "缺少凭据：${missing.joinToString("、")}",
                    kind = FailureKind.OTHER,
                )
            }
            for (step in recipe.steps) {
                if (isExpired()) return timeoutFailure()
                val buildCtx = ExprContext(vars = vars, cred = creds, env = env)

                val condition = step.condition
                if (condition != null) {
                    val proceed = try {
                        Expr.truthy(Expr.eval(condition, buildCtx))
                    } catch (e: RecipeExprException) {
                        return stepFailure(step, "", null, "if 表达式错误：${e.message}", FailureKind.OTHER)
                    }
                    if (!proceed) {
                        steps += RecipeStepOutcome(
                            name = step.name,
                            method = step.method,
                            url = "",
                            httpStatus = null,
                            ok = true,
                            skipped = true,
                        )
                        continue
                    }
                }

                val missingNow = recipe.credential.allKeys.filter { key ->
                    key in step.requestCredentialKeys(declaredCredentials) && initialMissing(key)
                }
                if (missingNow.isNotEmpty()) {
                    return failureResult(
                        message = "缺少凭据：${missingNow.joinToString("、")}",
                        kind = FailureKind.OTHER,
                    )
                }

                val urlText = try {
                    recipe.resolveUrl(Expr.render(step.path, buildCtx))
                } catch (e: RecipeExprException) {
                    return stepFailure(step, "", null, "path 模板错误：${e.message}", FailureKind.OTHER)
                }
                val queryPairs = ArrayList<Pair<String, String>>()
                for ((key, value) in step.query) {
                    val rendered = try {
                        Expr.render(value, buildCtx)
                    } catch (e: RecipeExprException) {
                        return stepFailure(step, urlText, null, "query 模板错误：${e.message}", FailureKind.OTHER)
                    }
                    queryPairs += key to rendered
                }
                val fullUrl = if (queryPairs.isEmpty()) {
                    urlText
                } else {
                    val separator = if ('?' in urlText) "&" else "?"
                    urlText + separator + queryPairs.joinToString("&") { (key, value) ->
                        Expr.percentEncode(key) + "=" + Expr.percentEncode(value)
                    }
                }
                val displayUrl = displayUrl(fullUrl)

                val headers = LinkedHashMap<String, String>()
                try {
                    for ((key, value) in step.headers) headers[key] = Expr.render(value, buildCtx)
                } catch (e: RecipeExprException) {
                    return stepFailure(step, displayUrl, null, "headers 模板错误：${e.message}", FailureKind.OTHER)
                }
                val bodyPair = try {
                    step.body?.let { renderBody(it, buildCtx) }
                } catch (e: RecipeExprException) {
                    return stepFailure(step, displayUrl, null, "body 模板错误：${e.message}", FailureKind.OTHER)
                }

                if (buildCtx.usedCred && !NetworkGuard.sameOrigin(recipe.baseUrl, fullUrl)) {
                    return stepFailure(
                        step,
                        displayUrl,
                        null,
                        "cred.* 只能用于 baseUrl 同源请求",
                        FailureKind.OTHER,
                    )
                }
                try {
                    NetworkGuard.checkUrl(fullUrl, allowHttpDomains, resolve)
                } catch (e: NetworkGuard.BlockedException) {
                    return stepFailure(step, displayUrl, null, e.message ?: "地址被拒绝", FailureKind.OTHER)
                }

                val sameOrigin = NetworkGuard.sameOrigin(recipe.baseUrl, fullUrl)
                val hasUserAgent = headers.keys.any { it.equals("User-Agent", ignoreCase = true) }
                val envUa = env["ua"] as? String
                if (!hasUserAgent && !envUa.isNullOrBlank()) headers["User-Agent"] = envUa
                if (sameOrigin && recipe.credential.cookies.isNotEmpty()) {
                    val pairs = recipe.credential.cookies.mapNotNull { key ->
                        creds[key]?.takeIf { it.isNotEmpty() }?.let { "$key=$it" }
                    }
                    if (pairs.isNotEmpty()) {
                        headers.keys.removeAll { it.equals("Cookie", ignoreCase = true) }
                        headers["Cookie"] = pairs.joinToString("; ")
                    }
                }
                val contentType = bodyPair?.second
                if (contentType != null && headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                    headers["Content-Type"] = contentType
                }

                if (isExpired()) return timeoutFailure()
                val remaining = totalTimeoutMs?.let { it - elapsed() }
                if (remaining != null && remaining <= 0) return timeoutFailure()
                val request = PreparedRequest(
                    url = fullUrl,
                    headers = headers,
                    body = bodyPair?.first?.takeIf { step.method != "GET" },
                    method = step.method,
                    connectTimeoutMs = remaining?.let { minOf(10_000L, it).toInt().coerceAtLeast(1) } ?: 10_000,
                    readTimeoutMs = remaining?.let { minOf(20_000L, it).toInt().coerceAtLeast(1) } ?: 20_000,
                )

                var status: Int? = null
                var bodyText = ""
                var responseHeaders: Map<String, List<String>> = emptyMap()
                try {
                    val response = transport.executeWithHeaders(request)
                    status = response.status
                    bodyText = response.body
                    responseHeaders = response.headers
                } catch (e: Exception) {
                    if (e is RunTimeoutException) throw e
                    if (e is HttpStatusException) {
                        status = e.status
                        bodyText = when (e) {
                            is HeyboxHttpException -> e.body
                            is PlatformHttpException -> e.body
                            else -> ""
                        }
                        responseHeaders = (e as? HeyboxHttpException)?.responseHeaders ?: emptyMap()
                    } else if (e is IOException) {
                        return stepFailure(step, displayUrl, null, safeMessage(e), FailureKind.NETWORK)
                    } else {
                        return stepFailure(step, displayUrl, null, safeMessage(e), FailureKind.OTHER)
                    }
                }

                if (sameOrigin) applySetCookies(responseHeaders)
                val parsed = parseJson(bodyText)
                val respCtx = ExprContext(
                    response = parsed.value,
                    vars = vars,
                    cred = creds,
                    env = env,
                    httpStatus = status,
                    body = bodyText,
                )

                val expectationError = checkExpectations(step.expect, status, parsed)
                if (expectationError != null) {
                    return resolveStepFailure(step, displayUrl, status, respCtx, expectationError)
                }

                val savedKeys = ArrayList<String>()
                for ((key, expression) in step.save) {
                    val value = try {
                        Expr.eval(expression, respCtx)
                    } catch (e: RecipeExprException) {
                        return stepFailure(step, displayUrl, status, "save.$key 求值失败：${e.message}", FailureKind.OTHER)
                    }
                    vars[key] = value
                    savedKeys += key
                }
                for ((key, expression) in step.saveCredential) {
                    val raw = try {
                        Expr.eval(expression, respCtx)
                    } catch (e: RecipeExprException) {
                        return stepFailure(
                            step, displayUrl, status, "save_credential.$key 求值失败：${e.message}", FailureKind.OTHER,
                        )
                    }
                    if (raw == null) {
                        return stepFailure(
                            step, displayUrl, status, "save_credential.$key 结果为空，已放弃写回", FailureKind.OTHER,
                        )
                    }
                    val value = Expr.toText(raw)
                    if (credentialValue(key) != value) {
                        creds[key] = value
                        if (recipe.credential.isCookie(key)) cookiesChanged = true else secretsChanged = true
                    }
                    savedKeys += key
                }
                steps += RecipeStepOutcome(
                    name = step.name,
                    method = step.method,
                    url = displayUrl,
                    httpStatus = status,
                    ok = true,
                    savedKeys = savedKeys,
                )
                lastCtx = respCtx
            }

            val ctx = lastCtx ?: ExprContext(vars = vars, cred = creds, env = env)
            val conditionOk = try {
                val results = recipe.success.expressions.map { Expr.truthy(Expr.eval(it, ctx)) }
                if (recipe.success.all) results.all { it } else results.any { it }
            } catch (e: RecipeExprException) {
                return failureResult("成功条件表达式错误：${e.message}", FailureKind.OTHER, ctx.httpStatus)
            }
            if (!conditionOk) {
                val rule = matchFailureRule(ctx)
                if (rule != null) {
                    val message = renderRuleMessage(rule, ctx)
                    if (rule.already) {
                        steps += RecipeStepOutcome("", "", "", ctx.httpStatus, ok = true, note = message)
                        return successResult(message, emptyMap(), null)
                    }
                    return failureResult(
                        message,
                        rule.kind,
                        ctx.httpStatus,
                        sessionExpired = rule.kind == FailureKind.SESSION,
                    )
                }
                val kind = defaultKindForStatus(ctx.httpStatus)
                return failureResult("成功条件不满足", kind, ctx.httpStatus, sessionExpired = kind == FailureKind.SESSION)
            }
            return completeSuccess(ctx)
        }

        private fun initialMissing(key: String): Boolean = creds[key].isNullOrBlank()

        private fun credentialValue(key: String): String = creds[key].orEmpty()

        private fun completeSuccess(ctx: ExprContext, overrideSummary: String? = null): RecipeResult {
            val rewards = LinkedHashMap<String, Long>()
            for (rule in recipe.rewards) {
                val raw = try {
                    Expr.eval(rule.from, ctx)
                } catch (e: RecipeExprException) {
                    return failureResult("奖励表达式错误：${rule.key}：${e.message}", FailureKind.OTHER, ctx.httpStatus)
                }
                if (raw == null) continue
                val value = Expr.toLongOrNull(raw)
                    ?: return failureResult("奖励 ${rule.key} 不是数字", FailureKind.OTHER, ctx.httpStatus)
                rewards[rule.key] = value
            }
            val balance = recipe.balanceFrom?.let { expression ->
                val raw = try {
                    Expr.eval(expression, ctx)
                } catch (e: RecipeExprException) {
                    return failureResult("余额表达式错误：${e.message}", FailureKind.OTHER, ctx.httpStatus)
                }
                if (raw == null) null else Expr.toLongOrNull(raw)
                    ?: return failureResult("余额表达式结果不是数字", FailureKind.OTHER, ctx.httpStatus)
            }
            val summary = overrideSummary ?: run {
                val template = recipe.summary
                if (template == null) {
                    "完成"
                } else {
                    try {
                        Expr.render(template, ctx)
                    } catch (e: RecipeExprException) {
                        return failureResult("摘要模板错误：${e.message}", FailureKind.OTHER, ctx.httpStatus)
                    }
                }
            }.ifBlank { "完成" }
            return successResult(summary, rewards, balance)
        }

        private fun checkExpectations(expect: ExpectSpec, status: Int?, parsed: JsonParse) : String? {
            if (expect.http != null) {
                if (status != expect.http) {
                    return "HTTP 期望 ${expect.http}，实际 ${status ?: "无响应"}"
                }
            } else if (status == null || status !in 200..299) {
                return "HTTP 状态异常：${status ?: "无响应"}"
            }
            if (expect.json.isNotEmpty()) {
                if (!parsed.valid) return "响应不是合法 JSON"
                for (item in expect.json) {
                    val found = lookupJsonPath(parsed.value, item.path)
                    if (!found.found || !Expr.jsonEquals(found.value, item.value)) {
                        return "响应字段 ${item.path} 不符合期望"
                    }
                }
            }
            return null
        }

        private fun resolveStepFailure(
            step: RecipeStep,
            displayUrl: String,
            status: Int?,
            ctx: ExprContext,
            defaultMessage: String,
        ): RecipeResult {
            val rule = matchFailureRule(ctx)
            if (rule != null) {
                val message = renderRuleMessage(rule, ctx)
                if (rule.already) {
                    steps += RecipeStepOutcome(step.name, step.method, displayUrl, status, ok = true, note = message)
                    return successResult(message, emptyMap(), null)
                }
                steps += RecipeStepOutcome(step.name, step.method, displayUrl, status, ok = false, note = message)
                return failureResult(
                    message,
                    rule.kind,
                    status,
                    sessionExpired = rule.kind == FailureKind.SESSION,
                )
            }
            val kind = defaultKindForStatus(status)
            steps += RecipeStepOutcome(step.name, step.method, displayUrl, status, ok = false, note = defaultMessage)
            return failureResult(defaultMessage, kind, status, sessionExpired = kind == FailureKind.SESSION)
        }

        private fun matchFailureRule(ctx: ExprContext): FailureRule? {
            for (rule in recipe.failures) {
                val matched = try {
                    Expr.truthy(Expr.eval(rule.whenExpr, ctx))
                } catch (e: Exception) {
                    false
                }
                if (matched) return rule
            }
            return null
        }

        private fun renderRuleMessage(rule: FailureRule, ctx: ExprContext): String = try {
            Expr.render(rule.message, ctx)
        } catch (e: RecipeExprException) {
            rule.message
        }

        private fun successResult(summary: String, rewards: Map<String, Long>, balance: Long?): RecipeResult {
            val cookies = if (cookiesChanged) {
                recipe.credential.cookies.associateWith { creds[it].orEmpty() }
            } else {
                null
            }
            val secrets = if (secretsChanged) {
                recipe.credential.secrets.associateWith { creds[it].orEmpty() }
            } else {
                null
            }
            return RecipeResult(
                success = true,
                summary = summary,
                rewards = rewards,
                balance = balance,
                steps = steps.toList(),
                refreshedCookies = cookies,
                refreshedSecrets = secrets,
            )
        }

        private fun failureResult(
            message: String,
            kind: FailureKind,
            status: Int? = null,
            sessionExpired: Boolean = kind == FailureKind.SESSION,
        ): RecipeResult {
            val safe = AppLog.redact(message.lineSequence().firstOrNull()?.take(160) ?: "执行失败")
            val cookies = if (cookiesChanged) {
                recipe.credential.cookies.associateWith { creds[it].orEmpty() }
            } else {
                null
            }
            val secrets = if (secretsChanged) {
                recipe.credential.secrets.associateWith { creds[it].orEmpty() }
            } else {
                null
            }
            return RecipeResult(
                success = false,
                summary = safe,
                steps = steps.toList(),
                refreshedCookies = cookies,
                refreshedSecrets = secrets,
                error = safe,
                errorKind = kind,
                sessionExpired = sessionExpired,
            )
        }

        private fun stepFailure(
            step: RecipeStep,
            displayUrl: String,
            status: Int?,
            message: String,
            kind: FailureKind,
        ): RecipeResult {
            val safe = AppLog.redact(message.lineSequence().firstOrNull()?.take(160) ?: "执行失败")
            steps += RecipeStepOutcome(step.name, step.method, displayUrl, status, ok = false, note = safe)
            return failureResult(safe, kind, status)
        }

        private fun timeoutFailure(): RecipeResult =
            failureResult("执行超时", FailureKind.NETWORK)

        private fun elapsed(): Long = System.currentTimeMillis() - startedAt

        private fun isExpired(): Boolean = totalTimeoutMs != null && elapsed() >= totalTimeoutMs

        private fun applySetCookies(headers: Map<String, List<String>>) {
            if (recipe.credential.cookies.isEmpty()) return
            val lines = headers.entries
                .filter { it.key.equals("set-cookie", ignoreCase = true) }
                .flatMap { it.value }
            for (line in lines) {
                val first = line.substringBefore(';').trim()
                val eq = first.indexOf('=')
                if (eq <= 0) continue
                val name = first.substring(0, eq).trim()
                val value = first.substring(eq + 1).trim()
                if (name in recipe.credential.cookies && value.isNotEmpty() && creds[name] != value) {
                    creds[name] = value
                    cookiesChanged = true
                }
            }
        }

        private fun safeMessage(error: Throwable): String {
            val first = error.message?.lineSequence()?.firstOrNull()?.take(120)
            return AppLog.redact(first?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName)
        }

        private fun displayUrl(url: String): String {
            val plain = url.substringBefore('?')
            return AppLog.redact(plain)
        }
    }

    /* ------------------------------------------------------------ 请求体与 JSON */

    private fun renderBody(spec: BodySpec, ctx: ExprContext): Pair<String, String?> = when (spec.type) {
        "text" -> Expr.render(spec.content as String, ctx) to null
        "form" -> {
            @Suppress("UNCHECKED_CAST")
            val fields = spec.content as? Map<String, String> ?: emptyMap()
            val body = fields.entries.joinToString("&") { (key, value) ->
                Expr.percentEncode(key) + "=" + Expr.percentEncode(Expr.render(value, ctx))
            }
            body to "application/x-www-form-urlencoded"
        }
        "json" -> Expr.jsonStringify(renderJsonValue(spec.content, ctx)) to "application/json"
        else -> throw RecipeExprException("未知 body 类型：${spec.type}")
    }

    private fun renderJsonValue(value: Any?, ctx: ExprContext): Any? = when (value) {
        is String -> Expr.render(value, ctx)
        is Map<*, *> -> {
            val out = LinkedHashMap<String, Any?>()
            for ((key, item) in value) {
                out[key as String] = renderJsonValue(item, ctx)
            }
            out
        }
        is List<*> -> value.map { renderJsonValue(it, ctx) }
        else -> value
    }

    private data class JsonParse(val valid: Boolean, val value: Any?)

    private fun parseJson(body: String): JsonParse {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return JsonParse(false, null)
        return try {
            val parsed = JSONTokener(body).nextValue()
            JsonParse(true, normalizeJson(parsed))
        } catch (e: Exception) {
            JsonParse(false, null)
        }
    }

    private fun normalizeJson(raw: Any?): Any? {
        if (raw == null || raw === JSONObject.NULL) return null
        return when (raw) {
            is JSONObject -> {
                val out = LinkedHashMap<String, Any?>()
                val keys = raw.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    out[key] = normalizeJson(raw.opt(key))
                }
                out
            }
            is JSONArray -> (0 until raw.length()).map { normalizeJson(raw.opt(it)) }
            is Number -> normalizeNumber(raw)
            else -> raw
        }
    }

    private fun normalizeNumber(number: Number): Any = when (number) {
        is Long -> number
        is Int -> number.toLong()
        is Short -> number.toLong()
        is Byte -> number.toLong()
        is BigInteger -> runCatching { number.toLong() }.getOrElse { number.toDouble() }
        is BigDecimal -> runCatching { number.longValueExact() }.getOrElse { number.toDouble() }
        is Float -> normalizeDouble(number.toDouble())
        is Double -> normalizeDouble(number)
        else -> runCatching { number.toString().toLong() }.getOrElse { number.toDouble() }
    }

    private fun normalizeDouble(value: Double): Any =
        if (value.isFinite() && value == Math.floor(value) && kotlin.math.abs(value) <= 9e15) {
            value.toLong()
        } else {
            value
        }

    private data class PathLookup(val found: Boolean, val value: Any?)

    private val SEGMENT_PATTERN = Regex("^([^\\[\\]]*)(?:\\[(\\d+)])?$")

    private fun lookupJsonPath(root: Any?, path: String): PathLookup {
        var current: Any? = root
        for (segment in path.trim().split('.')) {
            val match = SEGMENT_PATTERN.matchEntire(segment)
                ?: return PathLookup(false, null)
            val field = match.groupValues[1]
            val indexText = match.groupValues[2]
            if (field.isNotEmpty()) {
                val map = current as? Map<*, *> ?: return PathLookup(false, null)
                if (!map.containsKey(field)) return PathLookup(false, null)
                current = map[field]
            }
            if (indexText.isNotEmpty()) {
                val list = current as? List<*> ?: return PathLookup(false, null)
                val index = indexText.toIntOrNull() ?: return PathLookup(false, null)
                if (index !in list.indices) return PathLookup(false, null)
                current = list[index]
            }
        }
        return PathLookup(true, current)
    }

    private fun defaultKindForStatus(status: Int?): FailureKind = when (status) {
        401, 403 -> FailureKind.SESSION
        429 -> FailureKind.RATE_LIMIT
        in 500..599 -> FailureKind.SERVER
        else -> FailureKind.OTHER
    }
}
