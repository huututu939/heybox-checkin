package com.heybox.checkin.data

import android.content.Context
import com.heybox.checkin.core.HttpTransport
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.recipe.CredentialSpec
import com.heybox.checkin.core.recipe.NetworkGuard
import com.heybox.checkin.core.recipe.PROBE_MAX_REDIRECTS
import com.heybox.checkin.core.recipe.PROBE_MAX_REQUEST_BYTES
import com.heybox.checkin.core.recipe.PROBE_MAX_RESPONSE_BYTES
import com.heybox.checkin.core.recipe.PROBE_TIMEOUT_MS
import com.heybox.checkin.core.recipe.Probe
import com.heybox.checkin.core.recipe.ProbeException
import com.heybox.checkin.core.recipe.ProbeHttp
import com.heybox.checkin.core.recipe.ProbeRequest
import com.heybox.checkin.core.recipe.Recipe
import com.heybox.checkin.core.recipe.RecipeEngine
import com.heybox.checkin.core.recipe.RecipeValidationException
import com.heybox.checkin.core.recipe.RecipeYaml
import com.heybox.checkin.core.recipe.UrlProbeHttp
import com.heybox.checkin.core.recipe.initiallyRequiredCredentialKeys
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.core.script.Script
import com.heybox.checkin.core.script.ScriptValidationException
import com.heybox.checkin.core.script.ScriptYaml
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URI

/** 配方摘要（给 Agent 看的，不含任何凭据值）。 */
internal data class AgentRecipeSummary(
    val id: String,
    val name: String,
    val baseUrl: String,
    val yaml: String,
    val enabled: Boolean,
    val pendingUpdate: Boolean,
    val credentialKeys: CredentialSpec,
    val hasCredentials: Boolean,
    val slot: Int? = null,
    val paused: Boolean = false,
    val updatedAt: Long = 0L,
)

/** 脚本摘要（给 Agent 看的，不含任何凭据值）。 */
internal data class AgentScriptSummary(
    val id: String,
    val name: String,
    val version: Int,
    val baseUrl: String,
    val domains: List<String>,
    val yaml: String,
    val enabled: Boolean,
    val pendingUpdate: Boolean,
    val credentialKeys: CredentialSpec,
    val hasCredentials: Boolean,
    val slot: Int? = null,
    val paused: Boolean = false,
    val timeoutMs: Long = 60_000L,
    val updatedAt: Long = 0L,
)

internal data class AgentAccountSummary(
    val slot: Int,
    val recipeId: String,
    val name: String,
    val baseUrl: String,
    val hasCredentials: Boolean,
    val paused: Boolean,
    val lastResult: String?,
    val lastRunAt: Long?,
    val kind: CustomKind = CustomKind.RECIPE,
)

/** AgentApi 的存储边界：生产用 CustomStore/PlatformStore，单测用内存实现。 */
internal interface AgentRepository {
    fun drafts(): List<AgentRecipeSummary>
    fun enabled(): List<AgentRecipeSummary>
    fun draft(id: String): AgentRecipeSummary?
    fun enabledById(id: String): AgentRecipeSummary?
    fun putDraft(yaml: String): AgentRecipeSummary
    fun deleteDraft(id: String): Boolean
    fun credentials(recipeId: String, origin: String): Map<String, String>
    fun setCredentials(recipeId: String, origin: String, values: Map<String, String>)
    fun allowHttpDomains(): Set<String>
    fun accounts(): List<AgentAccountSummary>

    /* 脚本：默认空实现，只支持配方的仓库可以不管 */
    fun scriptDrafts(): List<AgentScriptSummary> = emptyList()
    fun scriptsEnabled(): List<AgentScriptSummary> = emptyList()
    fun scriptDraft(id: String): AgentScriptSummary? = null
    fun scriptEnabledById(id: String): AgentScriptSummary? = null
    fun putScriptDraft(yaml: String): AgentScriptSummary = throw UnsupportedOperationException("脚本草稿不可用")
    fun deleteScriptDraft(id: String): Boolean = false
}

internal class AndroidAgentRepository(context: Context) : AgentRepository {
    private val appContext = context.applicationContext
    private val store = CustomStore(appContext)
    private val platformStore = PlatformStore(appContext)

    private fun credentialsComplete(recipe: Recipe?, recipeId: String, origin: String?): Boolean {
        if (recipe == null) return false
        val required = recipe.initiallyRequiredCredentialKeys()
        if (required.isEmpty()) return true
        if (origin.isNullOrEmpty()) return false
        val stored = store.credentialsFor(recipeId, origin)
        return required.all { !stored[it].isNullOrBlank() }
    }

    private fun draftSummary(draft: CustomDraft): AgentRecipeSummary {
        val recipe = store.parseRecipe(draft.yaml)
        val spec = recipe?.credential ?: CredentialSpec()
        return AgentRecipeSummary(
            id = draft.recipeId,
            name = draft.name,
            baseUrl = draft.baseUrl,
            yaml = draft.yaml,
            enabled = false,
            pendingUpdate = draft.pendingForEnabled,
            credentialKeys = spec,
            hasCredentials = recipe != null && credentialsComplete(recipe, draft.recipeId, recipe.origin),
            updatedAt = draft.updatedAt,
        )
    }

    private fun enabledSummary(account: CustomAccount): AgentRecipeSummary {
        val ref = AccountRef(Platform.CUSTOM, account.slot)
        val recipe = store.parseRecipe(account.yaml)
        val spec = recipe?.credential ?: CredentialSpec()
        val origin = recipe?.origin ?: NetworkGuard.originOf(account.baseUrl)
        return AgentRecipeSummary(
            id = account.recipeId,
            name = account.name,
            baseUrl = account.baseUrl,
            yaml = account.yaml,
            enabled = true,
            pendingUpdate = false,
            credentialKeys = spec,
            hasCredentials = recipe != null && credentialsComplete(recipe, account.recipeId, origin),
            slot = account.slot,
            paused = platformStore.paused(ref),
            updatedAt = account.enabledAt,
        )
    }

    private fun scriptCredentialsComplete(script: Script): Boolean {
        val required = script.requiredCredentialKeys()
        if (required.isEmpty()) return true
        val stored = store.credentialsFor(script.id, script.origin)
        return required.all { !stored[it].isNullOrBlank() }
    }

    private fun scriptDraftSummary(draft: CustomDraft): AgentScriptSummary {
        val script = runCatching { ScriptYaml.parse(draft.yaml, builtIn = false) }.getOrNull()
        val spec = script?.credential ?: CredentialSpec()
        return AgentScriptSummary(
            id = draft.recipeId,
            name = draft.name,
            version = script?.version ?: 0,
            baseUrl = draft.baseUrl,
            domains = script?.domains ?: emptyList(),
            yaml = draft.yaml,
            enabled = false,
            pendingUpdate = draft.pendingForEnabled,
            credentialKeys = spec,
            hasCredentials = script != null && scriptCredentialsComplete(script),
            timeoutMs = script?.timeoutMs ?: 60_000L,
            updatedAt = draft.updatedAt,
        )
    }

    private fun scriptEnabledSummary(account: CustomAccount): AgentScriptSummary? {
        val script = store.scriptFor(account) ?: return null
        val ref = AccountRef(Platform.CUSTOM, account.slot)
        return AgentScriptSummary(
            id = account.recipeId,
            name = account.name,
            version = script.version,
            baseUrl = account.baseUrl,
            domains = script.domains,
            yaml = account.yaml,
            enabled = true,
            pendingUpdate = false,
            credentialKeys = script.credential,
            hasCredentials = scriptCredentialsComplete(script),
            slot = account.slot,
            paused = platformStore.paused(ref),
            timeoutMs = script.timeoutMs,
            updatedAt = account.enabledAt,
        )
    }

    override fun drafts(): List<AgentRecipeSummary> =
        store.drafts().filter { it.kind == CustomKind.RECIPE }.map(::draftSummary)

    override fun enabled(): List<AgentRecipeSummary> =
        store.accounts().filter { it.kind == CustomKind.RECIPE }.map(::enabledSummary)

    override fun draft(id: String): AgentRecipeSummary? = drafts().firstOrNull { it.id == id }

    override fun enabledById(id: String): AgentRecipeSummary? = enabled().firstOrNull { it.id == id }

    override fun putDraft(yaml: String): AgentRecipeSummary = draftSummary(store.putDraft(yaml))

    override fun deleteDraft(id: String): Boolean {
        val draft = store.drafts().firstOrNull { it.recipeId == id && it.kind == CustomKind.RECIPE } ?: return false
        store.removeDraft(draft.recipeId)
        return true
    }

    override fun credentials(recipeId: String, origin: String): Map<String, String> =
        if (recipeId.startsWith(com.heybox.checkin.core.script.BUILTIN_SCRIPT_ID_PREFIX)) {
            emptyMap()
        } else {
            store.credentialsFor(recipeId, origin)
        }

    override fun setCredentials(recipeId: String, origin: String, values: Map<String, String>) {
        if (recipeId.startsWith(com.heybox.checkin.core.script.BUILTIN_SCRIPT_ID_PREFIX)) {
            throw IllegalArgumentException("内置脚本凭据不能通过 Agent 接口修改")
        }
        store.setCredentials(recipeId, origin, values)
    }

    override fun allowHttpDomains(): Set<String> = store.allowHttpDomains()

    override fun accounts(): List<AgentAccountSummary> = store.accounts().map { account ->
        val ref = AccountRef(Platform.CUSTOM, account.slot)
        val hasCredentials = when (account.kind) {
            CustomKind.RECIPE -> {
                val recipe = store.parseRecipe(account.yaml)
                val origin = recipe?.origin ?: NetworkGuard.originOf(account.baseUrl)
                recipe != null && credentialsComplete(recipe, account.recipeId, origin)
            }
            CustomKind.SCRIPT -> store.hasCredentials(ref)
        }
        AgentAccountSummary(
            slot = account.slot,
            recipeId = account.recipeId,
            name = account.name,
            baseUrl = account.baseUrl,
            hasCredentials = hasCredentials,
            paused = platformStore.paused(ref),
            lastResult = platformStore.lastResult(ref),
            lastRunAt = runCatching { platformStore.history(ref).firstOrNull()?.at }.getOrNull(),
            kind = account.kind,
        )
    }

    override fun scriptDrafts(): List<AgentScriptSummary> =
        store.drafts().filter { it.kind == CustomKind.SCRIPT }.map(::scriptDraftSummary)

    override fun scriptsEnabled(): List<AgentScriptSummary> =
        store.accounts()
            .filter { it.kind == CustomKind.SCRIPT && !it.builtin }
            .mapNotNull(::scriptEnabledSummary)

    override fun scriptDraft(id: String): AgentScriptSummary? = scriptDrafts().firstOrNull { it.id == id }

    override fun scriptEnabledById(id: String): AgentScriptSummary? = scriptsEnabled().firstOrNull { it.id == id }

    override fun putScriptDraft(yaml: String): AgentScriptSummary = scriptDraftSummary(store.putScriptDraft(yaml))

    override fun deleteScriptDraft(id: String): Boolean {
        val draft = store.drafts().firstOrNull { it.recipeId == id && it.kind == CustomKind.SCRIPT } ?: return false
        store.removeDraft(draft.recipeId)
        return true
    }
}

internal sealed interface AgentOutcome {
    data class Ok(val result: JSONObject) : AgentOutcome
    data class Failed(val error: AgentApiException) : AgentOutcome
}

/**
 * Agent 本机接口的实现：配方方法 + 脚本方法（LIST_SCRIPTS / GET_SCRIPT / PUT_SCRIPT / DELETE_SCRIPT / TEST_SCRIPT）。
 *
 * 只作用于 CUSTOM 槽位：只能写草稿，没有启用/停用方法；不回显任何凭据值。
 */
internal class AgentApi(
    private val repo: AgentRepository,
    private val appVersion: String,
    private val transport: Transport = HttpTransport,
    private val probeHttp: ProbeHttp = UrlProbeHttp,
    private val resolve: (String) -> List<InetAddress> = NetworkGuard::defaultResolve,
    private val now: () -> Long = System::currentTimeMillis,
    /** TEST_SCRIPT 的脚本执行器；生产环境由 AgentService 注入 ScriptRunner。 */
    private val runScript: (Script, Map<String, String>) -> PlatformRunResult = { _, _ ->
        PlatformRunResult.failure("脚本运行器不可用", FailureKind.OTHER)
    },
) {
    val quota = AgentProtocol.WindowQuota(now)
    private val probeDomains = mutableSetOf<String>()

    @Synchronized
    fun handle(method: String, params: JSONObject): AgentOutcome {
        val hint = targetHint(method, params)
        return try {
            quota.consume()
            val result = dispatch(method, params)
            val target = targetOf(method, params, result) ?: hint
            AgentAuditLog.record(AgentAuditEntry(now(), method, target, true, ""))
            AgentOutcome.Ok(result)
        } catch (e: AgentApiException) {
            AgentAuditLog.record(AgentAuditEntry(now(), method, hint, false, e.code))
            AgentOutcome.Failed(e)
        } catch (e: RecipeValidationException) {
            val error = AgentApiException(
                "VALIDATION_FAILED",
                e.message ?: "配方校验失败",
                JSONObject().apply {
                    put("field", e.field)
                    put("message", e.message ?: "")
                },
            )
            AgentAuditLog.record(AgentAuditEntry(now(), method, hint, false, error.code))
            AgentOutcome.Failed(error)
        } catch (e: ScriptValidationException) {
            val error = AgentApiException(
                "VALIDATION_FAILED",
                e.message ?: "脚本校验失败",
                JSONObject().apply {
                    put("field", e.field)
                    put("message", e.message ?: "")
                },
            )
            AgentAuditLog.record(AgentAuditEntry(now(), method, hint, false, error.code))
            AgentOutcome.Failed(error)
        } catch (e: Exception) {
            val error = AgentApiException("INTERNAL", "内部错误（${e.javaClass.simpleName}）")
            AgentAuditLog.record(AgentAuditEntry(now(), method, hint, false, error.code))
            AgentOutcome.Failed(error)
        }
    }

    private fun dispatch(method: String, params: JSONObject): JSONObject = when (method) {
        "PING" -> ping()
        "LIST_RECIPES" -> listRecipes()
        "GET_RECIPE" -> getRecipe(params)
        "PUT_RECIPE" -> putRecipe(params)
        "DELETE_RECIPE" -> deleteRecipe(params)
        "SET_CREDENTIAL" -> setCredential(params)
        "TEST_RECIPE" -> testRecipe(params)
        "PROBE" -> probe(params)
        "LIST_CUSTOM_ACCOUNTS" -> listCustomAccounts()
        "LIST_SCRIPTS" -> listScripts()
        "GET_SCRIPT" -> getScript(params)
        "PUT_SCRIPT" -> putScript(params)
        "DELETE_SCRIPT" -> deleteScript(params)
        "TEST_SCRIPT" -> testScript(params)
        else -> throw AgentApiException("METHOD_NOT_FOUND", "未知方法：$method")
    }

    private fun ping(): JSONObject {
        val limits = JSONObject()
            .put("requestsPerMinute", AgentProtocol.REQUESTS_PER_MINUTE)
            .put("requestsPerConnection", AgentProtocol.REQUESTS_PER_CONNECTION)
            .put("requestsPerWindow", AgentProtocol.REQUESTS_PER_WINDOW)
            .put("probeDomains", AgentProtocol.PROBE_MAX_DOMAINS)
            .put("probeRequestBytes", PROBE_MAX_REQUEST_BYTES)
            .put("probeResponseBytes", PROBE_MAX_RESPONSE_BYTES)
            .put("probeTimeoutMs", PROBE_TIMEOUT_MS)
            .put("probeRedirects", PROBE_MAX_REDIRECTS)
            .put("activeConnections", 1)
            .put("draftsMax", AgentProtocol.MAX_DRAFTS)
            .put("slotsMax", MAX_CUSTOM_SLOTS)
        return JSONObject()
            .put("app", "heybox-checkin")
            .put("version", appVersion)
            .put("protocol", AgentProtocol.PROTOCOL)
            .put("methods", stringsJson(AgentProtocol.METHODS))
            .put("limits", limits)
    }

    private fun listRecipes(): JSONObject {
        val draftsJson = JSONArray()
        for (draft in repo.drafts()) {
            draftsJson.put(
                JSONObject()
                    .put("id", draft.id)
                    .put("name", draft.name)
                    .put("baseUrl", draft.baseUrl)
                    .put("updatedAt", draft.updatedAt)
                    .put("credentialKeys", credentialKeysJson(draft.credentialKeys))
                    .put("hasCredentials", draft.hasCredentials)
                    .put("pendingUpdateForEnabled", draft.pendingUpdate),
            )
        }
        val enabledJson = JSONArray()
        for (item in repo.enabled()) {
            val slot = item.slot ?: 0
            enabledJson.put(
                JSONObject()
                    .put("slot", slot)
                    .put("id", item.id)
                    .put("name", item.name)
                    .put("baseUrl", item.baseUrl)
                    .put("hasCredentials", item.hasCredentials)
                    .put("paused", item.paused),
            )
        }
        return JSONObject()
            .put("drafts", draftsJson)
            .put("enabled", enabledJson)
            .put("slotsUsed", slotsUsed())
            .put("slotsMax", MAX_CUSTOM_SLOTS)
    }

    private fun getRecipe(params: JSONObject): JSONObject {
        val id = requireId(params)
        val draft = repo.draft(id)
        val enabled = repo.enabledById(id)
        if (draft == null && enabled == null) throw AgentApiException("NOT_FOUND", "找不到配方：$id")
        val chosen = draft ?: enabled!!
        return JSONObject()
            .put("id", id)
            .put("status", if (draft != null) "draft" else "enabled")
            .put("yaml", scrubChosenCredentials(chosen) { chosen.yaml })
            .put("enabled", enabled != null)
            .put("credentialKeys", credentialKeysJson(chosen.credentialKeys))
            .put("hasCredentials", chosen.hasCredentials)
    }

    private fun putRecipe(params: JSONObject): JSONObject {
        val yaml = requireString(params, "yaml")
        val parsed = RecipeYaml.parse(yaml)
        if (yaml.toByteArray(Charsets.UTF_8).size > 256 * 1024) {
            throw AgentApiException("VALIDATION_FAILED", "配方 YAML 超过大小上限", JSONObject().put("field", ""))
        }
        val existed = repo.draft(parsed.id) != null || repo.enabledById(parsed.id) != null
        val saved = repo.putDraft(yaml)
        return JSONObject()
            .put("id", saved.id)
            .put("name", saved.name)
            .put("baseUrl", saved.baseUrl)
            .put("status", if (existed) "draft_updated" else "draft_created")
            .put("warnings", JSONArray())
    }

    private fun deleteRecipe(params: JSONObject): JSONObject {
        val id = requireId(params)
        if (repo.draft(id) != null) {
            repo.deleteDraft(id)
            return JSONObject().put("id", id).put("deleted", true)
        }
        if (repo.enabledById(id) != null) {
            throw AgentApiException("ENABLED_RECIPE", "已启用配方不能删除；请先在 App 里停用或删除")
        }
        throw AgentApiException("NOT_FOUND", "找不到配方：$id")
    }

    private fun setCredential(params: JSONObject): JSONObject {
        val id = requireId(params)
        val recipeSummary = repo.draft(id) ?: repo.enabledById(id)
        val scriptSummary = if (recipeSummary == null) repo.scriptDraft(id) else null
        if (recipeSummary == null && scriptSummary == null) {
            if (repo.scriptEnabledById(id) != null) {
                throw AgentApiException(
                    "ENABLED_SCRIPT",
                    "已启用脚本的凭据不能通过 Agent 修改；请在 App 里修改，或先提交待确认的脚本草稿",
                )
            }
            throw AgentApiException("NOT_FOUND", "找不到配方或脚本：$id")
        }
        val spec: CredentialSpec
        val origin: String
        val label: String
        when {
            recipeSummary != null -> {
                val recipe = parseRecipe(recipeSummary)
                spec = recipe.credential
                origin = recipe.origin.takeIf { it.isNotEmpty() }
                    ?: throw AgentApiException("VALIDATION_FAILED", "配方 baseUrl 无法解析")
                label = "配方"
            }
            scriptSummary != null -> {
                val script = parseScript(scriptSummary)
                spec = script.credential
                origin = script.origin.takeIf { it.isNotEmpty() }
                    ?: throw AgentApiException("VALIDATION_FAILED", "脚本 domains 无法解析")
                label = "脚本"
            }
            else -> throw AgentApiException("NOT_FOUND", "找不到配方或脚本：$id")
        }
        val updates = LinkedHashMap<String, String>()
        val removeKeys = mutableSetOf<String>()
        val savedNames = mutableListOf<String>()
        val clearedNames = mutableListOf<String>()

        for ((kind, declared) in listOf(
            "cookies" to spec.cookies.toSet(),
            "secrets" to spec.secrets.toSet(),
        )) {
            if (!params.has(kind) || params.isNull(kind)) continue
            val obj = params.optJSONObject(kind)
                ?: throw AgentApiException("BAD_REQUEST", "参数 $kind 必须是对象")
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key !in declared) {
                    throw AgentApiException(
                        "VALIDATION_FAILED",
                        "凭据键 $key 未在${label}的 $kind 里声明",
                        JSONObject().put("field", "credential.$kind.$key"),
                    )
                }
                val value = obj.opt(key)
                if (value !is String) throw AgentApiException("BAD_REQUEST", "凭据值必须是字符串")
                if (value.isEmpty()) {
                    removeKeys += key
                    clearedNames += "$kind.$key"
                } else {
                    updates[key] = value
                    savedNames += "$kind.$key"
                }
            }
        }
        val merged = repo.credentials(id, origin).toMutableMap()
        removeKeys.forEach { merged.remove(it) }
        merged.putAll(updates)
        repo.setCredentials(id, origin, merged)
        return JSONObject()
            .put("id", id)
            .put("saved", stringsJson(savedNames))
            .put("cleared", stringsJson(clearedNames))
    }

    private fun testRecipe(params: JSONObject): JSONObject {
        val id = requireId(params)
        val summary = repo.draft(id) ?: repo.enabledById(id)
            ?: throw AgentApiException("NOT_FOUND", "找不到配方：$id")
        val recipe = parseRecipe(summary)
        val credentials = repo.credentials(id, recipe.origin)
        val run = RecipeEngine.run(
            recipe = recipe,
            credentials = credentials,
            transport = transport,
            allowHttpDomains = repo.allowHttpDomains(),
            nowMs = now(),
            slot = (summary.slot ?: 0).toLong(),
            totalTimeoutMs = 30_000L,
            resolve = resolve,
        )
        val stepsJson = JSONArray()
        for (step in run.steps) {
            val item = JSONObject()
                .put("name", step.name)
                .put("method", step.method)
                .put("ok", step.ok)
                .put("skipped", step.skipped)
                .put("savedKeys", stringsJson(step.savedKeys))
                .put("http", step.httpStatus ?: JSONObject.NULL)
            step.note?.let { item.put("note", scrub(credentials, it)) }
            stepsJson.put(item)
        }
        val rewardsJson = JSONObject()
        run.rewards.forEach { (key, value) -> rewardsJson.put(key, value) }
        val result = JSONObject()
            .put("success", run.success)
            .put("steps", stepsJson)
            .put("summary", scrub(credentials, run.summary))
            .put("rewards", rewardsJson)
            .put("balance", run.balance ?: JSONObject.NULL)
        if (run.success) {
            result.put("error", JSONObject.NULL)
        } else {
            val error = JSONObject()
                .put("code", run.errorKind?.key ?: "other")
                .put("message", scrub(credentials, run.error ?: run.summary))
                .put("step", run.steps.lastOrNull { !it.ok && !it.skipped }?.name ?: "")
            result.put("error", error)
        }
        return result
    }

    private fun listScripts(): JSONObject {
        val draftsJson = JSONArray()
        for (draft in repo.scriptDrafts()) {
            draftsJson.put(
                JSONObject()
                    .put("id", draft.id)
                    .put("name", draft.name)
                    .put("version", draft.version)
                    .put("baseUrl", draft.baseUrl)
                    .put("domains", stringsJson(draft.domains))
                    .put("updatedAt", draft.updatedAt)
                    .put("credentialKeys", credentialKeysJson(draft.credentialKeys))
                    .put("hasCredentials", draft.hasCredentials)
                    .put("pendingUpdateForEnabled", draft.pendingUpdate),
            )
        }
        val enabledJson = JSONArray()
        for (item in repo.scriptsEnabled()) {
            val slot = item.slot ?: 0
            enabledJson.put(
                JSONObject()
                    .put("slot", slot)
                    .put("id", item.id)
                    .put("name", item.name)
                    .put("version", item.version)
                    .put("baseUrl", item.baseUrl)
                    .put("domains", stringsJson(item.domains))
                    .put("hasCredentials", item.hasCredentials)
                    .put("paused", item.paused),
            )
        }
        return JSONObject()
            .put("drafts", draftsJson)
            .put("enabled", enabledJson)
            .put("slotsUsed", slotsUsed())
            .put("slotsMax", MAX_CUSTOM_SLOTS)
    }

    private fun getScript(params: JSONObject): JSONObject {
        val id = requireId(params)
        val draft = repo.scriptDraft(id)
        val enabled = repo.scriptEnabledById(id)
        if (draft == null && enabled == null) throw AgentApiException("NOT_FOUND", "找不到脚本：$id")
        val chosen = draft ?: enabled!!
        val script = parseScript(chosen)
        return JSONObject()
            .put("id", id)
            .put("status", if (draft != null) "draft" else "enabled")
            .put("yaml", scrubScriptCredentials(chosen) { chosen.yaml })
            .put("enabled", enabled != null)
            .put("version", script.version)
            .put("domains", stringsJson(script.domains))
            .put("timeoutMs", script.timeoutMs)
            .put("credentialKeys", credentialKeysJson(script.credential))
            .put("hasCredentials", chosen.hasCredentials)
    }

    private fun putScript(params: JSONObject): JSONObject {
        val yaml = requireString(params, "yaml")
        if (yaml.toByteArray(Charsets.UTF_8).size > 256 * 1024) {
            throw AgentApiException("VALIDATION_FAILED", "脚本 YAML 超过大小上限", JSONObject().put("field", ""))
        }
        val parsed = ScriptYaml.parse(yaml, builtIn = false)
        val existed = repo.scriptDraft(parsed.id) != null || repo.scriptEnabledById(parsed.id) != null
        val saved = repo.putScriptDraft(yaml)
        return JSONObject()
            .put("id", saved.id)
            .put("name", saved.name)
            .put("version", saved.version)
            .put("baseUrl", saved.baseUrl)
            .put("domains", stringsJson(saved.domains))
            .put("status", if (existed) "draft_updated" else "draft_created")
            .put("warnings", stringsJson(scriptWarnings(parsed)))
    }

    /** PUT_SCRIPT 的非致命提示：未使用/未声明的凭据键、未出现的域名、用户脚本误用写回凭据。 */
    private fun scriptWarnings(script: Script): List<String> {
        val warnings = mutableListOf<String>()
        val source = script.script
        val declared = script.credential.allKeys.toSet()
        val refs = LinkedHashSet<String>()
        Regex("host\\s*\\.\\s*credentials\\s*\\.\\s*([A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*)")
            .findAll(source)
            .mapTo(refs) { it.groupValues[1] }
        Regex("host\\s*\\.\\s*credentials\\s*\\[\\s*['\"]([A-Za-z0-9_.-]+)['\"]\\s*\\]")
            .findAll(source)
            .mapTo(refs) { it.groupValues[1] }
        for (key in script.credential.cookies) {
            if (key !in refs) warnings += "凭据键 $key 声明了但脚本里没用到"
        }
        for (key in script.credential.secrets) {
            if (key !in refs) warnings += "凭据键 $key 声明了但脚本里没用到"
        }
        refs.filter { it !in declared }.sorted().forEach { key ->
            warnings += "脚本引用了未声明的凭据键 $key"
        }
        for (host in script.domains) {
            if (!source.contains(host, ignoreCase = true)) {
                warnings += "域名 $host 声明了但脚本里没出现"
            }
        }
        if (Regex("\\bhost\\s*\\.\\s*updateCredential\\b").containsMatchIn(source)) {
            warnings += "用户脚本不能写回凭据，host.updateCredential 会报错"
        }
        return warnings
    }

    private fun deleteScript(params: JSONObject): JSONObject {
        val id = requireId(params)
        if (repo.scriptDraft(id) != null) {
            repo.deleteScriptDraft(id)
            return JSONObject().put("id", id).put("deleted", true)
        }
        if (repo.scriptEnabledById(id) != null) {
            throw AgentApiException("ENABLED_SCRIPT", "已启用脚本不能删除；请先在 App 里停用或删除")
        }
        throw AgentApiException("NOT_FOUND", "找不到脚本：$id")
    }

    private fun testScript(params: JSONObject): JSONObject {
        val id = requireId(params)
        val summary = repo.scriptDraft(id) ?: repo.scriptEnabledById(id)
            ?: throw AgentApiException("NOT_FOUND", "找不到脚本：$id")
        val script = parseScript(summary)
        val credentials = repo.credentials(id, script.origin)
        val run = runScript(script, credentials)
        val tasksJson = JSONObject()
        run.tasks.forEach { (key, value) -> tasksJson.put(key, value) }
        val rewardsJson = JSONObject()
        run.rewards.forEach { (key, value) -> rewardsJson.put(key, value) }
        val result = JSONObject()
            .put("success", run.success)
            .put("summary", scrub(credentials, run.summary))
            .put("tasks", tasksJson)
            .put("rewards", rewardsJson)
            .put("balance", run.balance ?: JSONObject.NULL)
        if (run.success) {
            result.put("error", JSONObject.NULL)
        } else {
            val error = JSONObject()
                .put("code", run.errorKind?.key ?: "other")
                .put("message", scrub(credentials, run.error ?: run.summary))
            result.put("error", error)
        }
        return result
    }

    private fun probe(params: JSONObject): JSONObject {
        val method = if (params.has("method") && !params.isNull("method")) {
            val value = params.opt("method") as? String ?: throw AgentApiException("BAD_REQUEST", "参数 method 必须是字符串")
            value
        } else {
            "GET"
        }
        val url = requireString(params, "url")
        val headers = LinkedHashMap<String, String>()
        if (params.has("headers") && !params.isNull("headers")) {
            val obj = params.optJSONObject("headers")
                ?: throw AgentApiException("BAD_REQUEST", "参数 headers 必须是对象")
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = obj.opt(key)
                if (value !is String) throw AgentApiException("BAD_REQUEST", "请求头 $key 的值必须是字符串")
                headers[key] = value
            }
        }
        val body = when {
            !params.has("body") || params.isNull("body") -> null
            else -> params.opt("body") as? String
                ?: throw AgentApiException("BAD_REQUEST", "参数 body 必须是字符串或 null")
        }
        val probe = Probe(allowHttpDomains = repo.allowHttpDomains(), http = probeHttp, resolve = resolve)
        val result = try {
            probe.execute(ProbeRequest(method = method, url = url, headers = headers, body = body), probeDomains)
        } catch (e: ProbeException) {
            throw AgentApiException(e.code, e.message ?: "探针失败")
        }
        val headersJson = JSONObject()
        result.headers.forEach { (key, value) -> headersJson.put(key, value) }
        return JSONObject()
            .put("url", result.url)
            .put("status", result.status)
            .put("headers", headersJson)
            .put("body", result.body)
            .put("truncated", result.truncated)
    }

    private fun listCustomAccounts(): JSONObject {
        val accounts = JSONArray()
        for (item in repo.accounts()) {
            accounts.put(
                JSONObject()
                    .put("slot", item.slot)
                    .put("kind", if (item.kind == CustomKind.SCRIPT) "script" else "recipe")
                    .put("recipeId", item.recipeId)
                    .put("name", item.name)
                    .put("baseUrl", item.baseUrl)
                    .put("hasCredentials", item.hasCredentials)
                    .put("paused", item.paused)
                    .put("lastResult", item.lastResult ?: JSONObject.NULL)
                    .put("lastRunAt", item.lastRunAt ?: JSONObject.NULL),
            )
        }
        return JSONObject().put("accounts", accounts)
    }

    /* ------------------------------------------------------------ 工具 */

    private fun slotsUsed(): Int = repo.accounts().map { it.slot }.toSet().size

    private fun parseScript(summary: AgentScriptSummary): Script = try {
        ScriptYaml.parse(summary.yaml, builtIn = false)
    } catch (e: ScriptValidationException) {
        throw AgentApiException(
            "VALIDATION_FAILED",
            e.message ?: "脚本校验失败",
            JSONObject().apply { put("field", e.field); put("message", e.message ?: "") },
        )
    }

    private fun parseRecipe(summary: AgentRecipeSummary): Recipe = try {
        RecipeYaml.parse(summary.yaml)
    } catch (e: RecipeValidationException) {
        throw AgentApiException(
            "VALIDATION_FAILED",
            e.message ?: "配方校验失败",
            JSONObject().apply { put("field", e.field); put("message", e.message ?: "") },
        )
    }

    private fun requireId(params: JSONObject): String {
        val id = requireString(params, "id")
        if (id.length > 80) throw AgentApiException("BAD_REQUEST", "参数 id 过长")
        return id
    }

    private fun requireString(params: JSONObject, key: String): String {
        if (!params.has(key) || params.isNull(key)) {
            throw AgentApiException("BAD_REQUEST", "缺少参数：$key")
        }
        val value = params.opt(key)
        if (value !is String) throw AgentApiException("BAD_REQUEST", "参数 $key 必须是字符串")
        if (value.isBlank()) throw AgentApiException("BAD_REQUEST", "参数 $key 不能为空")
        return value
    }

    private fun credentialKeysJson(spec: CredentialSpec): JSONObject = JSONObject()
        .put("cookies", stringsJson(spec.cookies))
        .put("secrets", stringsJson(spec.secrets))

    private fun stringsJson(values: List<String>): JSONArray {
        val array = JSONArray()
        values.forEach { array.put(it) }
        return array
    }

    /** TEST_RECIPE 结果里的文本再按该配方凭据值脱敏一遍，以免回显到响应里。 */
    private fun scrub(credentials: Map<String, String>, text: String): String =
        AppLog.withRuntimeSecrets(credentials.values.toList()) { AppLog.redact(text) }

    private fun scrubChosenCredentials(summary: AgentRecipeSummary, block: () -> String): String {
        val recipe = runCatching { RecipeYaml.parse(summary.yaml) }.getOrNull()
        val origin = recipe?.origin
        val credentials = if (origin != null) repo.credentials(summary.id, origin) else emptyMap()
        return scrub(credentials, block())
    }

    private fun scrubScriptCredentials(summary: AgentScriptSummary, block: () -> String): String {
        val script = runCatching { ScriptYaml.parse(summary.yaml, builtIn = false) }.getOrNull()
        val credentials = if (script != null) repo.credentials(summary.id, script.origin) else emptyMap()
        return scrub(credentials, block())
    }

    private fun targetHint(method: String, params: JSONObject): String = when (method) {
        "PROBE" -> runCatching { URI(params.optString("url")).host }.getOrNull() ?: ""
        else -> if (params.has("id") && !params.isNull("id")) params.optString("id").take(80) else ""
    }

    private fun targetOf(method: String, params: JSONObject, result: JSONObject): String? = when (method) {
        "PROBE" -> runCatching { URI(params.optString("url")).host }.getOrNull()
        "PUT_RECIPE" -> result.optString("id").takeIf { it.isNotBlank() }
        "LIST_RECIPES", "LIST_SCRIPTS", "LIST_CUSTOM_ACCOUNTS", "PING" -> ""
        else -> result.optString("id").takeIf { it.isNotBlank() } ?: targetHint(method, params)
    }
}
