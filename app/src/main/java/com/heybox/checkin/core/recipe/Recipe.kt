package com.heybox.checkin.core.recipe

import com.heybox.checkin.data.FailureKind

internal const val RECIPE_SCHEMA = "heybox-recipe/1"
internal const val MAX_RECIPE_YAML_BYTES = 256 * 1024
internal const val MAX_RECIPE_STEPS = 20

/** 配方校验失败。`field` 是出错字段路径（如 `steps[1].path`），便于 Agent 精准修正。 */
internal class RecipeValidationException(val field: String, message: String) :
    Exception(if (field.isEmpty()) message else "$field：$message")

internal data class CredentialSpec(
    val cookies: List<String> = emptyList(),
    val secrets: List<String> = emptyList(),
) {
    val allKeys: List<String> get() = cookies + secrets

    fun isCookie(key: String): Boolean = key in cookies
    fun isSecret(key: String): Boolean = key in secrets
}

/** 步骤请求体：`content` 为归一化后的 YAML/JSON 值（text 是 String，form 是 Map<String,String>，json 是任意 JSON 结构）。 */
internal data class BodySpec(val type: String, val content: Any?)

internal data class JsonExpect(val path: String, val value: Any?)

internal data class ExpectSpec(
    val http: Int? = null,
    val json: List<JsonExpect> = emptyList(),
)

internal data class RecipeStep(
    val name: String,
    val method: String,
    val path: String,
    val headers: Map<String, String> = emptyMap(),
    val query: Map<String, String> = emptyMap(),
    val body: BodySpec? = null,
    val condition: String? = null,
    val expect: ExpectSpec = ExpectSpec(),
    val save: Map<String, String> = emptyMap(),
    val saveCredential: Map<String, String> = emptyMap(),
)

internal data class ConditionSpec(
    /** true = 所有条件都成立；false = 任一条件成立。 */
    val all: Boolean,
    val expressions: List<String>,
)

internal data class RewardRule(
    val key: String,
    val label: String,
    val unit: String,
    val from: String,
)

internal data class FailureRule(
    val whenExpr: String,
    val kind: FailureKind,
    val message: String,
    val already: Boolean,
)

internal data class Recipe(
    val id: String,
    val name: String,
    val baseUrl: String,
    val note: String? = null,
    val credential: CredentialSpec = CredentialSpec(),
    val steps: List<RecipeStep>,
    val success: ConditionSpec,
    val rewards: List<RewardRule> = emptyList(),
    val failures: List<FailureRule> = emptyList(),
    val summary: String? = null,
    val balanceFrom: String? = null,
) {
    /** scheme://host:port 归一小写；与 baseUrl 同源判断用。 */
    val origin: String get() = NetworkGuard.originOf(baseUrl) ?: ""

    /** 相对 path 拼到 baseUrl 后面；绝对 URL 原样返回（同源守卫另行检查）。 */
    fun resolveUrl(path: String): String = resolveUrl(baseUrl, path)

    companion object {
        fun resolveUrl(baseUrl: String, path: String): String {
            val trimmed = path.trim()
            return if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                trimmed
            } else {
                baseUrl.trimEnd('/') + "/" + trimmed.trimStart('/')
            }
        }
    }
}

/**
 * 第一次执行前必须由用户填写的凭据键。
 *
 * 配方步骤可以通过 `save_credential` 写回声明的键；带 `save_credential` 的步骤通常是登录或刷新，
 * 同源响应顺带 Set-Cookie 的声明 Cookie 也算这一步产出。只要某个键在被请求/表达式用到之前
 * 已经有步骤能产出它，就可以在填写页留空。从未被产出的键（纯 Cookie 配方、签名 secret 等）
 * 仍然必须初始填写。
 */
internal fun Recipe.initiallyRequiredCredentialKeys(): List<String> {
    val declared = credential.allKeys.toSet()
    if (declared.isEmpty()) return emptyList()
    val cookieKeys = credential.cookies.toSet()
    val firstUsed = mutableMapOf<String, Int>()
    val explicitProduce = mutableMapOf<String, Int>()
    var cookieProducerStep: Int? = null

    fun markUsed(keys: Set<String>, index: Int) {
        for (key in keys) {
            if (key in declared && key !in firstUsed) firstUsed[key] = index
        }
    }

    steps.forEachIndexed { index, step ->
        markUsed(step.referencedCredentialKeys(declared), index)
        for (key in step.saveCredential.keys) {
            if (key in declared && key !in explicitProduce) explicitProduce[key] = index
        }
        if (step.saveCredential.keys.any { it in cookieKeys } && cookieProducerStep == null) {
            cookieProducerStep = index
        }
    }
    markUsed(finalReferencedCredentialKeys(declared), steps.size)

    val firstAttach = steps.indexOfFirst { attachesCookies(it) }.takeIf { it >= 0 }

    return credential.allKeys.filter { key ->
        val shared = if (key in cookieKeys) cookieProducerStep else null
        val produced = listOfNotNull(explicitProduce[key], shared).minOrNull()
        when {
            produced == null -> true
            firstUsed[key]?.let { it <= produced } == true -> true
            key in cookieKeys && firstAttach != null && firstAttach < produced -> true
            else -> false
        }
    }
}

/** 这一步所有表达式/模板里引用到的凭据键（含 if 条件）。 */
private fun RecipeStep.referencedCredentialKeys(declared: Set<String>): Set<String> {
    val out = LinkedHashSet<String>()
    condition?.let { out += Expr.credentialRefs(it, declared) }
    out += requestCredentialKeys(declared)
    for (expr in save.values) out += Expr.credentialRefs(expr, declared)
    for (expr in saveCredential.values) out += Expr.credentialRefs(expr, declared)
    return out
}

/** 构造这次请求会直接引用到的凭据键（path / query / headers / body）。 */
internal fun RecipeStep.requestCredentialKeys(declared: Set<String>): Set<String> {
    val out = LinkedHashSet<String>()
    out += Expr.credentialRefsInTemplate(path, declared)
    for (value in query.values) out += Expr.credentialRefsInTemplate(value, declared)
    for (value in headers.values) out += Expr.credentialRefsInTemplate(value, declared)
    body?.let { out += it.referencedCredentialKeys(declared) }
    return out
}

private fun BodySpec.referencedCredentialKeys(declared: Set<String>): Set<String> {
    val out = LinkedHashSet<String>()
    fun walk(value: Any?) {
        when (value) {
            is String -> out += Expr.credentialRefsInTemplate(value, declared)
            is Map<*, *> -> value.values.forEach(::walk)
            is List<*> -> value.forEach(::walk)
        }
    }
    walk(content)
    return out
}

private fun Recipe.finalReferencedCredentialKeys(declared: Set<String>): Set<String> {
    val out = LinkedHashSet<String>()
    success.expressions.forEach { out += Expr.credentialRefs(it, declared) }
    rewards.forEach { out += Expr.credentialRefs(it.from, declared) }
    failures.forEach {
        out += Expr.credentialRefs(it.whenExpr, declared)
        out += Expr.credentialRefsInTemplate(it.message, declared)
    }
    summary?.let { out += Expr.credentialRefsInTemplate(it, declared) }
    balanceFrom?.let { out += Expr.credentialRefs(it, declared) }
    return out
}

/** 这一步的请求是否同源；只有同源请求才会自动附带声明的 Cookie。 */
private fun Recipe.attachesCookies(step: RecipeStep): Boolean {
    val path = step.path.trim()
    if (!path.startsWith("http://", ignoreCase = true) && !path.startsWith("https://", ignoreCase = true)) return true
    if ("{{" in path || "}}" in path) return true
    return NetworkGuard.sameOrigin(baseUrl, path)
}
