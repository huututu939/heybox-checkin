package com.heybox.checkin.data

import org.json.JSONArray
import org.json.JSONObject

internal const val MIGRATION_APP = "heybox-checkin"
internal const val MIGRATION_SCHEMA = 2
/** 兼容旧版盒签发出的 schema 1 迁移包；新版一律写 schema 2。 */
private const val MIGRATION_MIN_SCHEMA = 1
internal const val MIGRATION_MAX_BYTES = 16 * 1024 * 1024

internal data class MigrationHeyboxCredential(
    val heyboxId: String,
    val pkey: String,
    val deviceId: String,
    val tokenId: String,
)

internal data class MigrationScript(
    val builtin: Boolean,
    val version: Int,
)

internal data class MigrationAccount(
    val platform: Platform,
    val slot: Int,
    val accountId: String,
    val displayName: String?,
    val alias: String,
    val paused: Boolean,
    val expiresAt: Long?,
    /** 小黑盒的账号级凭据；其它平台为 null。 */
    val heybox: MigrationHeyboxCredential?,
    /** 其它平台的 Cookie；小黑盒为 null。 */
    val cookies: Map<String, String>?,
    /** 其它平台的账号选项；小黑盒为 null。 */
    val options: PlatformOptions?,
    /** 小黑盒槽位启用的分享任务 id；其它平台为空。 */
    val shares: Set<String>,
    val records: List<RunRecord>,
    /** 自定义配方或用户脚本的 YAML 结构；内置脚本与其它平台为 null。 */
    val recipeYaml: String? = null,
    /** 自定义脚本的元信息；配方与其它平台为 null。 */
    val script: MigrationScript? = null,
) {
    val label: String
        get() = alias.ifBlank {
            displayName?.takeIf { it.isNotBlank() } ?: "${platform.label} ${slot + 1}"
        }
}

internal data class MigrationPush(
    val kind: PushKind,
    val url: String?,
    val secret: String?,
    val enabled: Boolean,
)

internal data class MigrationSettings(
    val scheduled: Boolean,
    val startHour: Int,
    val endHour: Int,
    val windowBias: String,
    val hideFromRecents: Boolean,
    val appearance: String,
    val successNotify: Boolean,
    val nightQuiet: Boolean,
    val pushDigest: Boolean,
    val push: List<MigrationPush>,
)

internal data class MigrationPayload(
    val version: String,
    val createdAt: Long,
    val accounts: List<MigrationAccount>,
    val settings: MigrationSettings,
    /** 按 `platform:accountId` 记录的用户拖拽顺序。 */
    val order: List<String>,
    /** 米游社 / 森空岛的随机设备 id；沿用它们才能和带过来的登录态对上。 */
    val deviceIds: Map<String, String>,
    /** 成就进度与年度归档；旧版本迁移包没有这一项。 */
    val achievements: AchievementStored? = null,
)

/**
 * 迁移包内容的编解码与校验。
 *
 * 和现有历史备份一样手写 org.json：不引入反射序列化，R8 不需要额外 keep 规则。
 * 迁移包里有凭据，解析时严格校验结构；但单条记录字段不可信时按备份那套规则丢弃，
 * 不把垃圾写进历史。
 */
internal object MigrationPackage {

    private val MAX_ACCOUNTS = MAX_ACCOUNTS_TOTAL
    private const val MAX_ACCOUNT_ID = 80
    private const val MAX_ALIAS = 20
    private const val MAX_NAME = 40
    private const val MAX_COOKIE_KEYS = 256
    private const val MAX_COOKIE_KEY = 128
    private const val MAX_COOKIE_VALUE = 16_384
    private const val MAX_PKEY = 2_048
    private const val MAX_TOKEN = 512
    private const val MAX_DEVICE_ID = 128
    private const val MAX_SECRET = 512
    private const val MAX_VERSION = 40

    sealed interface Inspection {
        data class Valid(val payload: MigrationPayload) : Inspection
        data class Unsupported(val schema: Int) : Inspection
        data object Invalid : Inspection
    }

    fun encode(payload: MigrationPayload): String = toJson(payload).toString(2)

    fun inspect(text: String): Inspection {
        if (text.isEmpty() || text.toByteArray(Charsets.UTF_8).size > MIGRATION_MAX_BYTES) {
            return Inspection.Invalid
        }
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return Inspection.Invalid
        if (root.optString("app") != MIGRATION_APP) return Inspection.Invalid
        val schema = root.optInt("schema", -1)
        if (schema !in MIGRATION_MIN_SCHEMA..MIGRATION_SCHEMA) return Inspection.Unsupported(schema)
        val payload = runCatching { parse(root) }.getOrNull() ?: return Inspection.Invalid
        return Inspection.Valid(payload)
    }

    fun decode(text: String): MigrationPayload? = (inspect(text) as? Inspection.Valid)?.payload

    /* ------------------------------------------------------------ 编码 */

    private fun toJson(payload: MigrationPayload): JSONObject = JSONObject().apply {
        put("app", MIGRATION_APP)
        put("schema", MIGRATION_SCHEMA)
        put("version", payload.version.take(MAX_VERSION))
        put("createdAt", payload.createdAt)
        put(
            "accounts",
            JSONArray().apply {
                payload.accounts
                    .sortedWith(compareBy({ it.platform.ordinal }, { it.slot }))
                    .forEach { account ->
                        put(
                            JSONObject().apply {
                                put("platform", account.platform.id)
                                put("slot", account.slot)
                                put("accountId", account.accountId)
                                account.displayName?.takeIf { it.isNotBlank() }?.let { put("displayName", it) }
                                put("alias", account.alias)
                                put("paused", account.paused)
                                account.expiresAt?.let { put("expiresAt", it) }
                                if (account.platform == Platform.HEYBOX) {
                                    val credential = account.heybox
                                    if (credential != null) {
                                        put(
                                            "credential",
                                            JSONObject().apply {
                                                put("heyboxId", credential.heyboxId)
                                                put("pkey", credential.pkey)
                                                put("deviceId", credential.deviceId)
                                                put("tokenId", credential.tokenId)
                                            },
                                        )
                                    }
                                    put("shares", JSONArray(account.shares.toList()))
                                } else {
                                    put(
                                        "credential",
                                        JSONObject().apply {
                                            account.cookies.orEmpty().forEach { (name, value) -> put(name, value) }
                                        },
                                    )
                                    account.options?.let { put("options", it.toJson()) }
                                    account.recipeYaml?.let { put("recipe", it) }
                                    account.script?.let { script ->
                                        put(
                                            "script",
                                            JSONObject().apply {
                                                put("builtin", script.builtin)
                                                put("version", script.version)
                                            },
                                        )
                                    }
                                }
                                put(
                                    "records",
                                    JSONArray().apply {
                                        account.records.sortedBy { it.at }.forEach { put(it.toJsonObject()) }
                                    },
                                )
                            },
                        )
                    }
            },
        )
        put(
            "settings",
            JSONObject().apply {
                put("scheduled", payload.settings.scheduled)
                put("startHour", payload.settings.startHour)
                put("endHour", payload.settings.endHour)
                put("windowBias", payload.settings.windowBias)
                put("hideFromRecents", payload.settings.hideFromRecents)
                put("appearance", payload.settings.appearance)
                put("successNotify", payload.settings.successNotify)
                put("nightQuiet", payload.settings.nightQuiet)
                put("pushDigest", payload.settings.pushDigest)
                put(
                    "push",
                    JSONArray().apply {
                        payload.settings.push.forEach { channel ->
                            put(
                                JSONObject().apply {
                                    put("kind", channel.kind.key)
                                    channel.url?.let { put("url", it) }
                                    channel.secret?.let { put("secret", it) }
                                    put("enabled", channel.enabled)
                                },
                            )
                        }
                    },
                )
            },
        )
        put("order", JSONArray(payload.order))
        put(
            "deviceIds",
            JSONObject().apply {
                payload.deviceIds.forEach { (key, value) -> put(key, value) }
            },
        )
        payload.achievements?.let { achievements ->
            put("achievements", JSONObject(AchievementCodec.encode(achievements)))
        }
    }

    /* ------------------------------------------------------------ 解码 */

    private fun parse(root: JSONObject): MigrationPayload? {
        val version = root.optString("version").trim().take(MAX_VERSION)
        val createdAt = root.optLong("createdAt")
        if (createdAt <= 0L) return null
        val accountsArray = root.optJSONArray("accounts") ?: return null
        if (accountsArray.length() > MAX_ACCOUNTS) return null
        val accounts = ArrayList<MigrationAccount>(accountsArray.length())
        val seenIdentities = HashSet<String>()
        val seenSlots = HashSet<String>()
        for (index in 0 until accountsArray.length()) {
            val item = accountsArray.optJSONObject(index) ?: return null
            val account = parseAccount(item) ?: return null
            if (!seenIdentities.add("${account.platform.id}:${account.accountId}")) return null
            if (!seenSlots.add("${account.platform.id}:${account.slot}")) return null
            accounts += account
        }
        val settingsObject = root.optJSONObject("settings") ?: return null
        val settings = parseSettings(settingsObject) ?: return null
        val payloadKeys = accounts.map { "${it.platform.id}:${it.accountId}" }.toSet()
        val order = root.optJSONArray("order")?.let { array ->
            buildList {
                for (index in 0 until array.length()) {
                    val key = array.optString(index).trim()
                    if (key.isNotEmpty() && key in payloadKeys && key !in this) add(key)
                }
            }
        }.orEmpty()
        val deviceIds = root.optJSONObject("deviceIds")?.let { obj ->
            buildMap {
                for (key in listOf("mihoyo", "skland")) {
                    val value = obj.optString(key).trim()
                    if (value.isNotEmpty() && value.length <= MAX_DEVICE_ID) put(key, value)
                }
            }
        }.orEmpty()
        val achievements = root.optJSONObject("achievements")?.let {
            AchievementCodec.decode(it.toString())
        }
        return MigrationPayload(
            version = version,
            createdAt = createdAt,
            accounts = accounts,
            settings = settings,
            order = order,
            deviceIds = deviceIds,
            achievements = achievements,
        )
    }

    private fun parseAccount(item: JSONObject): MigrationAccount? {
        val platform = Platform.entries.firstOrNull { it.id == item.optString("platform") } ?: return null
        val slot = item.optInt("slot", -1)
        if (slot !in 0 until maxSlots(platform)) return null
        val accountId = item.optString("accountId").trim()
        if (accountId.isEmpty() || accountId.length > MAX_ACCOUNT_ID) return null
        val displayName = item.optString("displayName").trim().takeIf { it.isNotEmpty() }?.take(MAX_NAME)
        val alias = item.optString("alias").trim().take(MAX_ALIAS)
        val paused = item.optBoolean("paused", false)
        val expiresAt = if (item.has("expiresAt") && !item.isNull("expiresAt")) {
            item.optLong("expiresAt").takeIf { it > 0L } ?: return null
        } else {
            null
        }
        val credential = item.optJSONObject("credential") ?: return null
        val heybox: MigrationHeyboxCredential?
        val cookies: Map<String, String>?
        val options: PlatformOptions?
        val shares: Set<String>
        val recipeYaml: String?
        val script: MigrationScript?
        if (platform == Platform.HEYBOX) {
            val heyboxId = credential.optString("heyboxId").trim()
            val pkey = credential.optString("pkey")
            if (heyboxId.isEmpty() || heyboxId != accountId) return null
            if (pkey.isEmpty() || pkey.length > MAX_PKEY) return null
            val deviceId = credential.optString("deviceId").take(MAX_DEVICE_ID)
            val tokenId = credential.optString("tokenId").take(MAX_TOKEN)
            heybox = MigrationHeyboxCredential(heyboxId, pkey, deviceId, tokenId)
            cookies = null
            options = null
            recipeYaml = null
            script = null
            val sharesArray = item.optJSONArray("shares")
            shares = buildSet {
                if (sharesArray != null) {
                    for (index in 0 until sharesArray.length()) {
                        val id = sharesArray.optString(index)
                        if (id in SessionStore.SHARE_TASK_IDS) add(id)
                    }
                }
            }
        } else {
            if (credential.length() > MAX_COOKIE_KEYS) return null
            val map = buildMap {
                credential.keys().forEach { name ->
                    if (name.isEmpty() || name.length > MAX_COOKIE_KEY) return@forEach
                    val value = credential.optString(name)
                    if (value.isNotEmpty() && value.length <= MAX_COOKIE_VALUE) put(name, value)
                }
            }
            if (map.isEmpty() && platform != Platform.CUSTOM) return null
            if (platform == Platform.CUSTOM) {
                val scriptObj = item.optJSONObject("script")
                if (scriptObj != null) {
                    val builtin = scriptObj.optBoolean("builtin", false)
                    val version = scriptObj.optInt("version", 0)
                    if (version <= 0) return null
                    if (builtin) {
                        script = MigrationScript(builtin = true, version = version)
                        recipeYaml = null
                    } else {
                        val yaml = item.optString("recipe")
                        if (yaml.isBlank() || yaml.length > 256 * 1024) return null
                        val parsed = runCatching {
                            com.heybox.checkin.core.script.ScriptYaml.parse(yaml, builtIn = false)
                        }.getOrNull() ?: return null
                        if (parsed.id != accountId || parsed.version != version) return null
                        script = MigrationScript(builtin = false, version = version)
                        recipeYaml = yaml
                    }
                } else {
                    val recipe = item.optString("recipe")
                    if (recipe.isBlank() || recipe.length > 256 * 1024) return null
                    val parsed = runCatching {
                        com.heybox.checkin.core.recipe.RecipeYaml.parse(recipe)
                    }.getOrNull() ?: return null
                    if (parsed.id != accountId) return null
                    recipeYaml = recipe
                    script = null
                }
            } else {
                recipeYaml = null
                script = null
            }
            heybox = null
            cookies = map
            options = if (item.has("options") && !item.isNull("options")) {
                val obj = item.optJSONObject("options") ?: return null
                PlatformOptions.fromJson(obj.toString()).migratedFor(platform)
            } else {
                null
            }
            shares = emptySet()
        }
        val records = parseRecords(item.optJSONArray("records"), platform) ?: return null
        return MigrationAccount(
            platform = platform,
            slot = slot,
            accountId = accountId,
            displayName = displayName,
            alias = alias,
            paused = paused,
            expiresAt = expiresAt,
            heybox = heybox,
            cookies = cookies,
            options = options,
            shares = shares,
            records = records,
            recipeYaml = recipeYaml,
            script = script,
        )
    }

    private fun parseRecords(array: JSONArray?, platform: Platform): List<RunRecord>? {
        if (array == null) return emptyList()
        if (array.length() > MAX_IMPORT_RECORDS) return null
        val byDay = LinkedHashMap<Int, RunRecord>()
        for (index in 0 until array.length()) {
            val record = array.optJSONObject(index)?.let { runRecordFromJson(it, rejectFuture = true) }
                ?: continue
            if (record.platform != platform.id) continue
            byDay[dayKey(record.at)] = record
        }
        return byDay.values.sortedBy { it.at }
    }

    private fun parseSettings(obj: JSONObject): MigrationSettings? {
        val startHour = obj.optInt("startHour", SessionStore.DEFAULT_START_HOUR).coerceIn(0, 23)
        val endHour = obj.optInt("endHour", SessionStore.DEFAULT_END_HOUR).coerceIn(startHour + 1, 24)
        val bias = obj.optString("windowBias").takeIf { it == SessionStore.WINDOW_BIAS_EARLY }
            ?: SessionStore.WINDOW_BIAS_UNIFORM
        val appearance = obj.optString("appearance").takeIf { it in setOf("auto", "light", "dark") } ?: "auto"
        val push = ArrayList<MigrationPush>()
        val pushArray = obj.optJSONArray("push")
        if (pushArray != null) {
            if (pushArray.length() > PushKind.entries.size) return null
            val seen = HashSet<PushKind>()
            for (index in 0 until pushArray.length()) {
                val channel = pushArray.optJSONObject(index) ?: continue
                val kind = PushKind.entries.firstOrNull { it.key == channel.optString("kind") } ?: continue
                if (!seen.add(kind)) continue
                val url = channel.optString("url").trim().takeIf { it.isNotEmpty() } ?: continue
                if (url.length > 2_048) continue
                if (PushWebhooks.byKind(kind).validate(url) != null) continue
                val secret = channel.optString("secret").trim().takeIf { it.isNotEmpty() }?.take(MAX_SECRET)
                push += MigrationPush(
                    kind = kind,
                    url = url,
                    secret = secret,
                    enabled = channel.optBoolean("enabled", false),
                )
            }
        }
        return MigrationSettings(
            scheduled = obj.optBoolean("scheduled", false),
            startHour = startHour,
            endHour = endHour,
            windowBias = bias,
            hideFromRecents = obj.optBoolean("hideFromRecents", false),
            appearance = appearance,
            successNotify = obj.optBoolean("successNotify", true),
            nightQuiet = obj.optBoolean("nightQuiet", false),
            pushDigest = obj.optBoolean("pushDigest", false),
            push = push,
        )
    }
}
