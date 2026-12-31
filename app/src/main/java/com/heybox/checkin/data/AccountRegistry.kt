package com.heybox.checkin.data

import android.content.Context

/**
 * 一个签到账号的引用：平台 + 槽位。
 *
 * 小黑盒的账号仍由 [SessionStore] 按槽位管理（升级路径不动），
 * 新平台的账号由 [PlatformStore] 管理；对外统一用这个引用指代。
 */
data class AccountRef(
    val platform: Platform,
    val slot: Int,
) {
    val id: String get() = "${platform.id}:$slot"

    /** 进程内互斥与闹钟 requestCode 用的整数编码。 */
    val lockCode: Int
        get() = if (platform == Platform.CUSTOM) {
            CUSTOM_LOCK_BASE + slot * 10
        } else {
            platform.ordinal * 10 + slot
        }

    companion object {
        fun heybox(slot: Int): AccountRef = AccountRef(Platform.HEYBOX, slot)

        fun parse(raw: String?): AccountRef? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split(':')
            if (parts.size != 2) return null
            val platform = Platform.entries.firstOrNull { it.id == parts[0] } ?: return null
            val slot = parts[1].toIntOrNull() ?: return null
            if (slot !in 0 until maxSlots(platform)) return null
            return AccountRef(platform, slot)
        }
    }
}

/** 界面用的一份统一账号摘要。 */
data class AccountEntry(
    val ref: AccountRef,
    /** 用户备注优先，其次平台昵称，最后「平台名 + 序号」。 */
    val label: String,
    val platform: Platform,
    val slot: Int,
    val expired: Boolean,
    val paused: Boolean,
    val hasCredentials: Boolean,
    /** 凭据什么时候到期（毫秒时间戳）；平台不给这个头就是 null。 */
    val expiresAt: Long? = null,
    /** 用户备注原文；搜索时用，显示仍优先 [label]。 */
    val alias: String = "",
    /** 平台给的昵称；搜索时用，显示仍优先 [label]。 */
    val displayName: String? = null,
    /** 平台账号 id；只用于搜索，不在界面展示。 */
    val accountId: String? = null,
)

/**
 * 账号总表：小黑盒账号 + 新平台账号合成一份列表。
 *
 * 界面、调度、看门狗都从这里取账号，避免各处再判断「这是哪个平台的槽位」。
 */
object AccountRegistry {

    /** 所有账号，按平台顺序、槽位顺序排列——用户拖过就按他拖的顺序。 */
    fun all(context: Context): List<AccountEntry> {
        val heybox = SessionStore(context).accounts().map { meta ->
            val store = SessionStore(context, meta.slot)
            AccountEntry(
                ref = AccountRef.heybox(meta.slot),
                label = meta.alias,
                platform = Platform.HEYBOX,
                slot = meta.slot,
                expired = store.sessionExpired(),
                paused = store.paused(),
                hasCredentials = store.hasCredentials(),
                alias = meta.alias,
                accountId = meta.heyboxId,
            )
        }
        val store = PlatformStore(context)
        val others = store.accountSummaries().map { summary ->
            AccountEntry(
                ref = summary.ref,
                label = summary.label,
                platform = summary.ref.platform,
                slot = summary.ref.slot,
                expired = summary.expired,
                paused = summary.paused,
                hasCredentials = store.hasCookies(summary.ref),
                expiresAt = store.expiresAt(summary.ref),
                alias = summary.alias,
                displayName = summary.displayName,
                accountId = summary.accountId,
            )
        }
        val customStore = CustomStore(context)
        val custom = customStore.accounts().map { account ->
            val ref = AccountRef(Platform.CUSTOM, account.slot)
            AccountEntry(
                ref = ref,
                label = accountLabel(account.alias, account.name, "${Platform.CUSTOM.label} ${account.slot + 1}"),
                platform = Platform.CUSTOM,
                slot = account.slot,
                expired = store.expired(ref),
                paused = store.paused(ref),
                hasCredentials = customStore.hasCredentials(ref),
                expiresAt = store.expiresAt(ref),
                alias = account.alias,
                displayName = account.name,
                accountId = account.recipeId,
            )
        }
        return applyOrder(SessionStore(context).accountOrder(), heybox + others + custom)
    }

    /**
     * 按用户拖出来的顺序排。
     *
     * 没拖过（顺序为空）就按平台、槽位排；顺序里没有的账号（新加的）排到最后，
     * 彼此保持原来的先后——`sortedBy` 是稳定排序，所以新加的不会乱跳。
     */
    private fun applyOrder(order: List<String>, entries: List<AccountEntry>): List<AccountEntry> {
        if (order.isEmpty()) return entries
        val rank = order.withIndex().associate { (index, id) -> id to index }
        return entries.sortedBy { rank[it.ref.id] ?: Int.MAX_VALUE }
    }

    /** 记住用户拖出来的顺序；只存当前还在的账号，删掉的自动清掉。 */
    fun setOrder(context: Context, refs: List<AccountRef>) {
        SessionStore(context).setAccountOrder(refs.map { it.id })
    }

    /**
     * 今天的执行状态：桌面小组件、磁贴、执行中通知都从这里取。
     *
     * 以前每处各判一遍「今天签没签」，抄着抄着就飘了；现在只有这一份口径。
     */
    internal fun todayTargets(
        context: Context,
        now: Long = System.currentTimeMillis(),
    ): List<AccountTarget> = targets(all(context)) { ref -> todayRecord(context, ref, now) }

    /** 今天还没签成的账号：首页「执行 N」、磁贴与「立即执行」快捷方式都用它。 */
    internal fun pendingRefs(
        context: Context,
        now: Long = System.currentTimeMillis(),
    ): List<AccountRef> = pendingTargets(todayTargets(context, now)).map { it.ref }

    /** 今天还能跑的账号（含已完成的）：首页「一键执行」用它。 */
    internal fun runnableRefs(
        context: Context,
        now: Long = System.currentTimeMillis(),
    ): List<AccountRef> = runnableTargets(todayTargets(context, now)).map { it.ref }

    /** 当天进度：已完成几个、总共几个。 */
    internal fun todayProgress(
        context: Context,
        now: Long = System.currentTimeMillis(),
    ): TodayProgress = progressOf(todayTargets(context, now))

    /** 账号的稳定身份：小黑盒是 heyboxId，新平台是登录时记下的 accountId。 */
    fun identity(context: Context, ref: AccountRef): String? = when (ref.platform) {
        Platform.HEYBOX ->
            SessionStore(context, ref.slot).accounts().firstOrNull { it.slot == ref.slot }?.heyboxId
        Platform.CUSTOM ->
            CustomStore(context).accounts().firstOrNull { it.slot == ref.slot }?.recipeId
        else ->
            PlatformStore(context).accounts().firstOrNull { it.ref == ref }?.accountId
    }

    /** 某个平台已经用掉的槽位数。 */
    fun countFor(context: Context, platform: Platform): Int =
        all(context).count { it.platform == platform }

    /** 某平台下一个空槽位；满了返回 null。 */
    fun freeSlot(context: Context, platform: Platform): Int? {
        // 以前每个槽位都把账号表重读一遍：槽位数 × 账号数 = 十几次 JSON 解析。
        // 读一次就够。
        val used = all(context).filter { it.platform == platform }.map { it.slot }.toSet()
        return (0 until maxSlots(platform)).firstOrNull { it !in used }
    }

    /* ------------------------------------------------------------ 读写代理 */

    /** 账号的历史；小黑盒读自己的槽位，新平台读 PlatformStore。 */
    fun history(context: Context, ref: AccountRef): List<RunRecord> = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).history()
        else -> PlatformStore(context).history(ref)
    }

    /** 任何一个账号的历史数据损坏过（解析失败）就返回 true；自检要逐账号看，不只看当前槽位。 */
    fun historyCorrupted(context: Context): Boolean =
        all(context).any { entry ->
            when (entry.platform) {
                Platform.HEYBOX -> SessionStore(context, entry.slot).historyCorrupted()
                else -> PlatformStore(context).historyCorrupted(entry.ref)
            }
        }

    /**
     * 当天那条记录。
     *
     * 走各平台单独存的那份（`KEY_TODAY_RECORD`），不再把整年历史翻一遍。
     */
    fun todayRecord(context: Context, ref: AccountRef, now: Long = System.currentTimeMillis()): RunRecord? =
        when (ref.platform) {
            Platform.HEYBOX -> SessionStore(context, ref.slot).todayRecord(now)
            else -> PlatformStore(context).todayRecord(ref, now)
        }

    /**
     * 已经解析过的历史；没解析过是 null。
     *
     * 界面用它决定是「直接显示」还是「先显示个空的、等后台解析」。
     */
    fun cachedHistory(context: Context, ref: AccountRef): List<RunRecord>? =
        when (ref.platform) {
            Platform.HEYBOX -> SessionStore(context, ref.slot).cachedHistory()
            else -> PlatformStore(context).cachedHistory(ref)
        }

    /**
     * 预热历史缓存：把各账号的历史先在后台解析好。
     *
     * 记录页、详情页、导出都要整年历史。以前是「打开页面时在主线程解析」，
     * 一次 365 条 × 十几个账号，冷启动后第一眼就是卡一下。
     * 挪到后台预热，之后再问就是零成本。
     */
    suspend fun warmHistories(context: Context) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        all(context).forEach { history(context, it.ref) }
    }

    fun saveRun(context: Context, ref: AccountRef, record: RunRecord) = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).saveRun(record)
        else -> PlatformStore(context).saveRun(ref, record)
    }

    fun lastResult(context: Context, ref: AccountRef): String? = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).lastResult()
        else -> PlatformStore(context).lastResult(ref)
    }

    fun setLastResult(context: Context, ref: AccountRef, value: String) = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).setLastResult(value)
        else -> PlatformStore(context).setLastResult(ref, value)
    }

    /** 上次执行停在哪个阶段；诊断与「卡住了」排查靠它。 */
    fun lastStage(context: Context, ref: AccountRef): String? = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).lastStage()
        else -> PlatformStore(context).lastStage(ref)
    }

    fun setLastStage(context: Context, ref: AccountRef, value: String) = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).setLastStage(value)
        else -> PlatformStore(context).setLastStage(ref, value)
    }

    fun nextTrigger(context: Context, ref: AccountRef): Long = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).nextTrigger()
        else -> PlatformStore(context).nextTrigger(ref)
    }

    fun setNextTrigger(context: Context, ref: AccountRef, ms: Long) = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).setNextTrigger(ms)
        else -> PlatformStore(context).setNextTrigger(ref, ms)
    }

    /** 下次执行是哪种排班；见 [NextKind]。界面靠它区分主闹钟 / 重试 / 补签。 */
    fun nextKind(context: Context, ref: AccountRef): String = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).nextKind()
        else -> PlatformStore(context).nextKind(ref)
    }

    fun setNextKind(context: Context, ref: AccountRef, kind: String) = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).setNextKind(kind)
        else -> PlatformStore(context).setNextKind(ref, kind)
    }

    fun paused(context: Context, ref: AccountRef): Boolean = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).paused()
        else -> PlatformStore(context).paused(ref)
    }

    fun setPaused(context: Context, ref: AccountRef, paused: Boolean) = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).setPaused(paused)
        else -> PlatformStore(context).setPaused(ref, paused)
    }

    /**
     * 给账号起个名字。
     *
     * 空名字表示「不要备注」：显示时回落到平台给的昵称（小黑盒没有昵称，
     * 回落到「账号 N」）。
     */
    fun setAlias(context: Context, ref: AccountRef, alias: String) = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context).setAccountAlias(ref.slot, alias)
        Platform.CUSTOM -> CustomStore(context).setAlias(ref, alias)
        else -> PlatformStore(context).setAlias(ref, alias)
    }

    fun expired(context: Context, ref: AccountRef): Boolean = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).sessionExpired()
        else -> PlatformStore(context).expired(ref)
    }

    fun markExpired(context: Context, ref: AccountRef) = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).markSessionExpired()
        else -> PlatformStore(context).markExpired(ref)
    }

    fun clearExpired(context: Context, ref: AccountRef) = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).clearSessionExpired()
        else -> PlatformStore(context).clearExpired(ref)
    }

    fun hasCredentials(context: Context, ref: AccountRef): Boolean = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).hasCredentials()
        Platform.CUSTOM -> CustomStore(context).hasCredentials(ref)
        else -> PlatformStore(context).hasCookies(ref)
    }

    /**
     * 凭据什么时候到期（毫秒时间戳）。
     *
     * 只有服务端给了 `Max-Age` / `Expires` 的平台才有；小黑盒没有这概念。
     */
    fun expiresAt(context: Context, ref: AccountRef): Long? = when (ref.platform) {
        Platform.HEYBOX -> null
        else -> PlatformStore(context).expiresAt(ref)
    }

    fun ranToday(context: Context, ref: AccountRef, day: Int = todayKey()): Boolean = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).ranToday(day)
        else -> PlatformStore(context).ranToday(ref, day)
    }

    fun markRanToday(context: Context, ref: AccountRef, day: Int = todayKey()) = when (ref.platform) {
        Platform.HEYBOX -> SessionStore(context, ref.slot).markRanToday(day)
        else -> PlatformStore(context).markRanToday(ref, day)
    }

    /** 平台自己的选项；小黑盒用三个分享开关，不走这里。 */
    fun options(context: Context, ref: AccountRef): PlatformOptions =
        if (ref.platform == Platform.HEYBOX) PlatformOptions()
        else PlatformStore(context).options(ref)

    fun setOptions(context: Context, ref: AccountRef, options: PlatformOptions) {
        if (ref.platform == Platform.HEYBOX) return
        PlatformStore(context).setOptions(ref, options)
    }

    /** 平台凭据；小黑盒不在这里。自定义配方返回 cookies + secrets 的合并表。 */
    fun cookies(context: Context, ref: AccountRef): Map<String, String>? = when (ref.platform) {
        Platform.HEYBOX -> null
        Platform.CUSTOM -> CustomStore(context).credentials(ref)
        else -> PlatformStore(context).cookies(ref)
    }

    /**
     * 执行中刷新过的凭据写回。
     *
     * 内置平台沿用 PlatformStore（森空岛等）；自定义配方写到独立的 [CustomStore]，
     * 同时支持 Set-Cookie 与显式 save_credential 的 secret 写回。
     */
    fun saveRefreshedCredentials(
        context: Context,
        ref: AccountRef,
        cookies: Map<String, String>?,
        secrets: Map<String, String>?,
        expiresAt: Long?,
    ) {
        if (ref.platform == Platform.CUSTOM) {
            val updates = LinkedHashMap<String, String>()
            cookies?.let { updates.putAll(it) }
            secrets?.let { updates.putAll(it) }
            if (updates.isNotEmpty()) CustomStore(context).updateCredentials(ref, updates)
        } else if (cookies != null) {
            PlatformStore(context).saveCookies(ref, cookies, expiresAt = expiresAt)
        } else if (expiresAt != null) {
            PlatformStore(context).setExpiresAt(ref, expiresAt)
        }
    }

    fun todayKey(): Int = todayKey(System.currentTimeMillis())

    fun todayKey(now: Long): Int {
        val calendar = java.util.Calendar.getInstance().apply { timeInMillis = now }
        return calendar.get(java.util.Calendar.YEAR) * 10000 +
            (calendar.get(java.util.Calendar.MONTH) + 1) * 100 +
            calendar.get(java.util.Calendar.DAY_OF_MONTH)
    }

    fun sameLocalDay(a: Long, b: Long): Boolean {
        val ca = java.util.Calendar.getInstance().apply { timeInMillis = a }
        val cb = java.util.Calendar.getInstance().apply { timeInMillis = b }
        return ca.get(java.util.Calendar.YEAR) == cb.get(java.util.Calendar.YEAR) &&
            ca.get(java.util.Calendar.DAY_OF_YEAR) == cb.get(java.util.Calendar.DAY_OF_YEAR)
    }
}
