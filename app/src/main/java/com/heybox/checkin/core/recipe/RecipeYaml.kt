package com.heybox.checkin.core.recipe

import com.heybox.checkin.data.FailureKind
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.net.URI
import java.util.Date
import java.util.Locale

/**
 * 配方 YAML 解析与结构校验。
 *
 * 使用 SnakeYAML 的 SafeConstructor：只读成 Map / List / 标量，不构造任意 Java 对象；
 * 禁用重复键与锚点别名，限制嵌套深度与总字节数。所有校验错误带字段路径。
 */
internal object RecipeYaml {

    private const val MAX_HEADERS = 30
    private const val MAX_QUERY = 30
    private const val MAX_SAVE = 20
    private const val MAX_SAVE_CREDENTIAL = 10
    private const val MAX_REWARDS = 20
    private const val MAX_FAILURES = 30
    private const val MAX_CREDENTIAL_KEYS = 64
    private const val MAX_JSON_EXPECT = 20

    private val ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$")
    private val KEY_PATTERN = Regex("^[A-Za-z0-9_.-]{1,64}$")
    private val VAR_PATTERN = Regex("^[A-Za-z_][A-Za-z0-9_]{0,40}$")

    private val TOP_KEYS = setOf(
        "schema", "id", "name", "baseUrl", "note", "credential",
        "steps", "success", "rewards", "failures", "summary", "balance",
    )
    private val CREDENTIAL_KEYS = setOf("cookies", "secrets")
    private val STEP_KEYS = setOf(
        "name", "method", "path", "headers", "query", "body",
        "if", "expect", "save", "save_credential",
    )
    private val EXPECT_KEYS = setOf("http", "json")
    private val REWARD_KEYS = setOf("key", "label", "unit", "from")
    private val FAILURE_KEYS = setOf("when", "kind", "message", "as")
    private val BODY_KEYS = setOf("type", "content")
    private val BALANCE_KEYS = setOf("from")
    private val METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE")
    private val BODY_TYPES = setOf("json", "form", "text")

    /** 这些请求头由引擎/HTTP 栈控制，配方不能自己写（Cookie 必须走同源自动附加）。 */
    private val BANNED_HEADERS = setOf(
        "host", "content-length", "cookie", "connection", "transfer-encoding",
        "proxy-connection", "proxy-authorization",
    )

    fun parse(text: String): Recipe {
        if (text.isBlank()) throw RecipeValidationException("", "配方 YAML 为空")
        val size = text.toByteArray(Charsets.UTF_8).size
        if (size > MAX_RECIPE_YAML_BYTES) {
            throw RecipeValidationException("", "配方 YAML 超过 ${MAX_RECIPE_YAML_BYTES / 1024} KB")
        }
        val loaded = try {
            val options = LoaderOptions().apply {
                setAllowDuplicateKeys(false)
                setWarnOnDuplicateKeys(false)
                setMaxAliasesForCollections(0)
                setNestingDepthLimit(20)
                setCodePointLimit(MAX_RECIPE_YAML_BYTES + 1024)
            }
            Yaml(SafeConstructor(options)).load<Any?>(text)
        } catch (e: Exception) {
            val detail = e.message?.lineSequence()?.firstOrNull()?.take(160) ?: e.javaClass.simpleName
            throw RecipeValidationException("", "YAML 解析失败：$detail")
        }
        val root = asMap(loaded, "") ?: throw RecipeValidationException("", "顶层必须是映射（key: value）")
        rejectUnknown(root, TOP_KEYS, "")

        val schema = requireString(root, "schema", "", 50)
        if (schema != RECIPE_SCHEMA) {
            throw RecipeValidationException("schema", "只支持 $RECIPE_SCHEMA，收到 $schema")
        }
        val id = requireString(root, "id", "", 80)
        if (!ID_PATTERN.matches(id)) {
            throw RecipeValidationException("id", "只能由字母数字与 . _ - 组成（1~80 字符），且不能以符号开头")
        }
        val name = requireString(root, "name", "", 40)
        val rawBase = requireString(root, "baseUrl", "", 240)
        val baseUrl = validateBaseUrl(rawBase)
        val note = optionalString(root, "note", "", 500)

        val credential = parseCredential(root["credential"])
        val steps = parseSteps(root["steps"], credential)
        val success = parseSuccess(root["success"])
        val rewards = parseRewards(root["rewards"])
        val failures = parseFailures(root["failures"])
        val summary = optionalString(root, "summary", "", 200)?.also { validateTemplate(it, "summary") }
        val balanceFrom = parseBalance(root["balance"])?.also { validateExpression(it, "balance.from") }

        return Recipe(
            id = id,
            name = name,
            baseUrl = baseUrl,
            note = note,
            credential = credential,
            steps = steps,
            success = success,
            rewards = rewards,
            failures = failures,
            summary = summary,
            balanceFrom = balanceFrom,
        )
    }

    private fun validateBaseUrl(raw: String): String {
        val text = raw.trim().trimEnd('/')
        val uri = try {
            URI(text)
        } catch (e: Exception) {
            throw RecipeValidationException("baseUrl", "不是合法 URL")
        }
        if (uri.rawQuery != null) throw RecipeValidationException("baseUrl", "不能带查询参数")
        if (uri.rawFragment != null) throw RecipeValidationException("baseUrl", "不能带 # 片段")
        try {
            NetworkGuard.parse(text)
        } catch (e: NetworkGuard.BlockedException) {
            throw RecipeValidationException("baseUrl", e.message ?: "不是合法 URL")
        }
        return text
    }

    /* ------------------------------------------------------------ credential */

    private fun parseCredential(raw: Any?): CredentialSpec {
        if (raw == null) return CredentialSpec()
        val map = asMap(raw, "credential")
            ?: throw RecipeValidationException("credential", "必须是映射")
        rejectUnknown(map, CREDENTIAL_KEYS, "credential")
        val cookies = parseKeyList(map["cookies"], "credential.cookies")
        val secrets = parseKeyList(map["secrets"], "credential.secrets")
        val all = cookies + secrets
        if (all.size != all.toSet().size) {
            throw RecipeValidationException("credential", "cookies 与 secrets 里不能有重名的键")
        }
        return CredentialSpec(cookies = cookies, secrets = secrets)
    }

    private fun parseKeyList(raw: Any?, field: String): List<String> {
        if (raw == null) return emptyList()
        val list = raw as? List<*> ?: throw RecipeValidationException(field, "必须是键名列表")
        if (list.size > MAX_CREDENTIAL_KEYS) {
            throw RecipeValidationException(field, "凭据键最多 $MAX_CREDENTIAL_KEYS 个")
        }
        return list.mapIndexed { index, item ->
            val name = item as? String ?: throw RecipeValidationException("$field[$index]", "必须是字符串")
            if (!KEY_PATTERN.matches(name)) {
                throw RecipeValidationException("$field[$index]", "键名只能由字母数字与 . _ - 组成（1~64 字符）")
            }
            name
        }.distinct().also {
            if (it.size != list.size) throw RecipeValidationException(field, "键名不能重复")
        }
    }

    /* ------------------------------------------------------------ steps */

    private fun parseSteps(raw: Any?, credential: CredentialSpec): List<RecipeStep> {
        val list = raw as? List<*> ?: throw RecipeValidationException("steps", "必须是步骤列表")
        if (list.isEmpty()) throw RecipeValidationException("steps", "至少要有 1 个步骤")
        if (list.size > MAX_RECIPE_STEPS) {
            throw RecipeValidationException("steps", "步骤最多 $MAX_RECIPE_STEPS 个")
        }
        val names = mutableSetOf<String>()
        return list.mapIndexed { index, item ->
            val field = "steps[$index]"
            val map = asMap(item, field) ?: throw RecipeValidationException(field, "必须是映射")
            rejectUnknown(map, STEP_KEYS, field)
            val name = requireString(map, "name", field, 40)
            if (!VAR_PATTERN.matches(name)) {
                throw RecipeValidationException("$field.name", "步骤名只能由字母数字与下划线组成，且不能以数字开头")
            }
            if (!names.add(name)) throw RecipeValidationException("$field.name", "步骤名重复：$name")
            val method = (optionalString(map, "method", field, 16) ?: "GET").uppercase(Locale.ROOT)
            if (method !in METHODS) {
                throw RecipeValidationException("$field.method", "只支持 GET/POST/PUT/PATCH/DELETE，收到 $method")
            }
            val path = requireString(map, "path", field, 2048)
            rejectControl(path, "$field.path")
            validateTemplate(path, "$field.path")
            val headers = parseStringMap(map["headers"], "$field.headers", banned = true)
            val query = parseStringMap(map["query"], "$field.query", banned = false)
            val body = parseBody(map["body"], "$field.body", method)
            val condition = optionalString(map["if"], "$field.if", 2048)?.also {
                validateExpression(it, "$field.if")
            }
            val expect = parseExpect(map["expect"], "$field.expect")
            val save = parseExpressionMap(map["save"], "$field.save", VAR_PATTERN, null)
            val saveCredential = parseExpressionMap(
                map["save_credential"],
                "$field.save_credential",
                KEY_PATTERN,
                credential.allKeys.toSet(),
            )
            RecipeStep(
                name = name,
                method = method,
                path = path,
                headers = headers,
                query = query,
                body = body,
                condition = condition,
                expect = expect,
                save = save,
                saveCredential = saveCredential,
            )
        }
    }

    private fun parseStringMap(raw: Any?, field: String, banned: Boolean): Map<String, String> {
        if (raw == null) return emptyMap()
        val map = asMap(raw, field) ?: throw RecipeValidationException(field, "必须是映射")
        if (map.size > MAX_HEADERS) throw RecipeValidationException(field, "条目最多 $MAX_HEADERS 个")
        val out = LinkedHashMap<String, String>()
        val seen = mutableSetOf<String>()
        for ((key, value) in map) {
            if (key.isBlank() || key.any { it <= ' ' } || key.any { it == ':' || it == '\r' || it == '\n' }) {
                throw RecipeValidationException(field, "键名不合法：$key")
            }
            if (banned && key.lowercase(Locale.ROOT) in BANNED_HEADERS) {
                throw RecipeValidationException("$field.$key", "不允许由配方设置该请求头")
            }
            if (banned) {
                val lower = key.lowercase(Locale.ROOT)
                if (!seen.add(lower)) throw RecipeValidationException("$field.$key", "请求头重复（大小写不敏感）")
            }
            val text = scalarText(value, "$field.$key")
            rejectControl(text, "$field.$key")
            validateTemplate(text, "$field.$key")
            out[key] = text
        }
        return out
    }

    private fun parseExpressionMap(
        raw: Any?,
        field: String,
        keyPattern: Regex,
        allowedKeys: Set<String>?,
    ): Map<String, String> {
        if (raw == null) return emptyMap()
        val map = asMap(raw, field) ?: throw RecipeValidationException(field, "必须是映射")
        if (map.size > MAX_SAVE) throw RecipeValidationException(field, "条目最多 $MAX_SAVE 个")
        val out = LinkedHashMap<String, String>()
        for ((key, value) in map) {
            if (!keyPattern.matches(key)) throw RecipeValidationException("$field.$key", "键名不合法")
            if (allowedKeys != null && key !in allowedKeys) {
                throw RecipeValidationException("$field.$key", "凭据里没有声明这个键")
            }
            val expression = value as? String
                ?: throw RecipeValidationException("$field.$key", "必须是表达式字符串")
            validateExpression(expression, "$field.$key")
            out[key] = expression
        }
        return out
    }

    private fun parseBody(raw: Any?, field: String, method: String): BodySpec? {
        if (raw == null) return null
        if (method == "GET") throw RecipeValidationException(field, "GET 步骤不支持 body")
        val map = asMap(raw, field) ?: throw RecipeValidationException(field, "必须是映射")
        rejectUnknown(map, BODY_KEYS, field)
        val type = requireString(map, "type", field, 16).lowercase(Locale.ROOT)
        if (type !in BODY_TYPES) throw RecipeValidationException("$field.type", "只支持 json / form / text，收到 $type")
        if (!map.containsKey("content")) throw RecipeValidationException("$field.content", "缺少 content")
        val normalized = normalizeValue(map["content"], "$field.content")
        return when (type) {
            "text" -> {
                val content = normalized as? String
                    ?: throw RecipeValidationException("$field.content", "text 类型的 content 必须是字符串")
                validateTemplate(content, "$field.content")
                BodySpec("text", content)
            }
            "form" -> {
                val formMap = asMap(normalized, "$field.content")
                    ?: throw RecipeValidationException("$field.content", "form 类型的 content 必须是映射")
                val out = LinkedHashMap<String, String>()
                for ((key, value) in formMap) {
                    val text = scalarText(value, "$field.content.$key")
                    validateTemplate(text, "$field.content.$key")
                    out[key] = text
                }
                BodySpec("form", out)
            }
            else -> {
                validateTemplatesDeep(normalized, "$field.content")
                BodySpec("json", normalized)
            }
        }
    }

    private fun parseExpect(raw: Any?, field: String): ExpectSpec {
        if (raw == null) return ExpectSpec()
        val map = asMap(raw, field) ?: throw RecipeValidationException(field, "必须是映射")
        rejectUnknown(map, EXPECT_KEYS, field)
        val http = map["http"]?.let { value ->
            val number = value as? Number ?: throw RecipeValidationException("$field.http", "必须是 HTTP 状态码数字")
            val long = number.toLong()
            if (long.toDouble() != number.toDouble() || long !in 100..599) {
                throw RecipeValidationException("$field.http", "必须是 100~599 的整数")
            }
            long.toInt()
        }
        val jsonRaw = map["json"]
        val json = if (jsonRaw == null) emptyList() else {
            val expected = asMap(jsonRaw, "$field.json")
                ?: throw RecipeValidationException("$field.json", "必须是映射")
            if (expected.size > MAX_JSON_EXPECT) {
                throw RecipeValidationException("$field.json", "断言最多 $MAX_JSON_EXPECT 条")
            }
            expected.map { (path, value) ->
                if (path.isBlank()) throw RecipeValidationException("$field.json", "字段路径不能为空")
                JsonExpect(path, normalizeValue(value, "$field.json.$path"))
            }
        }
        return ExpectSpec(http = http, json = json)
    }

    /* ------------------------------------------------------------ success / rewards / failures */

    private fun parseSuccess(raw: Any?): ConditionSpec {
        val map = asMap(raw, "success") ?: throw RecipeValidationException("success", "必须提供成功条件（all 或 any）")
        val keys = map.keys
        if (keys.any { it != "all" && it != "any" }) {
            throw RecipeValidationException("success", "只支持 all 或 any 两种条件列表")
        }
        if (map.containsKey("all") && map.containsKey("any")) {
            throw RecipeValidationException("success", "all 与 any 只能写一个")
        }
        val modeKey = if (map.containsKey("all")) "all" else "any"
        val expressions = parseExpressionList(map[modeKey], "success.$modeKey")
        return ConditionSpec(all = modeKey == "all", expressions = expressions)
    }

    private fun parseExpressionList(raw: Any?, field: String): List<String> {
        val list = raw as? List<*> ?: throw RecipeValidationException(field, "必须是表达式列表")
        if (list.isEmpty()) throw RecipeValidationException(field, "至少要有 1 条")
        if (list.size > 20) throw RecipeValidationException(field, "最多 20 条")
        return list.mapIndexed { index, item ->
            val expression = item as? String
                ?: throw RecipeValidationException("$field[$index]", "必须是表达式字符串")
            validateExpression(expression, "$field[$index]")
            expression
        }
    }

    private fun parseRewards(raw: Any?): List<RewardRule> {
        if (raw == null) return emptyList()
        val list = raw as? List<*> ?: throw RecipeValidationException("rewards", "必须是列表")
        if (list.size > MAX_REWARDS) throw RecipeValidationException("rewards", "奖励项最多 $MAX_REWARDS 个")
        val keys = mutableSetOf<String>()
        return list.mapIndexed { index, item ->
            val field = "rewards[$index]"
            val map = asMap(item, field) ?: throw RecipeValidationException(field, "必须是映射")
            rejectUnknown(map, REWARD_KEYS, field)
            val key = requireString(map, "key", field, 40)
            if (!KEY_PATTERN.matches(key)) throw RecipeValidationException("$field.key", "键名不合法")
            if (!keys.add(key)) throw RecipeValidationException("$field.key", "奖励 key 重复：$key")
            val label = requireString(map, "label", field, 20)
            val unit = optionalString(map, "unit", field, 8) ?: ""
            val from = requireString(map, "from", field, 1024)
            validateExpression(from, "$field.from")
            RewardRule(key = key, label = label, unit = unit, from = from)
        }
    }

    private fun parseFailures(raw: Any?): List<FailureRule> {
        if (raw == null) return emptyList()
        val list = raw as? List<*> ?: throw RecipeValidationException("failures", "必须是列表")
        if (list.size > MAX_FAILURES) throw RecipeValidationException("failures", "失败映射最多 $MAX_FAILURES 条")
        return list.mapIndexed { index, item ->
            val field = "failures[$index]"
            val map = asMap(item, field) ?: throw RecipeValidationException(field, "必须是映射")
            rejectUnknown(map, FAILURE_KEYS, field)
            val whenExpr = requireString(map, "when", field, 1024)
            validateExpression(whenExpr, "$field.when")
            val kindKey = requireString(map, "kind", field, 20)
            val kind = FailureKind.entries.firstOrNull { it.key == kindKey }
                ?: throw RecipeValidationException(
                    "$field.kind",
                    "未知失败分类：$kindKey（可用：${FailureKind.entries.joinToString("/") { it.key }}）",
                )
            val message = requireString(map, "message", field, 200)
            validateTemplate(message, "$field.message")
            val asText = optionalString(map, "as", field, 20)
            val already = when (asText) {
                null -> false
                "already" -> true
                else -> throw RecipeValidationException("$field.as", "只支持 as: already")
            }
            FailureRule(whenExpr = whenExpr, kind = kind, message = message, already = already)
        }
    }

    private fun parseBalance(raw: Any?): String? {
        if (raw == null) return null
        val map = asMap(raw, "balance") ?: throw RecipeValidationException("balance", "必须是映射")
        rejectUnknown(map, BALANCE_KEYS, "balance")
        return requireString(map, "from", "balance", 1024)
    }

    /* ------------------------------------------------------------ 通用工具 */

    private fun validateExpression(expression: String, field: String) {
        try {
            Expr.validateExpression(expression)
        } catch (e: RecipeExprException) {
            throw RecipeValidationException(field, e.message ?: "表达式语法错误")
        }
    }

    private fun validateTemplate(template: String, field: String) {
        try {
            Expr.validateTemplate(template)
        } catch (e: RecipeExprException) {
            throw RecipeValidationException(field, e.message ?: "模板语法错误")
        }
    }

    private fun validateTemplatesDeep(value: Any?, field: String) {
        when (value) {
            is String -> validateTemplate(value, field)
            is Map<*, *> -> value.forEach { (key, item) -> validateTemplatesDeep(item, "$field.$key") }
            is List<*> -> value.forEachIndexed { index, item -> validateTemplatesDeep(item, "$field[$index]") }
        }
    }

    private fun normalizeValue(raw: Any?, field: String): Any? = when (raw) {
        null -> null
        is String -> raw
        is Boolean -> raw
        is Int -> raw.toLong()
        is Long -> raw
        is Short -> raw.toLong()
        is Byte -> raw.toLong()
        is Float -> {
            if (!raw.isFinite()) throw RecipeValidationException(field, "不支持非有限数字")
            raw.toDouble()
        }
        is Double -> {
            if (!raw.isFinite()) throw RecipeValidationException(field, "不支持非有限数字")
            raw
        }
        is java.math.BigInteger -> runCatching { raw.toLong() }
            .getOrElse { throw RecipeValidationException(field, "数字超出范围") }
        is java.math.BigDecimal -> raw.toDouble()
        is Date -> throw RecipeValidationException(field, "不支持日期类型；请给日期加引号当字符串")
        is Map<*, *> -> {
            val out = LinkedHashMap<String, Any?>()
            for ((key, value) in raw) {
                val keyText = key as? String
                    ?: throw RecipeValidationException(field, "对象的键必须是字符串")
                out[keyText] = normalizeValue(value, "$field.$keyText")
            }
            out
        }
        is List<*> -> raw.mapIndexed { index, item -> normalizeValue(item, "$field[$index]") }
        else -> throw RecipeValidationException(field, "不支持的值类型：${raw.javaClass.simpleName}")
    }

    private fun asMap(raw: Any?, field: String): Map<String, Any?>? {
        if (raw == null) return null
        val map = raw as? Map<*, *> ?: return null
        val out = LinkedHashMap<String, Any?>()
        for ((key, value) in map) {
            val keyText = key as? String
                ?: throw RecipeValidationException(if (field.isEmpty()) "" else field, "映射的键必须是字符串")
            out[keyText] = value
        }
        return out
    }

    private fun rejectUnknown(map: Map<String, Any?>, allowed: Set<String>, field: String) {
        val unknown = map.keys.firstOrNull { it !in allowed }
            ?: return
        throw RecipeValidationException(
            if (field.isEmpty()) unknown else "$field.$unknown",
            "未知字段（可用：${allowed.joinToString(", ")}）",
        )
    }

    private fun requireString(map: Map<String, Any?>, key: String, field: String, maxLength: Int): String {
        val path = if (field.isEmpty()) key else "$field.$key"
        val value = map[key] ?: throw RecipeValidationException(path, "缺少必填字段")
        val text = value as? String ?: throw RecipeValidationException(path, "必须是字符串")
        if (text.isBlank()) throw RecipeValidationException(path, "不能为空")
        if (text.length > maxLength) throw RecipeValidationException(path, "长度不能超过 $maxLength")
        rejectControl(text, path)
        return text.trim()
    }

    private fun optionalString(raw: Any?, field: String, maxLength: Int): String? {
        if (raw == null) return null
        val text = raw as? String ?: throw RecipeValidationException(field, "必须是字符串")
        if (text.length > maxLength) throw RecipeValidationException(field, "长度不能超过 $maxLength")
        rejectControl(text, field)
        return text.trim()
    }

    private fun optionalString(map: Map<String, Any?>, key: String, field: String, maxLength: Int): String? {
        val path = if (field.isEmpty()) key else "$field.$key"
        return optionalString(map[key], path, maxLength)
    }

    private fun scalarText(raw: Any?, field: String): String = when (raw) {
        is String -> raw
        is Number -> Expr.toText(raw)
        is Boolean -> raw.toString()
        null -> throw RecipeValidationException(field, "值不能为空")
        else -> throw RecipeValidationException(field, "只能是字符串/数字/布尔值")
    }

    private fun rejectControl(text: String, field: String) {
        if (text.any { it.code < 0x20 && it != '\t' || it.code == 0x7f }) {
            throw RecipeValidationException(field, "不能包含换行或控制字符")
        }
    }
}
