package com.heybox.checkin.data

import android.content.Context
import com.heybox.checkin.core.recipe.NetworkGuard
import com.heybox.checkin.core.recipe.Recipe
import com.heybox.checkin.core.recipe.RecipeValidationException
import com.heybox.checkin.core.recipe.RecipeYaml
import com.heybox.checkin.core.recipe.initiallyRequiredCredentialKeys
import com.heybox.checkin.core.script.BUILTIN_SCRIPT_ID_PREFIX
import com.heybox.checkin.core.script.BuiltinScripts
import com.heybox.checkin.core.script.MAX_SCRIPT_YAML_BYTES
import com.heybox.checkin.core.script.Script
import com.heybox.checkin.core.script.ScriptKv
import com.heybox.checkin.core.script.ScriptValidationException
import com.heybox.checkin.core.script.ScriptYaml
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** CUSTOM 槽位的两种类型：配方（现有）与脚本（新增）。 */
internal enum class CustomKind { RECIPE, SCRIPT }

/** 一个已启用的自定义配方 / 脚本账号（一个槽位一份）。 */
internal data class CustomAccount(
    val slot: Int,
    val kind: CustomKind = CustomKind.RECIPE,
    /** 配方 id 或脚本 id：两者共享命名空间。 */
    val recipeId: String,
    val name: String,
    val baseUrl: String,
    /** 配方 YAML，或用户导入的脚本 YAML；内置脚本的定义随 APK，这里为空。 */
    val yaml: String,
    val alias: String = "",
    val enabledAt: Long = 0L,
    /** 内置/用户脚本的版本；配方为 0。 */
    val scriptVersion: Int = 0,
    /** 是否内置脚本（定义来自 assets/scripts）。 */
    val builtin: Boolean = false,
)

/** 一份配方或脚本草稿：粘贴/导入或 Agent 写入，尚未启用或待用户确认更新。 */
internal data class CustomDraft(
    val recipeId: String,
    val kind: CustomKind = CustomKind.RECIPE,
    val name: String,
    val baseUrl: String,
    val yaml: String,
    val updatedAt: Long,
    /** 同 id 的配方或脚本已经启用：这是「待确认更新」草稿，不是新条目。 */
    val pendingForEnabled: Boolean = false,
)

/**
 * 自定义配方的独立存储。
 *
 * 文件放在独立的 `custom_recipe` prefs，老版本盒签只认 PlatformStore 的
 * `platform_session/accounts` 列表，回滚后既看不到也写不坏这里的数据。
 * 运行态（历史、暂停、过期、排程）复用 PlatformStore 按 `AccountRef` 存的键：
 * 旧版本同样不会去碰 `custom_*` 这些 key。
 */
internal class CustomStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val box = SecretBox(ALIAS)

    /* ------------------------------------------------------------ 账号 */

    fun accounts(): List<CustomAccount> {
        val raw = prefs.getString(KEY_ACCOUNTS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val slot = item.optInt("slot", -1)
                if (slot !in 0 until MAX_CUSTOM_SLOTS) return@mapNotNull null
                val kind = when (item.optString("kind", "recipe")) {
                    "script" -> CustomKind.SCRIPT
                    "recipe", "" -> CustomKind.RECIPE
                    else -> return@mapNotNull null
                }
                val id = item.optString("id").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val yaml = item.optString("yaml")
                val builtin = item.optBoolean("builtin", false)
                val scriptVersion = item.optInt("scriptVersion", 0)
                if (kind == CustomKind.RECIPE && yaml.isBlank()) return@mapNotNull null
                if (kind == CustomKind.SCRIPT && !builtin && yaml.isBlank()) return@mapNotNull null
                if (kind == CustomKind.SCRIPT && builtin && scriptVersion <= 0) return@mapNotNull null
                CustomAccount(
                    slot = slot,
                    kind = kind,
                    recipeId = id,
                    name = item.optString("name").trim().take(40),
                    baseUrl = item.optString("baseUrl").trim().take(240),
                    yaml = yaml,
                    alias = item.optString("alias").trim().take(20),
                    enabledAt = item.optLong("enabledAt", 0L),
                    scriptVersion = scriptVersion,
                    builtin = builtin,
                )
            }.sortedBy { it.slot }
        }.getOrDefault(emptyList())
    }

    fun account(ref: AccountRef): CustomAccount? =
        if (ref.platform != Platform.CUSTOM) null else accounts().firstOrNull { it.slot == ref.slot }

    fun recipeFor(ref: AccountRef): Recipe? {
        val account = account(ref) ?: return null
        if (account.kind != CustomKind.RECIPE) return null
        return parseRecipe(account.yaml)
    }

    /** 脚本定义：内置脚本来自 assets/scripts，用户脚本来自账号里的 YAML。 */
    fun scriptFor(ref: AccountRef): Script? = account(ref)?.let(::scriptFor)

    fun scriptFor(account: CustomAccount): Script? {
        if (account.kind != CustomKind.SCRIPT) return null
        return if (account.builtin) {
            BuiltinScripts.find(appContext, account.recipeId)
                ?.takeIf { it.version == account.scriptVersion }
        } else {
            runCatching { ScriptYaml.parse(account.yaml, builtIn = false) }.getOrNull()
                ?.takeIf { it.id == account.recipeId }
        }
    }

    fun parseRecipe(yaml: String): Recipe? =
        runCatching { RecipeYaml.parse(yaml) }.getOrNull()

    /**
     * 启用一份配方到指定槽位。
     *
     * 同槽位原有配方若 recipeId/域名变化，旧凭据作废并清理；同 id 的草稿一并删掉。
     */
    fun enable(recipe: Recipe, yaml: String, slot: Int, now: Long = System.currentTimeMillis()): CustomAccount? {
        if (slot !in 0 until MAX_CUSTOM_SLOTS) return null
        if (recipe.id.startsWith(BUILTIN_SCRIPT_ID_PREFIX)) return null
        if (accounts().any { it.kind == CustomKind.SCRIPT && it.recipeId == recipe.id }) return null
        if (drafts().any { it.kind == CustomKind.SCRIPT && it.recipeId == recipe.id }) return null
        val list = accounts().toMutableList()
        val existing = list.firstOrNull { it.slot == slot }
        val alias = if (existing != null && existing.recipeId == recipe.id) existing.alias else ""
        if (existing != null) {
            val oldOrigin = NetworkGuard.originOf(existing.baseUrl)
            if (oldOrigin != null && (existing.recipeId != recipe.id || oldOrigin != recipe.origin)) {
                prefs.edit().remove(credentialKey(existing.recipeId, oldOrigin)).apply()
            }
        }
        val account = CustomAccount(
            slot = slot,
            kind = CustomKind.RECIPE,
            recipeId = recipe.id,
            name = recipe.name,
            baseUrl = recipe.baseUrl,
            yaml = yaml,
            alias = alias,
            enabledAt = now,
        )
        list.removeAll { it.slot == slot }
        list += account
        setAccounts(list)
        if (existing != null && existing.kind == CustomKind.SCRIPT && existing.recipeId != recipe.id) {
            clearScriptKvIfUnused(existing.recipeId)
        }
        removeDraft(recipe.id)
        return account
    }

    /**
     * 启用一份脚本到指定槽位。
     *
     * [builtin] 为 true 时 [yaml] 可为空（定义随 APK）；用户脚本必须带合法 YAML 且 id 与之一致。
     * 配方与脚本共享 id 命名空间：同 id 已作为另一种类型存在时拒绝。
     */
    fun enableScript(
        script: Script,
        yaml: String,
        slot: Int,
        builtin: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ): CustomAccount? {
        if (slot !in 0 until MAX_CUSTOM_SLOTS) return null
        if (builtin != script.builtIn) return null
        if (yaml.toByteArray(Charsets.UTF_8).size > MAX_SCRIPT_YAML_BYTES) return null
        if (!builtin) {
            val parsed = runCatching { ScriptYaml.parse(yaml, builtIn = false) }.getOrNull() ?: return null
            if (parsed.id != script.id) return null
            if (drafts().any { it.kind == CustomKind.RECIPE && it.recipeId == script.id }) return null
        }
        val list = accounts().toMutableList()
        if (list.any { it.kind == CustomKind.RECIPE && it.recipeId == script.id }) return null
        val existing = list.firstOrNull { it.slot == slot }
        val alias = if (existing != null && existing.recipeId == script.id) existing.alias else ""
        if (existing != null) {
            val oldOrigin = NetworkGuard.originOf(existing.baseUrl)
            if (oldOrigin != null && (existing.recipeId != script.id || oldOrigin != script.origin)) {
                prefs.edit().remove(credentialKey(existing.recipeId, oldOrigin)).apply()
            }
        }
        val account = CustomAccount(
            slot = slot,
            kind = CustomKind.SCRIPT,
            recipeId = script.id,
            name = script.name,
            baseUrl = script.baseUrl,
            yaml = if (builtin) "" else yaml,
            alias = alias,
            enabledAt = now,
            scriptVersion = script.version,
            builtin = builtin,
        )
        list.removeAll { it.slot == slot }
        list += account
        setAccounts(list)
        if (existing != null && existing.kind == CustomKind.SCRIPT && existing.recipeId != script.id) {
            clearScriptKvIfUnused(existing.recipeId)
        }
        if (!builtin) removeDraft(script.id)
        return account
    }

    fun setAlias(ref: AccountRef, alias: String) {
        val clean = alias.trim().take(20)
        val list = accounts().map { if (it.slot == ref.slot) it.copy(alias = clean) else it }
        setAccounts(list)
    }

    /** 删除已启用配方及其绑定凭据（运行态由调用方另行清理）。 */
    fun remove(ref: AccountRef) {
        val account = account(ref) ?: return
        NetworkGuard.originOf(account.baseUrl)?.let { origin ->
            prefs.edit().remove(credentialKey(account.recipeId, origin)).apply()
        }
        val list = accounts().filterNot { it.slot == ref.slot }
        setAccounts(list)
        if (account.kind == CustomKind.SCRIPT) clearScriptKvIfUnused(account.recipeId)
    }

    private fun setAccounts(list: List<CustomAccount>) {
        val array = JSONArray()
        list.sortedBy { it.slot }.forEach { account ->
            array.put(
                JSONObject().apply {
                    put("slot", account.slot)
                    if (account.kind == CustomKind.SCRIPT) {
                        put("kind", "script")
                        put("id", account.recipeId)
                        put("name", account.name)
                        put("baseUrl", account.baseUrl)
                        if (!account.builtin) put("yaml", account.yaml)
                        put("alias", account.alias)
                        put("enabledAt", account.enabledAt)
                        put("scriptVersion", account.scriptVersion)
                        put("builtin", account.builtin)
                    } else {
                        put("id", account.recipeId)
                        put("name", account.name)
                        put("baseUrl", account.baseUrl)
                        put("yaml", account.yaml)
                        put("alias", account.alias)
                        put("enabledAt", account.enabledAt)
                    }
                },
            )
        }
        prefs.edit().putString(KEY_ACCOUNTS, array.toString()).apply()
    }

    /* ------------------------------------------------------------ 草稿 */

    fun drafts(): List<CustomDraft> {
        val raw = prefs.getString(KEY_DRAFTS, null) ?: return emptyList()
        val enabledIds = accounts().map { it.recipeId }.toSet()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val yaml = item.optString("yaml")
                if (yaml.isBlank()) return@mapNotNull null
                val kind = when (item.optString("kind")) {
                    "script" -> CustomKind.SCRIPT
                    "recipe" -> CustomKind.RECIPE
                    else -> draftKindOf(yaml)
                }
                CustomDraft(
                    recipeId = id,
                    kind = kind,
                    name = item.optString("name").trim().take(40),
                    baseUrl = item.optString("baseUrl").trim().take(240),
                    yaml = yaml,
                    updatedAt = item.optLong("updatedAt", 0L),
                    pendingForEnabled = id in enabledIds,
                )
            }.sortedByDescending { it.updatedAt }
        }.getOrDefault(emptyList())
    }

    /** 旧版本草稿没有 kind 字段：按 YAML 是否满足脚本 schema 判断。 */
    private fun draftKindOf(yaml: String): CustomKind =
        if (runCatching { ScriptYaml.parse(yaml, builtIn = false) }.isSuccess) {
            CustomKind.SCRIPT
        } else {
            CustomKind.RECIPE
        }

    fun draft(recipeId: String): CustomDraft? = drafts().firstOrNull { it.recipeId == recipeId }

    /** 保存一份配方草稿；超过上限淘汰最旧的。YAML 不合法时抛 [RecipeValidationException]。 */
    fun putDraft(yaml: String, now: Long = System.currentTimeMillis()): CustomDraft {
        val recipe = RecipeYaml.parse(yaml)
        if (recipe.id.startsWith(BUILTIN_SCRIPT_ID_PREFIX)) {
            throw RecipeValidationException("id", "$BUILTIN_SCRIPT_ID_PREFIX 前缀保留给内置脚本")
        }
        if (accounts().any { it.kind == CustomKind.SCRIPT && it.recipeId == recipe.id }) {
            throw RecipeValidationException("id", "脚本已使用这个 id")
        }
        if (drafts().any { it.kind == CustomKind.SCRIPT && it.recipeId == recipe.id }) {
            throw RecipeValidationException("id", "脚本草稿已使用这个 id")
        }
        val list = drafts().toMutableList()
        list.removeAll { it.recipeId == recipe.id }
        val draft = CustomDraft(
            recipeId = recipe.id,
            kind = CustomKind.RECIPE,
            name = recipe.name,
            baseUrl = recipe.baseUrl,
            yaml = yaml,
            updatedAt = now,
            pendingForEnabled = accounts().any { it.recipeId == recipe.id },
        )
        persistDrafts(list + draft)
        return draft
    }

    /** 保存一份脚本草稿（Agent 写入）；超过上限淘汰最旧的。YAML 不合法时抛 [ScriptValidationException]。 */
    fun putScriptDraft(yaml: String, now: Long = System.currentTimeMillis()): CustomDraft {
        if (yaml.toByteArray(Charsets.UTF_8).size > MAX_SCRIPT_YAML_BYTES) {
            throw ScriptValidationException("", "脚本 YAML 超过 ${MAX_SCRIPT_YAML_BYTES / 1024} KB")
        }
        val script = ScriptYaml.parse(yaml, builtIn = false)
        if (accounts().any { it.kind == CustomKind.RECIPE && it.recipeId == script.id }) {
            throw ScriptValidationException("id", "配方已使用这个 id")
        }
        if (drafts().any { it.kind == CustomKind.RECIPE && it.recipeId == script.id }) {
            throw ScriptValidationException("id", "配方草稿已使用这个 id")
        }
        val list = drafts().toMutableList()
        list.removeAll { it.recipeId == script.id }
        val draft = CustomDraft(
            recipeId = script.id,
            kind = CustomKind.SCRIPT,
            name = script.name,
            baseUrl = script.baseUrl,
            yaml = yaml,
            updatedAt = now,
            pendingForEnabled = accounts().any { it.kind == CustomKind.SCRIPT && it.recipeId == script.id },
        )
        persistDrafts(list + draft)
        return draft
    }

    private fun persistDrafts(list: List<CustomDraft>) {
        val capped = list.sortedByDescending { it.updatedAt }.take(MAX_DRAFTS)
        val array = JSONArray()
        capped.forEach { item ->
            array.put(
                JSONObject().apply {
                    put("id", item.recipeId)
                    put("kind", if (item.kind == CustomKind.SCRIPT) "script" else "recipe")
                    put("name", item.name)
                    put("baseUrl", item.baseUrl)
                    put("yaml", item.yaml)
                    put("updatedAt", item.updatedAt)
                },
            )
        }
        prefs.edit().putString(KEY_DRAFTS, array.toString()).apply()
    }

    fun removeDraft(recipeId: String) {
        val all = drafts()
        val list = all.filterNot { it.recipeId == recipeId }
        if (list.size == all.size) return
        persistDrafts(list)
    }

    /* ------------------------------------------------------------ 凭据 */

    /**
     * 某账号的凭据（cookies + secrets 合并表）；没有存过返回 null。
     */
    fun credentials(ref: AccountRef): Map<String, String>? {
        val account = account(ref) ?: return null
        val origin = NetworkGuard.originOf(account.baseUrl) ?: return null
        val stored = credentialsFor(account.recipeId, origin)
        return stored.takeIf { it.isNotEmpty() }
    }

    /**
     * 首次执行前必须填写的凭据键都填了才算有凭据；没有声明凭据的配方直接算就绪。
     * 配方步骤会在运行时产出的键（如登录换取的 Cookie）可以不填。
     */
    fun hasCredentials(ref: AccountRef): Boolean {
        val account = account(ref) ?: return false
        return when (account.kind) {
            CustomKind.RECIPE -> {
                val recipe = parseRecipe(account.yaml) ?: return false
                val required = recipe.initiallyRequiredCredentialKeys()
                if (required.isEmpty()) return true
                val origin = NetworkGuard.originOf(account.baseUrl) ?: return false
                val stored = credentialsFor(account.recipeId, origin)
                required.all { !stored[it].isNullOrBlank() }
            }
            CustomKind.SCRIPT -> {
                val script = scriptFor(account) ?: return false
                val required = script.requiredCredentialKeys()
                if (required.isEmpty()) return true
                val origin = NetworkGuard.originOf(account.baseUrl) ?: return false
                val stored = credentialsFor(account.recipeId, origin)
                required.all { !stored[it].isNullOrBlank() }
            }
        }
    }

    fun credentialsFor(recipeId: String, origin: String): Map<String, String> {
        val encrypted = prefs.getString(credentialKey(recipeId, origin), null) ?: return emptyMap()
        val json = box.decrypt(encrypted) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(json)
            val out = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                out[key] = obj.optString(key, "")
            }
            out
        }.getOrDefault(emptyMap())
    }

    /** 覆盖保存该 (配方 id, 域名) 的凭据。 */
    fun setCredentials(recipeId: String, origin: String, values: Map<String, String>) {
        val obj = JSONObject()
        values.forEach { (key, value) -> obj.put(key, value) }
        prefs.edit().putString(credentialKey(recipeId, origin), box.encryptOrThrow(obj.toString())).apply()
    }

    /** 合并更新某账号的凭据（执行中 Set-Cookie / save_credential 写回用）。 */
    fun updateCredentials(ref: AccountRef, updates: Map<String, String>) {
        if (updates.isEmpty()) return
        val account = account(ref) ?: return
        val origin = NetworkGuard.originOf(account.baseUrl) ?: return
        val merged = credentialsFor(account.recipeId, origin).toMutableMap()
        merged.putAll(updates)
        setCredentials(account.recipeId, origin, merged)
    }

    /** App 内用户显式放行的 http 域名（默认只允许 https）。 */
    fun allowHttpDomains(): Set<String> =
        prefs.getStringSet(KEY_HTTP_ALLOW, emptySet())?.toSet() ?: emptySet()

    fun setAllowHttpDomains(domains: Set<String>) {
        prefs.edit().putStringSet(KEY_HTTP_ALLOW, domains.toSet()).apply()
    }

    private fun clearScriptKvIfUnused(scriptId: String) {
        if (accounts().any { it.kind == CustomKind.SCRIPT && it.recipeId == scriptId }) return
        ScriptKv(appContext, scriptId).clear()
    }

    private fun credentialKey(recipeId: String, origin: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$recipeId\n$origin".toByteArray(Charsets.UTF_8))
        return "cred_" + digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    private companion object {
        const val PREFS_NAME = "custom_recipe"
        const val ALIAS = "custom_recipe_key"
        const val KEY_ACCOUNTS = "accounts"
        const val KEY_DRAFTS = "drafts"
        const val KEY_HTTP_ALLOW = "http_allow_domains"
        const val MAX_DRAFTS = 50
    }
}
