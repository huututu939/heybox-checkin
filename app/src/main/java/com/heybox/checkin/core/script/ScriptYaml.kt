package com.heybox.checkin.core.script

import com.heybox.checkin.core.recipe.CredentialSpec
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

/**
 * 脚本 YAML（`heybox-script/1`）解析与校验。
 *
 * 与 RecipeYaml 同一套安全加载策略：SafeConstructor、禁重复键与锚点、限制嵌套深度和字节数。
 * 脚本与配方分开 schema，不改现有 `heybox-recipe/1`。
 */
internal object ScriptYaml {

    private const val MAX_DOMAINS = 50
    private const val MAX_CREDENTIAL_KEYS = 64

    private val ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$")
    private val KEY_PATTERN = Regex("^[A-Za-z0-9_.-]{1,64}$")
    private val HOST_PATTERN =
        Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*$")

    private val TOP_KEYS = setOf(
        "schema", "id", "name", "version", "domains", "credential",
        "timeout_ms", "script", "note", "writable_credentials",
    )
    private val CREDENTIAL_KEYS = setOf("cookies", "secrets")

    fun parse(text: String, builtIn: Boolean = false): Script {
        if (text.isBlank()) throw ScriptValidationException("", "脚本 YAML 为空")
        val size = text.toByteArray(Charsets.UTF_8).size
        if (size > MAX_SCRIPT_YAML_BYTES) {
            throw ScriptValidationException("", "脚本 YAML 超过 ${MAX_SCRIPT_YAML_BYTES / 1024} KB")
        }
        val loaded = try {
            val options = LoaderOptions().apply {
                setAllowDuplicateKeys(false)
                setWarnOnDuplicateKeys(false)
                setMaxAliasesForCollections(0)
                setNestingDepthLimit(20)
                setCodePointLimit(MAX_SCRIPT_YAML_BYTES + 1024)
            }
            Yaml(SafeConstructor(options)).load<Any?>(text)
        } catch (e: Exception) {
            val detail = e.message?.lineSequence()?.firstOrNull()?.take(160) ?: e.javaClass.simpleName
            throw ScriptValidationException("", "YAML 解析失败：$detail")
        }
        val root = loaded as? Map<*, *>
            ?: throw ScriptValidationException("", "顶层必须是映射（key: value）")
        rejectUnknown(root, TOP_KEYS, "")

        val schema = requireString(root, "schema", "", 50)
        if (schema != SCRIPT_SCHEMA) {
            throw ScriptValidationException("schema", "只支持 $SCRIPT_SCHEMA，收到 $schema")
        }
        val id = requireString(root, "id", "", 80)
        if (!ID_PATTERN.matches(id)) {
            throw ScriptValidationException("id", "只能由字母数字与 . _ - 组成（1~80 字符），且不能以符号开头")
        }
        if (builtIn && !id.startsWith(BUILTIN_SCRIPT_ID_PREFIX)) {
            throw ScriptValidationException("id", "内置脚本 id 必须以 $BUILTIN_SCRIPT_ID_PREFIX 开头")
        }
        if (!builtIn && id.startsWith(BUILTIN_SCRIPT_ID_PREFIX)) {
            throw ScriptValidationException("id", "$BUILTIN_SCRIPT_ID_PREFIX 前缀保留给内置脚本")
        }
        val name = requireString(root, "name", "", 40)
        val version = when (val raw = root["version"]) {
            null -> 1
            is Int -> raw
            is Long -> raw.toInt().takeIf { it.toLong() == raw } ?: 0
            else -> throw ScriptValidationException("version", "必须是整数")
        }
        if (version !in 1..100_000) throw ScriptValidationException("version", "必须在 1~100000 之间")
        val domains = parseDomains(root["domains"])
        val credential = parseCredential(root["credential"])
        val timeoutMs = when (val raw = root["timeout_ms"]) {
            null -> SCRIPT_DEFAULT_TIMEOUT_MS
            is Int -> raw.toLong()
            is Long -> raw
            else -> throw ScriptValidationException("timeout_ms", "必须是整数毫秒")
        }
        if (timeoutMs !in SCRIPT_MIN_TIMEOUT_MS..SCRIPT_MAX_TIMEOUT_MS) {
            throw ScriptValidationException(
                "timeout_ms",
                "必须在 ${SCRIPT_MIN_TIMEOUT_MS}~${SCRIPT_MAX_TIMEOUT_MS} 之间（元信息只能收紧不能放宽）",
            )
        }
        val script = requireString(root, "script", "", MAX_SCRIPT_SOURCE_BYTES)
        if (script.isBlank()) throw ScriptValidationException("script", "脚本源码不能为空")
        if (script.toByteArray(Charsets.UTF_8).size > MAX_SCRIPT_SOURCE_BYTES) {
            throw ScriptValidationException("script", "脚本源码超过 ${MAX_SCRIPT_SOURCE_BYTES / 1024} KB")
        }
        val note = optionalString(root, "note", "", 500)
        val writable = when (val raw = root["writable_credentials"]) {
            null -> false
            is Boolean -> raw
            else -> throw ScriptValidationException("writable_credentials", "必须是 true 或 false")
        }
        if (writable && !builtIn) {
            throw ScriptValidationException("writable_credentials", "用户脚本不能写回凭据")
        }
        return Script(
            id = id,
            name = name,
            version = version,
            domains = domains,
            credential = credential,
            script = script,
            timeoutMs = timeoutMs,
            note = note,
            writableCredentials = writable,
            builtIn = builtIn,
        )
    }

    private fun parseDomains(raw: Any?): List<String> {
        val list = raw as? List<*> ?: throw ScriptValidationException("domains", "必须是域名列表")
        if (list.isEmpty()) throw ScriptValidationException("domains", "至少要声明 1 个允许访问的域名")
        if (list.size > MAX_DOMAINS) throw ScriptValidationException("domains", "域名最多 $MAX_DOMAINS 个")
        return list.mapIndexed { index, item ->
            val rawText = item as? String ?: throw ScriptValidationException("domains[$index]", "必须是字符串")
            val host = rawText.trim().lowercase().removeSuffix(".")
            if (host.isEmpty() || host.length > 253 || !HOST_PATTERN.matches(host)) {
                throw ScriptValidationException(
                    "domains[$index]",
                    "只能写域名（不含协议、端口、路径、通配符或 IP 地址）",
                )
            }
            if (isIpLiteral(host)) {
                throw ScriptValidationException("domains[$index]", "只支持域名，不接受 IP 地址或全数字主机名")
            }
            host
        }.distinct().also {
            if (it.size != list.size) throw ScriptValidationException("domains", "域名不能重复")
        }
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true
        val parts = host.split('.')
        if (parts.size == 1) return parts[0].isNotEmpty() && parts[0].all { it.isDigit() }
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() } && part.toInt() <= 255
        }
    }

    private fun parseCredential(raw: Any?): CredentialSpec {
        if (raw == null) return CredentialSpec()
        val map = raw as? Map<*, *> ?: throw ScriptValidationException("credential", "必须是映射")
        rejectUnknown(map, CREDENTIAL_KEYS, "credential")
        val cookies = parseKeyList(map["cookies"], "credential.cookies")
        val secrets = parseKeyList(map["secrets"], "credential.secrets")
        val all = cookies + secrets
        if (all.size != all.toSet().size) {
            throw ScriptValidationException("credential", "cookies 与 secrets 里不能有重名的键")
        }
        return CredentialSpec(cookies = cookies, secrets = secrets)
    }

    private fun parseKeyList(raw: Any?, field: String): List<String> {
        if (raw == null) return emptyList()
        val list = raw as? List<*> ?: throw ScriptValidationException(field, "必须是键名列表")
        if (list.size > MAX_CREDENTIAL_KEYS) {
            throw ScriptValidationException(field, "凭据键最多 $MAX_CREDENTIAL_KEYS 个")
        }
        return list.mapIndexed { index, item ->
            val name = item as? String ?: throw ScriptValidationException("$field[$index]", "必须是字符串")
            if (!KEY_PATTERN.matches(name)) {
                throw ScriptValidationException("$field[$index]", "键名只能由字母数字与 . _ - 组成（1~64 字符）")
            }
            name
        }.distinct().also {
            if (it.size != list.size) throw ScriptValidationException(field, "键名不能重复")
        }
    }

    private fun rejectUnknown(map: Map<*, *>, allowed: Set<String>, field: String) {
        val unknown = map.keys.mapNotNull { it as? String }.filterNot { it in allowed }
        if (unknown.isNotEmpty()) {
            val prefix = if (field.isEmpty()) "" else "$field."
            throw ScriptValidationException("${prefix}${unknown.first()}", "不认识的字段")
        }
    }

    private fun requireString(map: Map<*, *>, key: String, field: String, maxLen: Int): String {
        val raw = map[key] ?: throw ScriptValidationException(field.ifEmpty { key }, "缺少必填字段")
        val text = raw as? String ?: throw ScriptValidationException(field.ifEmpty { key }, "必须是字符串")
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw ScriptValidationException(field.ifEmpty { key }, "不能为空")
        if (trimmed.length > maxLen) {
            throw ScriptValidationException(field.ifEmpty { key }, "超过 $maxLen 字符")
        }
        return trimmed
    }

    private fun optionalString(map: Map<*, *>, key: String, field: String, maxLen: Int): String? {
        val raw = map[key] ?: return null
        val text = raw as? String ?: throw ScriptValidationException(field.ifEmpty { key }, "必须是字符串")
        val trimmed = text.trim()
        if (trimmed.length > maxLen) {
            throw ScriptValidationException(field.ifEmpty { key }, "超过 $maxLen 字符")
        }
        return trimmed.ifEmpty { null }
    }
}
