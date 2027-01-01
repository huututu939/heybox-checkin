package com.heybox.checkin.data

import android.content.Context
import com.heybox.checkin.BuildConfig
import com.heybox.checkin.core.AppInfo
import com.heybox.checkin.core.HeyboxConfig
import com.heybox.checkin.core.SessionInfo
import com.heybox.checkin.core.platform.mihoyo.MihoyoDevice
import com.heybox.checkin.core.platform.skland.SklandDevice

internal class MigrationSnapshotException(message: String) : Exception(message)

internal data class LocalAccount(
    val platform: Platform,
    val slot: Int,
    val accountId: String,
    val label: String,
)

internal data class PlannedAccount(
    val account: MigrationAccount,
    val target: AccountRef?,
    val action: Action,
) {
    enum class Action { ADD, UPDATE, SKIP }
}

internal data class MigrationPlan(val accounts: List<PlannedAccount>) {
    val addedCount: Int get() = accounts.count { it.action == PlannedAccount.Action.ADD }
    val updatedCount: Int get() = accounts.count { it.action == PlannedAccount.Action.UPDATE }
    val skipped: List<PlannedAccount> get() = accounts.filter { it.action == PlannedAccount.Action.SKIP }
    val restoredAccounts: List<PlannedAccount> get() = accounts.filter { it.action != PlannedAccount.Action.SKIP }
    val totalDays: Int get() = restoredAccounts.sumOf { it.account.records.size }
}

/**
 * 纯函数：把迁移包里的账号对到本机槽位。
 *
 * 同一平台 + 同一账号 id 已存在就原地更新；否则找该平台最低空槽（要把本次前面已经
 * 分配出去的槽算进去）；两个槽都满了就跳过，等用户在界面上看到提示。
 */
internal object MigrationPlanner {

    fun build(local: List<LocalAccount>, payload: MigrationPayload): MigrationPlan {
        val identities = local.associateBy { it.platform to it.accountId }.toMutableMap()
        val usedSlots: MutableMap<Platform, MutableSet<Int>> = local.groupBy({ it.platform }, { it.slot })
            .mapValues { (_, slots) -> slots.toMutableSet() }
            .toMutableMap()
        val planned = ArrayList<PlannedAccount>(payload.accounts.size)
        payload.accounts.forEach { account ->
            val key = account.platform to account.accountId
            val existing = identities[key]
            if (existing != null) {
                planned += PlannedAccount(
                    account = account,
                    target = AccountRef(account.platform, existing.slot),
                    action = PlannedAccount.Action.UPDATE,
                )
                return@forEach
            }
            val slots = usedSlots.getOrPut(account.platform) { mutableSetOf() }
            val free = (0 until maxSlots(account.platform)).firstOrNull { it !in slots }
            if (free == null) {
                planned += PlannedAccount(account, null, PlannedAccount.Action.SKIP)
            } else {
                slots += free
                val ref = AccountRef(account.platform, free)
                planned += PlannedAccount(account, ref, PlannedAccount.Action.ADD)
                identities[key] = LocalAccount(account.platform, free, account.accountId, account.label)
            }
        }
        return MigrationPlan(planned)
    }

    /**
     * 导入后的账号顺序：迁移包里的顺序映射到新槽位，迁移包里的账号补在后面，
     * 本机原有但迁移包里没有的账号留在最后。
     */
    fun order(local: List<LocalAccount>, payload: MigrationPayload, plan: MigrationPlan): List<AccountRef> {
        val refByKey = HashMap<String, AccountRef>()
        plan.accounts.forEach { planned ->
            planned.target?.let { ref ->
                refByKey["${planned.account.platform.id}:${planned.account.accountId}"] = ref
            }
        }
        val inPackage = plan.accounts.map { "${it.account.platform.id}:${it.account.accountId}" }.toSet()
        val result = ArrayList<AccountRef>()
        payload.order.forEach { key -> refByKey[key]?.let { if (it !in result) result += it } }
        plan.accounts.forEach { planned ->
            planned.target?.let { if (it !in result) result += it }
        }
        local.forEach { account ->
            val key = "${account.platform.id}:${account.accountId}"
            if (key !in inPackage) {
                val ref = AccountRef(account.platform, account.slot)
                if (ref !in result) result += ref
            }
        }
        return result
    }
}

/** 当前设备上的账号摘要（给迁移计划与顺序映射用）。 */
internal fun localMigrationAccounts(context: Context): List<LocalAccount> =
    AccountRegistry.all(context).mapNotNull { entry ->
        val accountId = AccountRegistry.identity(context, entry.ref) ?: return@mapNotNull null
        LocalAccount(
            platform = entry.platform,
            slot = entry.slot,
            accountId = accountId,
            label = entry.label,
        )
    }

internal object MigrationSnapshot {

    /**
     * 收集本机可迁移的数据。凭据读不出来时直接抛错，宁可不让用户导出一个缺账号的包。
     *
     * 不带走：设备指纹令牌、官方 App 身份、机型/屏宽、运行态/重试/通知去重/收件箱/更新检查。
     */
    fun capture(context: Context, now: Long = System.currentTimeMillis()): MigrationPayload {
        val global = SessionStore(context)
        val accounts = ArrayList<MigrationAccount>()
        global.accounts().forEach { meta ->
            val store = SessionStore(context, meta.slot)
            val session = store.storedSession()
                ?: throw MigrationSnapshotException("小黑盒账号「${meta.alias}」的登录凭据读取失败")
            accounts += MigrationAccount(
                platform = Platform.HEYBOX,
                slot = meta.slot,
                accountId = meta.heyboxId,
                displayName = null,
                alias = meta.alias,
                paused = store.paused(),
                expiresAt = null,
                heybox = MigrationHeyboxCredential(
                    heyboxId = session.heyboxId,
                    pkey = session.pkey,
                    deviceId = session.deviceId,
                    tokenId = session.tokenId,
                ),
                cookies = null,
                options = null,
                shares = store.enabledShares(),
                records = store.history(),
            )
        }
        val platformStore = PlatformStore(context)
        platformStore.accounts().forEach { meta ->
            val cookies = platformStore.cookies(meta.ref)
                ?: throw MigrationSnapshotException("${meta.platform.label} 账号的登录凭据读取失败")
            accounts += MigrationAccount(
                platform = meta.platform,
                slot = meta.slot,
                accountId = meta.accountId,
                displayName = meta.displayName,
                alias = meta.alias,
                paused = platformStore.paused(meta.ref),
                expiresAt = platformStore.expiresAt(meta.ref),
                heybox = null,
                cookies = cookies,
                options = platformStore.options(meta.ref),
                shares = emptySet(),
                records = platformStore.history(meta.ref),
            )
        }
        val customStore = CustomStore(context)
        customStore.accounts().forEach { account ->
            val ref = AccountRef(Platform.CUSTOM, account.slot)
            val cookies = customStore.credentials(ref) ?: emptyMap()
            accounts += MigrationAccount(
                platform = Platform.CUSTOM,
                slot = account.slot,
                accountId = account.recipeId,
                displayName = account.name,
                alias = account.alias,
                paused = platformStore.paused(ref),
                expiresAt = null,
                heybox = null,
                cookies = cookies,
                options = null,
                shares = emptySet(),
                records = platformStore.history(ref),
                recipeYaml = if (account.kind == CustomKind.SCRIPT) {
                    if (account.builtin) null else account.yaml
                } else {
                    account.yaml
                },
                script = if (account.kind == CustomKind.SCRIPT) {
                    MigrationScript(builtin = account.builtin, version = account.scriptVersion)
                } else {
                    null
                },
            )
        }
        val shared = SettingsExport.read(context, global)
        val push = PushKind.entries.mapNotNull { kind ->
            val url = global.pushUrl(kind)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            MigrationPush(
                kind = kind,
                url = url,
                secret = global.pushSecret(kind)?.takeIf { it.isNotBlank() },
                enabled = global.pushEnabled(kind),
            )
        }
        val order = global.accountOrder().mapNotNull { raw ->
            val ref = AccountRef.parse(raw) ?: return@mapNotNull null
            val accountId = AccountRegistry.identity(context, ref) ?: return@mapNotNull null
            accountKey(ref.platform, accountId)
        }.distinct()
        val deviceIds = buildMap {
            MihoyoDevice.stored(context)?.let { put("mihoyo", it) }
            SklandDevice.stored(context)?.let { put("skland", it) }
        }
        return MigrationPayload(
            version = BuildConfig.VERSION_NAME,
            createdAt = now,
            accounts = accounts,
            settings = MigrationSettings(
                scheduled = shared.scheduled,
                startHour = shared.startHour,
                endHour = shared.endHour,
                windowBias = shared.windowBias,
                hideFromRecents = shared.hideFromRecents,
                appearance = shared.appearance,
                successNotify = shared.successNotify,
                nightQuiet = shared.nightQuiet,
                pushDigest = shared.pushDigest,
                push = push,
            ),
            order = order,
            deviceIds = deviceIds,
            achievements = AchievementStore(context).stored(),
        )
    }
}

internal data class MigrationImportResult(
    val added: Int,
    val updated: Int,
    val skipped: List<String>,
    val failed: List<String>,
    val restoredDays: Int,
    val pushChannels: Int,
)

internal object MigrationImport {

    fun apply(context: Context, payload: MigrationPayload, plan: MigrationPlan): MigrationImportResult {
        val now = System.currentTimeMillis()
        val platformStore = PlatformStore(context)
        var added = 0
        var updated = 0
        var restoredDays = 0
        val failed = ArrayList<String>()
        plan.restoredAccounts.forEach { planned ->
            val target = planned.target ?: return@forEach
            val account = planned.account
            val wasAdd = planned.action == PlannedAccount.Action.ADD
            try {
                val newDays = when (account.platform) {
                    Platform.HEYBOX -> importHeybox(context, account, target.slot, wasAdd, now)
                    Platform.CUSTOM -> importCustom(context, platformStore, account, target.slot, wasAdd, now)
                    else -> importPlatform(platformStore, account, target, wasAdd, now)
                }
                restoredDays += newDays
                if (wasAdd) added++ else updated++
            } catch (e: Exception) {
                // 不把凭据或 payload 写进日志；只记失败账号标签给界面
                failed += account.label
            }
        }
        applySettings(context, payload.settings)
        payload.achievements?.let { AchievementStore(context).merge(it) }
        if (payload.order.isNotEmpty()) {
            val refs = MigrationPlanner.order(localMigrationAccounts(context), payload, plan)
            if (refs.isNotEmpty()) AccountRegistry.setOrder(context, refs)
        }
        payload.deviceIds["mihoyo"]?.let { MihoyoDevice.restore(context, it) }
        payload.deviceIds["skland"]?.let { SklandDevice.restore(context, it) }
        return MigrationImportResult(
            added = added,
            updated = updated,
            skipped = plan.skipped.map { it.account.label },
            failed = failed,
            restoredDays = restoredDays,
            pushChannels = payload.settings.push.size,
        )
    }

    private fun importHeybox(
        context: Context,
        account: MigrationAccount,
        slot: Int,
        wasAdd: Boolean,
        now: Long,
    ): Int {
        val credential = account.heybox ?: throw IllegalStateException("缺少小黑盒凭据")
        val store = SessionStore(context, slot)
        val existingDays = store.history().map { dayKey(it.at) }.toSet()
        try {
            val device = SessionStore.deviceInfo().copy(widthDp = SessionStore.screenWidthDp(context))
            store.save(
                HeyboxConfig(
                    session = SessionInfo(
                        heyboxId = credential.heyboxId,
                        pkey = credential.pkey,
                        deviceId = credential.deviceId,
                        tokenId = credential.tokenId,
                    ),
                    device = device,
                    app = AppInfo(),
                ),
            )
            store.upsertAccount(
                slot = slot,
                heyboxId = credential.heyboxId,
                alias = account.alias.takeIf { it.isNotBlank() },
                now = now,
            ) ?: throw IllegalStateException("槽位已被占用")
            store.setPaused(account.paused)
            SessionStore.SHARE_TASK_IDS.forEach { id ->
                store.setShareTaskEnabled(id, id in account.shares)
            }
            val newDays = account.records.count { dayKey(it.at) !in existingDays }
            if (account.records.isNotEmpty()) store.mergeHistory(account.records)
            return newDays
        } catch (e: Exception) {
            if (wasAdd) runCatching { store.removeAccount(slot) }
            throw e
        }
    }

    private fun importCustom(
        context: Context,
        platformStore: PlatformStore,
        account: MigrationAccount,
        slot: Int,
        wasAdd: Boolean,
        now: Long,
    ): Int {
        val customStore = CustomStore(context)
        val ref = AccountRef(Platform.CUSTOM, slot)
        val existingDays = platformStore.history(ref).map { dayKey(it.at) }.toSet()
        val scriptMeta = account.script
        val script = if (scriptMeta != null) {
            if (scriptMeta.builtin) {
                com.heybox.checkin.core.script.BuiltinScripts.find(context, account.accountId)
                    ?.takeIf { it.version == scriptMeta.version }
                    ?: throw IllegalStateException("内置脚本不存在或版本不匹配")
            } else {
                val yaml = account.recipeYaml ?: throw IllegalStateException("缺少用户脚本内容")
                val parsed = runCatching {
                    com.heybox.checkin.core.script.ScriptYaml.parse(yaml, builtIn = false)
                }.getOrNull() ?: throw IllegalStateException("用户脚本校验失败")
                if (parsed.id != account.accountId || parsed.version != scriptMeta.version) {
                    throw IllegalStateException("用户脚本 id 或版本不一致")
                }
                parsed
            }
        } else {
            null
        }
        val recipe = if (script == null) {
            val yaml = account.recipeYaml ?: throw IllegalStateException("缺少自定义配方结构")
            try {
                com.heybox.checkin.core.recipe.RecipeYaml.parse(yaml)
            } catch (e: Exception) {
                throw IllegalStateException("自定义配方校验失败")
            }
        } else {
            null
        }
        try {
            if (script != null) {
                val yaml = if (scriptMeta!!.builtin) "" else account.recipeYaml.orEmpty()
                customStore.enableScript(script, yaml, slot, builtin = scriptMeta.builtin)
                    ?: throw IllegalStateException("自定义槽位不可用")
            } else {
                customStore.enable(recipe!!, account.recipeYaml.orEmpty(), slot)
                    ?: throw IllegalStateException("自定义槽位不可用")
            }
            customStore.setAlias(ref, account.alias)
            val credentialId = if (script != null) script.id else recipe!!.id
            val origin = if (script != null) script.origin else recipe!!.origin
            customStore.setCredentials(credentialId, origin, account.cookies.orEmpty())
            platformStore.setPaused(ref, account.paused)
            platformStore.clearExpired(ref)
            platformStore.clearExpiresAt(ref)
            platformStore.resetRetry(ref)
            val newDays = account.records.count { dayKey(it.at) !in existingDays }
            if (account.records.isNotEmpty()) platformStore.mergeHistory(ref, account.records)
            return newDays
        } catch (e: Exception) {
            if (wasAdd) {
                runCatching { customStore.remove(ref) }
                runCatching { platformStore.remove(ref) }
            }
            throw e
        }
    }

    private fun importPlatform(
        store: PlatformStore,
        account: MigrationAccount,
        target: AccountRef,
        wasAdd: Boolean,
        now: Long,
    ): Int {
        val cookies = account.cookies ?: throw IllegalStateException("缺少平台凭据")
        val existingDays = store.history(target).map { dayKey(it.at) }.toSet()
        val ref = store.upsert(
            platform = account.platform,
            slot = target.slot,
            accountId = account.accountId,
            displayName = account.displayName,
            alias = account.alias.takeIf { it.isNotBlank() },
            now = now,
        ) ?: throw IllegalStateException("槽位已被占用")
        try {
            if (ref != target) throw IllegalStateException("账号已存在于其它槽位")
            store.saveCookies(ref, cookies, displayName = account.displayName, expiresAt = account.expiresAt)
            if (account.expiresAt == null) store.clearExpiresAt(ref)
            account.options?.let { store.setOptions(ref, it.migratedFor(account.platform)) }
            store.setPaused(ref, account.paused)
            val newDays = account.records.count { dayKey(it.at) !in existingDays }
            if (account.records.isNotEmpty()) store.mergeHistory(ref, account.records)
            return newDays
        } catch (e: Exception) {
            if (wasAdd) runCatching { store.remove(ref) }
            throw e
        }
    }

    private fun applySettings(context: Context, settings: MigrationSettings) {
        val store = SessionStore(context)
        store.setScheduled(settings.scheduled)
        store.setWindow(settings.startHour, settings.endHour)
        store.setWindowBias(settings.windowBias)
        store.setHideFromRecents(settings.hideFromRecents)
        store.setAppearance(settings.appearance)
        store.setSuccessNotify(settings.successNotify)
        store.setNightQuiet(settings.nightQuiet)
        store.setPushDigest(settings.pushDigest)
        PushKind.entries.forEach { kind ->
            store.setPushUrl(kind, null)
            store.setPushSecret(kind, null)
            store.setPushEnabled(kind, false)
            store.clearPushResult(kind)
        }
        settings.push.forEach { channel ->
            val url = channel.url ?: return@forEach
            if (PushWebhooks.byKind(channel.kind).validate(url) != null) return@forEach
            store.setPushUrl(channel.kind, url)
            store.setPushSecret(channel.kind, channel.secret)
            store.setPushEnabled(channel.kind, channel.enabled)
            store.clearPushResult(channel.kind)
        }
    }
}
