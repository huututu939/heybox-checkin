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
