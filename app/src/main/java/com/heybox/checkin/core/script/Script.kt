package com.heybox.checkin.core.script

import com.heybox.checkin.core.recipe.CredentialSpec

internal const val SCRIPT_SCHEMA = "heybox-script/1"
internal const val MAX_SCRIPT_YAML_BYTES = 256 * 1024
internal const val MAX_SCRIPT_SOURCE_BYTES = 128 * 1024
internal const val BUILTIN_SCRIPT_ID_PREFIX = "builtin-"
internal const val SCRIPT_DEFAULT_TIMEOUT_MS = 60_000L
internal const val SCRIPT_MIN_TIMEOUT_MS = 1_000L
internal const val SCRIPT_MAX_TIMEOUT_MS = 60_000L

/** 脚本 YAML 校验失败；[field] 是出错字段路径，方便 UI / Agent 精准提示。 */
internal class ScriptValidationException(
    val field: String,
    message: String,
) : Exception(if (field.isEmpty()) message else "$field：$message")

/**
 * 一份脚本定义（PoC / 接入骨架）。
 *
 * 脚本与配方共享 `Platform.CUSTOM` 的 20 个槽位和 id 命名空间；内置脚本 id 用
 * [BUILTIN_SCRIPT_ID_PREFIX] 保留前缀，用户导入的脚本不能占用。脚本定义不写进
 * 配方 YAML：用户脚本存 CustomStore 的 `yaml` 字段，内置脚本随 APK 放 assets，
 * 账号记录只带 id / version。
 */
internal data class Script(
    val id: String,
    val name: String,
    val version: Int = 1,
    /** 只允许访问的 https 域名（小写、精确匹配，不支持通配符）。 */
    val domains: List<String>,
    val credential: CredentialSpec = CredentialSpec(),
    /** 内联 JS 源码（函数体，接收 host 参数，返回结果对象）。 */
    val script: String,
    val timeoutMs: Long = SCRIPT_DEFAULT_TIMEOUT_MS,
    val note: String? = null,
    /** 仅内置脚本可为 true：允许通过宿主白名单写回自己声明的凭据字段。 */
    val writableCredentials: Boolean = false,
    val builtIn: Boolean = false,
) {
    /** 主域名 origin：沿用现有按 id + origin 加密存凭据的方式。 */
    val baseUrl: String get() = "https://${domains.first()}"

    val origin: String get() = "https://${domains.first()}:443"

    fun requiredCredentialKeys(): List<String> = credential.allKeys
}
