package com.heybox.checkin.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.heybox.checkin.core.AppInfo
import com.heybox.checkin.core.DeviceInfo
import com.heybox.checkin.core.HeyboxConfig
import com.heybox.checkin.core.HeyboxSign
import com.heybox.checkin.core.SessionInfo
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 登录态落盘。pkey 与设备令牌等价于账号凭据，用 Android Keystore 的 AES-GCM 加密后存 SharedPreferences。
 * 不引入 androidx.security，减少依赖面。
 */
class SessionStore(context: Context, val slot: Int = readCurrentSlot(context)) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * 历史单独一个 prefs 文件。
     *
     * 一年的记录有上百 KB，和账号设置挤在同一个文件里：每写一次设置
     * （签到时每个阶段都要写一次）都要把整份 XML 重写一遍，
     * 而暂停时系统还要等这些写落盘——那是主线程上的卡顿。
     */
    private val historyPrefs = appContext.getSharedPreferences(HISTORY_PREFS_NAME, Context.MODE_PRIVATE)

    init {
        ensureMigrated()
    }

    /**
     * 账号级 prefs key：槽位 0 沿用旧 key（升级零迁移），槽位 1 用 a1_ 前缀。
     * 账号列表、当前槽位、外观、时段、推送、收件箱等设备级设置不走这里。
     */
    private fun key(base: String): String = accountKey(base, slot)

    fun save(config: HeyboxConfig) {
        // 加密失败必须抛出来：静默写 null 等价于删掉登录态，而登录页还会以为成功。
        // 四个密文全部拿到才提交，中途失败一个也不能把前面的落下去。
        val heyboxId = encryptOrThrow(config.session.heyboxId)
        val pkey = encryptOrThrow(config.session.pkey)
        val deviceId = encryptOrThrow(config.session.deviceId)
        val token = encryptOrThrow(config.session.tokenId)
        prefs.edit()
            .putString(key(KEY_HEYBOX_ID), heyboxId)
            .putString(key(KEY_PKEY), pkey)
            .putString(key(KEY_DEVICE_ID), deviceId)
            .putString(key(KEY_TOKEN), token)
            .putString(KEY_MODEL, config.device.model)
            .putString(KEY_OS, config.device.osVersion)
            .putString(KEY_WIDTH_DP, config.device.widthDp)
            .putBoolean(key(KEY_EXPIRED), false)
            .apply()
    }

    fun load(): HeyboxConfig? {
        val heyboxId = decrypt(prefs.getString(key(KEY_HEYBOX_ID), null)) ?: return null
        val pkey = decrypt(prefs.getString(key(KEY_PKEY), null)) ?: return null
        return HeyboxConfig(
            session = SessionInfo(
                heyboxId = heyboxId,
                pkey = pkey,
                // 官方 App 在同一台手机上登录时，优先用它的真实 device_id / 原生令牌；
                // 没有就回退到盒签自己登录时保存的值。
                deviceId = officialDeviceId() ?: decrypt(prefs.getString(key(KEY_DEVICE_ID), null)) ?: "",
                tokenId = officialToken() ?: decrypt(prefs.getString(key(KEY_TOKEN), null)) ?: "",
            ),
            device = DeviceInfo(
                model = prefs.getString(KEY_MODEL, null) ?: "",
                osVersion = prefs.getString(KEY_OS, null) ?: "",
                // 老版本没存过宽度，读不到就按 360 兜底，和以前行为一致
                widthDp = prefs.getString(KEY_WIDTH_DP, null) ?: "360",
            ),
            app = AppInfo(shaderVersion = shaderVersion()),
        )
    }

    /**
     * 迁移导出用：只读本机存的登录凭据，不被官方 App 身份覆盖。
     *
     * [load] 会优先用官方 App 的 device_id / token，那些绑定旧设备，不能带走；
     * 这里只取盒签自己登录时存下来的那一份。
     */
    internal fun storedSession(): SessionInfo? {
        val heyboxId = decrypt(prefs.getString(key(KEY_HEYBOX_ID), null)) ?: return null
        val pkey = decrypt(prefs.getString(key(KEY_PKEY), null)) ?: return null
        return SessionInfo(
            heyboxId = heyboxId,
            pkey = pkey,
            deviceId = decrypt(prefs.getString(key(KEY_DEVICE_ID), null)) ?: "",
            tokenId = decrypt(prefs.getString(key(KEY_TOKEN), null)) ?: "",
        )
    }

    fun clear() {
        prefs.edit().clear().apply()
        historyPrefs.edit().clear().apply()
        HistoryCache.invalidateAll()
    }

    /* ---------------------------------------------------------------- 账号列表 */

    /** 账号列表（不含凭据）；旧数据的迁移在 init 的 [ensureMigrated] 里完成。 */
    internal fun accounts(): List<AccountMeta> = decodeAccounts(prefs.getString(KEY_ACCOUNTS, null))

    fun accountSlots(): List<Int> = accounts().map { it.slot }

    /**
     * 今日页的账号顺序（`AccountRef.id` 列表）。
     *
     * 用户长按拖过才有内容；没拖过就是空列表，各平台按自己的槽位排。
     * 一键执行也按这个顺序跑——排序不只是好看。
     */
    internal fun accountOrder(): List<String> =
        prefs.getString(KEY_ACCOUNT_ORDER, "").orEmpty()
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    internal fun setAccountOrder(ids: List<String>) {
        prefs.edit().putString(KEY_ACCOUNT_ORDER, ids.joinToString("\n")).apply()
    }

    internal fun accountSummaries(): List<AccountSummary> {
        val current = currentSlot()
        return accounts().map { meta ->
            AccountSummary(
                slot = meta.slot,
                heyboxId = meta.heyboxId,
                alias = meta.alias,
                expired = prefs.getBoolean(accountKey(KEY_EXPIRED, meta.slot), false),
                current = meta.slot == current,
                paused = prefs.getBoolean(accountKey(KEY_PAUSED, meta.slot), false),
            )
        }
    }

    fun accountAlias(slot: Int): String =
        accounts().firstOrNull { it.slot == slot }?.alias ?: defaultAccountAlias(slot)

    fun currentSlot(): Int = prefs.getInt(KEY_CURRENT_SLOT, 0).coerceIn(0, MAX_ACCOUNTS - 1)

    fun setCurrentSlot(slot: Int) =
        prefs.edit().putInt(KEY_CURRENT_SLOT, slot.coerceIn(0, MAX_ACCOUNTS - 1)).apply()

    fun findSlotByHeyboxId(heyboxId: String): Int? =
        accounts().firstOrNull { it.heyboxId == heyboxId }?.slot

    /** 是否还有任意账号；只看账号列表，不解密凭据。 */
    fun hasAnyAccount(): Boolean = accounts().isNotEmpty()

    /**
     * 登录成功后把账号登记到目标槽位。
     * 同一个 heybox_id 已在另一个槽位时直接返回那个槽位；目标槽位被别的账号占用时返回 null。
     */
    fun upsertAccount(
        slot: Int,
        heyboxId: String,
        alias: String? = null,
        now: Long = System.currentTimeMillis(),
    ): Int? {
        val list = accounts().toMutableList()
        list.firstOrNull { it.heyboxId == heyboxId && it.slot != slot }?.let { return it.slot }
        if (list.any { it.slot == slot && it.heyboxId != heyboxId }) return null
        val existing = list.firstOrNull { it.slot == slot }
        val meta = AccountMeta(
            slot = slot,
            heyboxId = heyboxId,
            alias = alias?.trim()?.take(20)?.takeIf { it.isNotEmpty() }
                ?: existing?.alias
                ?: defaultAccountAlias(slot),
            addedAt = existing?.addedAt ?: now,
        )
        list.removeAll { it.slot == slot }
        list += meta
        prefs.edit().putString(KEY_ACCOUNTS, encodeAccounts(list.sortedBy { it.slot })).apply()
        return slot
    }

    /**
     * 给小黑盒账号起个名字。
     *
     * 空名字表示「不要备注」：显示时回落到「账号 N」。所以这里不能空串直接
     * 返回——那会让用户没法把备注撤掉。
     */
    fun setAccountAlias(slot: Int, alias: String) {
        val trimmed = normalizeAlias(alias).ifEmpty { defaultAccountAlias(slot) }
        val list = accounts().map { if (it.slot == slot) it.copy(alias = trimmed) else it }
        prefs.edit().putString(KEY_ACCOUNTS, encodeAccounts(list)).apply()
    }

    /** 退出一个账号：清掉该槽位的凭据、记录、排程与重试预算，不动全局设置和另一个账号。 */
    fun removeAccount(slot: Int) {
        val removedId = accounts().firstOrNull { it.slot == slot }?.heyboxId
        val editor = prefs.edit()
        val historyEditor = historyPrefs.edit()
        ACCOUNT_KEYS.forEach { base ->
            editor.remove(accountKey(base, slot))
            historyEditor.remove(accountKey(base, slot))
        }
        editor.apply()
        historyEditor.apply()
        HistoryCache.invalidate(accountKey(KEY_RUN_HISTORY, slot))
        val remaining = accounts().filterNot { it.slot == slot }
        prefs.edit().putString(KEY_ACCOUNTS, encodeAccounts(remaining)).apply()
        // 重新登录同一个号时，备份恢复提示应该还能再出现一次
        if (removedId != null) {
            val handled = prefs.getStringSet(KEY_BACKUP_HANDLED, emptySet()).orEmpty() - removedId
            prefs.edit().putStringSet(KEY_BACKUP_HANDLED, handled).apply()
        }
        if (currentSlot() == slot) setCurrentSlot(remaining.firstOrNull()?.slot ?: 0)
        // 槽位被删后可能换号：清掉旧账号攒着的汇总结果，别让同槽位的新账号继承它
        clearPushEntry(AccountRef.heybox(slot).id)
    }

    /** 旧版只有一份裸 key 的凭据：升级后登记为槽位 0，设置当前账号。 */
    private fun ensureMigrated() {
        if (prefs.contains(KEY_ACCOUNTS)) return
        val heyboxId = decrypt(prefs.getString(KEY_HEYBOX_ID, null)) ?: return
        val meta = AccountMeta(0, heyboxId, defaultAccountAlias(0), System.currentTimeMillis())
        val editor = prefs.edit()
            .putString(KEY_ACCOUNTS, encodeAccounts(listOf(meta)))
            .putInt(KEY_CURRENT_SLOT, 0)
        // 旧版只有一个「问过没有」的布尔值：把它转成这个账号的 handled 标记
        if (prefs.getBoolean(KEY_BACKUP_PROMPTED, false)) {
            editor.putStringSet(KEY_BACKUP_HANDLED, setOf(heyboxId))
        }
        editor.apply()
    }

    /** 只清账号凭据，保留定时、外观等偏好：登录过期后重登不用重新设置一遍。 */
    fun clearCredentials() = prefs.edit()
        .remove(key(KEY_HEYBOX_ID))
        .remove(key(KEY_PKEY))
        .remove(key(KEY_DEVICE_ID))
        .remove(key(KEY_TOKEN))
        .apply()

    fun markSessionExpired() = prefs.edit().putBoolean(key(KEY_EXPIRED), true).apply()

    fun sessionExpired(): Boolean = prefs.getBoolean(key(KEY_EXPIRED), false)

    fun clearSessionExpired() = prefs.edit().putBoolean(key(KEY_EXPIRED), false).apply()

    /** 只判断凭据是否存在，不触发 Keystore 解密；开机重排闹钟时用。 */
    fun hasCredentials(): Boolean =
        prefs.contains(key(KEY_HEYBOX_ID)) && prefs.contains(key(KEY_PKEY))

    fun lastResult(): String? = prefs.getString(key(KEY_LAST_RESULT), null)

    fun setLastResult(value: String) = prefs.edit().putString(key(KEY_LAST_RESULT), value).apply()

    /**
     * 最后一次执行走到哪一步。进程被 ROM 杀掉时 lastResult 还没写入，
     * 这里能留下「卡在正在签到 / 核对结果」这类线索，诊断报告会带上。
     */
    fun lastStage(): String? = prefs.getString(key(KEY_LAST_STAGE), null)

    fun setLastStage(value: String) =
        prefs.edit().putString(key(KEY_LAST_STAGE), value.take(40)).apply()

    fun saveRun(record: RunRecord) {
        prefs.edit().putString(key(KEY_RUN_RECORD), record.toJsonObject().toString()).apply()
        appendHistory(record)
    }

    fun loadRun(): RunRecord? = runCatching {
        val raw = prefs.getString(key(KEY_RUN_RECORD), null) ?: return null
        runRecordFromJson(org.json.JSONObject(raw))
    }.getOrNull()

    /** 桌面小组件要原始 JSON（不解析成对象，省一次转换）；按当前槽位读。 */
    internal fun runRecordJson(): String? = prefs.getString(key(KEY_RUN_RECORD), null)

    /**
     * 历史原文：优先从新文件读，老文件里还有就抄过来。
     *
     * 抄写顺序是「先写新的、确认落盘、再删老的」：
     * 中途进程被杀也不会丢——两份都在，新的那份算数。
     */
    private fun historyRaw(): String? {
        val fresh = historyPrefs.getString(key(KEY_RUN_HISTORY), null)
        if (fresh != null) return fresh
        val legacy = prefs.getString(key(KEY_RUN_HISTORY), null) ?: return null
        historyPrefs.edit().putString(key(KEY_RUN_HISTORY), legacy).commit()
        if (historyPrefs.getString(key(KEY_RUN_HISTORY), null) == legacy) {
            prefs.edit().remove(key(KEY_RUN_HISTORY)).apply()
        }
        return legacy
    }

    /** 最近 N 天的记录，按时间倒序；同一天只保留最后一次写入。 */
    fun history(): List<RunRecord> {
        val cacheKey = key(KEY_RUN_HISTORY)
        val cached = HistoryCache.entry(cacheKey)
        // 解析一次就留着：以前每次重组都要把整年历史重新解析一遍，
        // 执行阶段一跳就重算一次，一轮签到下来几百次，全在主线程。
        if (cached.historyLoaded) return cached.history.orEmpty()
        val raw = historyRaw()
        val result = if (raw == null) {
            emptyList()
        } else {
            runCatching {
                val array = org.json.JSONArray(raw)
                (0 until array.length()).mapNotNull { index ->
                    array.optJSONObject(index)?.let { runRecordFromJson(it) }
                }
            }.getOrElse {
                // 解析失败不等于「没有历史」：先把损坏原文抢救到独立键，不让下一次
                // append 用单条记录把它盖掉；备份写入在恢复前也会暂停（见 HistoryBackup）。
                historyPrefs.edit().putString(key(KEY_RUN_HISTORY_BROKEN), raw)
                    .remove(key(KEY_RUN_HISTORY)).apply()
                emptyList()
            }
        }
        cached.history = result
        cached.historyLoaded = true
        return result
    }

    /**
     * 今天那条记录。
     *
     * 单独存一份（几百字节），界面问「今天签得怎么样」时只读这一条，
     * 不用把整年历史重新解析一遍——卡片状态在执行阶段跳变时会重算，
     * 那条路径上不能再带着 365 条 JSON。
     */
    fun todayRecord(now: Long = System.currentTimeMillis()): RunRecord? {
        val cacheKey = key(KEY_RUN_HISTORY)
        val cached = HistoryCache.entry(cacheKey)
        if (!cached.todayLoaded) {
            val storedDay = historyPrefs.getInt(key(KEY_TODAY_DAY), 0)
            val record = if (storedDay > 0) {
                historyPrefs.getString(key(KEY_TODAY_RECORD), null)?.let { raw ->
                    runCatching { runRecordFromJson(org.json.JSONObject(raw)) }.getOrNull()
                }
            } else {
                // 老数据没有单独存的那份：全量解析一次，找到今天这条（此后再不解析）
                history().firstOrNull { dayKey(it.at) == dayKey(now) }
            }
            cached.todayDay = if (storedDay > 0) storedDay else dayKey(now)
            cached.today = record
            cached.todayLoaded = true
        }
        // 存的那天不是今天，就说明今天还没跑（跨过零点也对得上）
        return if (cached.todayDay == dayKey(now)) cached.today else null
    }

    /** 已经解析过的历史；没解析过是 null。 */
    internal fun cachedHistory(): List<RunRecord>? = HistoryCache.parsed(key(KEY_RUN_HISTORY))

    /**
     * 把「今天那条」单独存一份。
     *
     * 只在「不早于已存的那天」时覆盖：补签昨天不能把今天的挤掉。
     */
    private fun writeToday(record: RunRecord) {
        val day = dayKey(record.at)
        val stored = historyPrefs.getInt(key(KEY_TODAY_DAY), 0)
        if (!shouldReplaceToday(stored, day, dayKey(System.currentTimeMillis()))) return
        historyPrefs.edit()
            .putInt(key(KEY_TODAY_DAY), day)
            .putString(key(KEY_TODAY_RECORD), record.toJsonObject().toString())
            .apply()
    }

    /** 历史数据解析失败过，原文还留在 [historyBrokenRaw]；导入备份成功后清掉。 */
    fun historyCorrupted(): Boolean = brokenRaw() != null

    fun historyBrokenRaw(): String? = brokenRaw()

    fun clearHistoryCorrupted() = historyPrefs.edit().remove(key(KEY_RUN_HISTORY_BROKEN)).apply()

    /** 解析失败时抢救下来的原文；老文件里也看一眼。 */
    private fun brokenRaw(): String? =
        historyPrefs.getString(key(KEY_RUN_HISTORY_BROKEN), null)
            ?: prefs.getString(key(KEY_RUN_HISTORY_BROKEN), null)

    private fun appendHistory(record: RunRecord) {
        val day = dayKey(record.at)
        val kept = history().filter { dayKey(it.at) != day }
        // 按时间倒序收尾：补签昨天时新记录不是最新的，不排序的话
        // 「最近一次」会取错人。
        val list = (listOf(record) + kept).sortedByDescending { it.at }.take(HISTORY_DAYS)
        val array = org.json.JSONArray()
        list.forEach { array.put(it.toJsonObject()) }
        historyPrefs.edit().putString(key(KEY_RUN_HISTORY), array.toString()).apply()
        writeToday(record)
        HistoryCache.invalidate(key(KEY_RUN_HISTORY))
    }

    /** 备份恢复：同一天以备份为准，其余保留。返回合并后的天数。 */
    fun mergeHistory(records: List<RunRecord>): Int {
        if (records.isEmpty()) return 0
        val byDay = history().associateBy { dayKey(it.at) }.toMutableMap()
        records.forEach { byDay[dayKey(it.at)] = it }
        val merged = byDay.values.sortedByDescending { it.at }.take(HISTORY_DAYS)
        val array = org.json.JSONArray()
        merged.forEach { array.put(it.toJsonObject()) }
        historyPrefs.edit().putString(key(KEY_RUN_HISTORY), array.toString()).apply()
        // 备份里带了今天的记录，「今天那条」要跟着更新
        merged.firstOrNull { dayKey(it.at) == dayKey(System.currentTimeMillis()) }?.let { writeToday(it) }
        HistoryCache.invalidate(key(KEY_RUN_HISTORY))
        // 用户明确恢复了历史，损坏残留的原文可以清掉
        clearHistoryCorrupted()
        return merged.size
    }

    private fun dayKey(millis: Long): Int {
        val calendar = java.util.Calendar.getInstance().apply { timeInMillis = millis }
        return calendar.get(java.util.Calendar.YEAR) * 10000 +
            (calendar.get(java.util.Calendar.MONTH) + 1) * 100 +
            calendar.get(java.util.Calendar.DAY_OF_MONTH)
    }

    fun scheduledEnabled(): Boolean = prefs.getBoolean(KEY_SCHEDULED, false)

    fun setScheduled(enabled: Boolean) = prefs.edit().putBoolean(KEY_SCHEDULED, enabled).apply()

    /**
     * 单账号暂停：只停这个账号的自动执行，不影响另一个账号。
     * 账号被平台限制时用来「养号」——停几天、只用官方 App 正常签到。
     */
    fun paused(): Boolean = prefs.getBoolean(key(KEY_PAUSED), false)

    fun setPaused(paused: Boolean) = prefs.edit().putBoolean(key(KEY_PAUSED), paused).apply()

    /** 外观：auto（跟随系统）/ light / dark。 */
    fun appearance(): String = prefs.getString(KEY_APPEARANCE, "auto") ?: "auto"

    fun setAppearance(mode: String) = prefs.edit().putString(KEY_APPEARANCE, mode).apply()

    /**
     * 最近任务隐藏：离开界面时结束任务，多任务里不留卡片。
     * 默认关闭；开启前会提醒用户先在最近任务里锁定卡片（EMUI 等 ROM 的清后台行为）。
     */
    fun hideFromRecents(): Boolean = prefs.getBoolean(KEY_HIDE_RECENT, false)

    /** 首次进入首页时的权限提醒只弹一次。 */
    fun permissionHelpSeen(): Boolean = prefs.getBoolean(KEY_PERMISSION_HELP, false)

    fun markPermissionHelpSeen() = prefs.edit().putBoolean(KEY_PERMISSION_HELP, true).apply()

    /** 第一个账号登录后的就绪检查只走一次；跳过也算走完，之后不再拦。 */
    fun onboardingDone(): Boolean = prefs.getBoolean(KEY_ONBOARDING_DONE, false)

    fun markOnboardingDone() = prefs.edit().putBoolean(KEY_ONBOARDING_DONE, true).apply()

    /**
     * 自启动没有系统接口可查，只能在用户从系统设置回来后自行确认。
     * 就绪页和保活向导共用这份确认状态。
     */
    fun startupConfirmed(): Boolean = prefs.getBoolean(KEY_STARTUP_CONFIRMED, false)

    fun setStartupConfirmed(confirmed: Boolean) =
        prefs.edit().putBoolean(KEY_STARTUP_CONFIRMED, confirmed).apply()

    /**
     * 保活向导里「系统查不到」的项：用户从系统设置回来后自行确认。
     * 用时间戳而不是布尔值，界面能显示「哪天确认过」，以后要做定期复查也有依据。
     */
    fun keepAliveConfirmedAt(id: String): Long = prefs.getLong("keepalive_$id", 0L)

    fun setKeepAliveConfirmed(id: String, at: Long = System.currentTimeMillis()) =
        prefs.edit().putLong("keepalive_$id", at).apply()

    fun clearKeepAliveConfirmed(id: String) = prefs.edit().remove("keepalive_$id").apply()

    /** 奖励对账提醒：每个账号同一天只响一次，手动重跑不重复打扰。 */
    fun rewardAlertDay(ref: AccountRef): Int = prefs.getInt("reward_alert_${ref.id}", 0)

    fun markRewardAlerted(ref: AccountRef, day: Int) =
        prefs.edit().putInt("reward_alert_${ref.id}", day).apply()

    /** 已经自动推送过哪个月（yyyyMM）：每月 1 号的首跑只推一次。 */
    fun monthlyReportPushed(): Int = prefs.getInt(KEY_MONTHLY_REPORT_PUSHED, 0)

    fun markMonthlyReportPushed(monthKey: Int) =
        prefs.edit().putInt(KEY_MONTHLY_REPORT_PUSHED, monthKey).apply()

    /** 用户是否手动设置过自动签到；新装默认在就绪页替他打开，老用户保持原值。 */
    fun scheduledConfigured(): Boolean = prefs.contains(KEY_SCHEDULED)

    /** 用户点过「跳过这个版本」的 tag；同一个版本不再自动弹窗。 */
    fun skippedVersion(): String? = prefs.getString(KEY_SKIPPED_VERSION, null)

    fun skipVersion(tag: String) = prefs.edit().putString(KEY_SKIPPED_VERSION, tag).apply()

    /** 首启时已问过「要不要恢复设备上的备份」；问一次就够，重装后 prefs 清零自然再问。 */
    fun backupPrompted(): Boolean = prefs.getBoolean(KEY_BACKUP_PROMPTED, false)

    fun markBackupPrompted() = prefs.edit().putBoolean(KEY_BACKUP_PROMPTED, true).apply()

    /** 这个账号是否已经处理过「恢复设备备份」的提示。 */
    internal fun backupHandled(heyboxId: String): Boolean =
        heyboxId in prefs.getStringSet(KEY_BACKUP_HANDLED, emptySet()).orEmpty()

    internal fun markBackupHandled(heyboxId: String) {
        val ids = prefs.getStringSet(KEY_BACKUP_HANDLED, emptySet()).orEmpty() + heyboxId
        prefs.edit().putStringSet(KEY_BACKUP_HANDLED, ids.toSet()).apply()
    }

    /**
     * 上次自动查更新的时刻。GitHub 未认证接口按 IP 限流 60 次/小时，
     * 而首页每次冷启动都会查一次——反复开关 App 会把自己查进 403。
     */
    fun updateCheckedAt(): Long = prefs.getLong(KEY_UPDATE_CHECKED_AT, 0L)

    /** 上次自动检查是否成功：失败只等一小时就重试，成功等六小时。 */
    fun updateCheckOk(): Boolean = prefs.getBoolean(KEY_UPDATE_CHECK_OK, true)

    /** 上次自动检查时的 versionCode；装了新版本要立刻重查，不能被旧时间戳挡住。 */
    fun updateCheckedVersion(): Int = prefs.getInt(KEY_UPDATE_CHECKED_VERSION, 0)

    fun markUpdateChecked(
        versionCode: Int,
        at: Long = System.currentTimeMillis(),
        ok: Boolean = true,
    ) = prefs.edit()
        .putLong(KEY_UPDATE_CHECKED_AT, at)
        .putBoolean(KEY_UPDATE_CHECK_OK, ok)
        .putInt(KEY_UPDATE_CHECKED_VERSION, versionCode)
        .apply()

    /**
     * 已知的新版本（[UpdateInfo.encode] 的 JSON）。
     *
     * 存在本地而不是只放内存里：进程被杀后重新打开 App，预下载和「已下好」的
     * 安装提示还能接着来，不用等下一次六小时检查。
     */
    internal fun pendingUpdate(): String? = prefs.getString(KEY_PENDING_UPDATE, null)

    internal fun setPendingUpdate(value: String?) = prefs.edit().apply {
        if (value == null) remove(KEY_PENDING_UPDATE) else putString(KEY_PENDING_UPDATE, value)
    }.apply()

    /** 已经用通知提醒过的版本 tag：同一条版本只响一次，别每天提醒。 */
    internal fun notifiedUpdate(): String? = prefs.getString(KEY_NOTIFIED_UPDATE, null)

    internal fun markNotifiedUpdate(tag: String) =
        prefs.edit().putString(KEY_NOTIFIED_UPDATE, tag).apply()

    /** 收件箱最近一次成功拉取的原始 JSON；拉取失败时继续用旧缓存。 */
    internal fun inboxCache(): String? = prefs.getString(KEY_INBOX_CACHE, null)

    internal fun setInboxCache(value: String?) = prefs.edit().apply {
        if (value.isNullOrBlank()) remove(KEY_INBOX_CACHE) else putString(KEY_INBOX_CACHE, value)
    }.apply()

    /** 远端下发的反馈邮箱缓存；换邮箱只要改仓库 docs/inbox.json，不必发版。 */
    internal fun feedbackEmail(): String? = prefs.getString(KEY_FEEDBACK_EMAIL, null)

    internal fun setFeedbackEmail(value: String?) = prefs.edit().apply {
        if (value.isNullOrBlank()) remove(KEY_FEEDBACK_EMAIL) else putString(KEY_FEEDBACK_EMAIL, value)
    }.apply()

    internal fun inboxReadIds(): Set<String> =
        prefs.getStringSet(KEY_INBOX_READ, emptySet()).orEmpty().toSet()

    internal fun markInboxRead(id: String) {
        val ids = inboxReadIds()
        if (id in ids) return
        saveInboxReadIds(ids + id)
    }

    internal fun markAllInboxRead(ids: Collection<String>) {
        if (ids.isEmpty()) return
        saveInboxReadIds(inboxReadIds() + ids)
    }

    /** 只保留最近 500 个已读 id：公告删掉后旧 id 留着也没用，别让 prefs 无限长。 */
    private fun saveInboxReadIds(ids: Set<String>) =
        prefs.edit().putStringSet(KEY_INBOX_READ, ids.toList().takeLast(500).toSet()).apply()

    internal fun inboxCheckedAt(): Long = prefs.getLong(KEY_INBOX_CHECKED_AT, 0L)

    internal fun inboxCheckOk(): Boolean = prefs.getBoolean(KEY_INBOX_CHECK_OK, true)

    internal fun markInboxChecked(
        at: Long = System.currentTimeMillis(),
        ok: Boolean = true,
    ) = prefs.edit()
        .putLong(KEY_INBOX_CHECKED_AT, at)
        .putBoolean(KEY_INBOX_CHECK_OK, ok)
        .apply()

    fun setHideFromRecents(enabled: Boolean) =
        prefs.edit().putBoolean(KEY_HIDE_RECENT, enabled).apply()

    /** 首启风险提示是否已确认。存版本号，提示文案改版后可重新弹一次。 */
    fun acceptedNotice(): Int = prefs.getInt(KEY_NOTICE_VERSION, 0)

    fun acceptNotice(version: Int) = prefs.edit().putInt(KEY_NOTICE_VERSION, version).apply()

    /** 随机窗口，单位小时，默认 08:00–20:00。 */
    fun windowStart(): Int = prefs.getInt(KEY_WINDOW_START, DEFAULT_START_HOUR)
    fun windowEnd(): Int = prefs.getInt(KEY_WINDOW_END, DEFAULT_END_HOUR)

    fun setWindow(startHour: Int, endHour: Int) = prefs.edit()
        .putInt(KEY_WINDOW_START, startHour)
        .putInt(KEY_WINDOW_END, endHour)
        .apply()

    /** 窗口内抽签的样式：uniform 全窗均匀；early 偏向窗口开头，早上签完更踏实。 */
    fun windowBias(): String = prefs.getString(KEY_WINDOW_BIAS, WINDOW_BIAS_UNIFORM) ?: WINDOW_BIAS_UNIFORM

    fun setWindowBias(value: String) = prefs.edit()
        .putString(KEY_WINDOW_BIAS, if (value == WINDOW_BIAS_EARLY) WINDOW_BIAS_EARLY else WINDOW_BIAS_UNIFORM)
        .apply()

    /** 签到成功后是否发通知；失败与连续漏签提醒不受这个开关影响。 */
    fun successNotify(): Boolean = prefs.getBoolean(KEY_SUCCESS_NOTIFY, true)

    fun setSuccessNotify(enabled: Boolean) = prefs.edit().putBoolean(KEY_SUCCESS_NOTIFY, enabled).apply()

    /** 夜间静音（[QUIET_START_HOUR] 点到次日 [QUIET_END_HOUR] 点）：成功通知不弹，失败照常。 */
    fun nightQuiet(): Boolean = prefs.getBoolean(KEY_NIGHT_QUIET, false)

    fun setNightQuiet(enabled: Boolean) = prefs.edit().putBoolean(KEY_NIGHT_QUIET, enabled).apply()

    /**
     * 推送渠道的 webhook 地址；null 表示未配置。
     * 地址里的 key/token 等同发送凭证，只存本机，不进配置导出与历史备份。
     *
     * 企业微信在 v1.12 时用的是 `wecom_webhook`，这里回落到旧键，老用户升级不用重贴。
     */
    internal fun pushUrl(kind: PushKind): String? =
        prefs.getString(keyPush(kind, "url"), null)
            ?: if (kind == PushKind.WeCom) prefs.getString(KEY_WECOM_WEBHOOK, null) else null

    internal fun setPushUrl(kind: PushKind, url: String?) = prefs.edit().apply {
        val key = keyPush(kind, "url")
        if (url.isNullOrBlank()) remove(key) else putString(key, url)
        // 写新键后旧键就没用了，留着只会在「清空再重开」时把旧地址翻出来
        if (kind == PushKind.WeCom) remove(KEY_WECOM_WEBHOOK)
    }.apply()

    /** 加签密钥；只有钉钉、飞书用得上，企业微信恒为 null。 */
    internal fun pushSecret(kind: PushKind): String? = prefs.getString(keyPush(kind, "secret"), null)

    internal fun setPushSecret(kind: PushKind, secret: String?) = prefs.edit().apply {
        val key = keyPush(kind, "secret")
        if (secret.isNullOrBlank()) remove(key) else putString(key, secret)
    }.apply()

    /** 推送开关；有地址且开启才推。 */
    internal fun pushEnabled(kind: PushKind): Boolean =
        prefs.getBoolean(keyPush(kind, "enabled"), false) ||
            (kind == PushKind.WeCom && prefs.getBoolean(KEY_WECOM_ENABLED, false))

    internal fun setPushEnabled(kind: PushKind, enabled: Boolean) = prefs.edit().apply {
        putBoolean(keyPush(kind, "enabled"), enabled)
        if (kind == PushKind.WeCom) remove(KEY_WECOM_ENABLED)
    }.apply()

    /** 上次推送成功的时间；只在真正推送成功后写入，手动测试不算。 */
    internal fun pushLastSuccessAt(kind: PushKind): Long = prefs.getLong(keyPush(kind, "last_ok"), 0L)

    /** 上次推送失败的原因；成功一次就清掉。 */
    internal fun pushLastError(kind: PushKind): String? = prefs.getString(keyPush(kind, "last_error"), null)

    internal fun pushLastErrorAt(kind: PushKind): Long = prefs.getLong(keyPush(kind, "last_error_at"), 0L)

    internal fun markPushSuccess(kind: PushKind, at: Long = System.currentTimeMillis()) = prefs.edit().apply {
        putLong(keyPush(kind, "last_ok"), at)
        remove(keyPush(kind, "last_error"))
        remove(keyPush(kind, "last_error_at"))
    }.apply()

    internal fun markPushFailure(kind: PushKind, error: String, at: Long = System.currentTimeMillis()) =
        prefs.edit().apply {
            // 回执只在本机给用户看，截断避免异常消息把列表撑开
            putString(keyPush(kind, "last_error"), error.take(160))
            putLong(keyPush(kind, "last_error_at"), at)
        }.apply()

    /** 地址或密钥改过：旧地址的回执不再代表当前配置，清掉。 */
    internal fun clearPushResult(kind: PushKind) = prefs.edit().apply {
        remove(keyPush(kind, "last_ok"))
        remove(keyPush(kind, "last_error"))
        remove(keyPush(kind, "last_error_at"))
    }.apply()

    /** 已开启且配置了地址的渠道数，设置页那行状态文字用。 */
    internal fun enabledPushCount(): Int = PushKind.entries.count { pushEnabled(it) && !pushUrl(it).isNullOrBlank() }

    /** 汇总推送：开了之后结果先攒着，当天该跑的都跑完再推一条。 */
    fun pushDigest(): Boolean = prefs.getBoolean(KEY_PUSH_DIGEST, false)

    fun setPushDigest(enabled: Boolean) = prefs.edit().putBoolean(KEY_PUSH_DIGEST, enabled).apply()

    /** 攒着等汇总的结果；落在 prefs 里，进程被杀也不丢。 */
    internal fun pushInbox(): List<PushEntry> = PushDigest.decode(prefs.getString(KEY_PUSH_INBOX, null))

    internal fun setPushInbox(entries: List<PushEntry>) =
        prefs.edit().putString(KEY_PUSH_INBOX, PushDigest.encode(entries)).apply()

    /** 账号被删除（或换号）时清掉它攒着的汇总结果：账号 id 是槽位，换号后会撞上。 */
    internal fun clearPushEntry(id: String) {
        val entries = pushInbox()
        if (entries.none { it.id == id }) return
        setPushInbox(entries.filterNot { it.id == id })
    }

    /**
     * 汇总动作撞上正在执行：记一个待冲刷标志，当前任务收尾时立刻重新判断。
     * 放在 prefs 里，服务异常重启也不会把攒着的结果无限期留下。
     */
    internal fun requestDigestFlush() =
        prefs.edit().putBoolean(KEY_PUSH_DIGEST_FLUSH, true).apply()

    internal fun takeDigestFlush(): Boolean {
        if (!prefs.getBoolean(KEY_PUSH_DIGEST_FLUSH, false)) return false
        prefs.edit().putBoolean(KEY_PUSH_DIGEST_FLUSH, false).apply()
        return true
    }

    /**
     * 通知「重新登录」的调用凭据。
     *
     * MainActivity 是 exported 的，外部应用可以伪造 `open_login` extra 把用户引导去清凭据。
     * 通知里的 PendingIntent 由本应用发出，带一个只有本机进程知道的随机串，外部伪造不了。
     */
    internal fun openLoginToken(): String {
        prefs.getString(KEY_OPEN_LOGIN_TOKEN, null)?.takeIf { it.isNotBlank() }?.let { return it }
        val token = java.util.UUID.randomUUID().toString()
        prefs.edit().putString(KEY_OPEN_LOGIN_TOKEN, token).apply()
        return token
    }

    /* ---------------------------------------------------------------- 登录体检 */

    /**
     * 上次做登录态体检是哪一天（yyyyMMdd）。
     *
     * 单独记一份，不能复用 `last_run_day`：那是「今天签过了」的标记，
     * 拿来当体检时间戳会让当天的定时签到被当成已经跑过。
     */
    internal fun sessionHealthCheckedDay(): Int = prefs.getInt(KEY_SESSION_HEALTH_DAY, 0)

    internal fun markSessionHealthChecked(day: Int) {
        prefs.edit().putInt(KEY_SESSION_HEALTH_DAY, day).apply()
    }

    /** 这个账号今天是不是已经提醒过「登录快到期/已过期」了。 */
    internal fun healthWarnedOn(ref: AccountRef, day: Int): Boolean =
        prefs.getStringSet(KEY_HEALTH_WARNED, emptySet())
            ?.contains("${ref.id}@$day") == true

    internal fun markHealthWarned(ref: AccountRef, day: Int) {
        val current = prefs.getStringSet(KEY_HEALTH_WARNED, emptySet())?.toMutableSet() ?: mutableSetOf()
        // 只留最近三天的记录，别让这个集合无限长
        current.retainAll { item ->
            val stamp = item.substringAfterLast('@').toIntOrNull() ?: return@retainAll false
            stamp >= day - 3
        }
        current += "${ref.id}@$day"
        prefs.edit().putStringSet(KEY_HEALTH_WARNED, current).apply()
    }

    private fun keyPush(kind: PushKind, field: String) = "push_${kind.key}_$field"

    /**
     * 分享任务开关。签到始终执行，三个分享任务默认关闭：
     * 签到是领自己的奖励，分享是给平台造互动数据，两件事性质不同，默认不该替用户决定。
     */
    fun shareTaskEnabled(id: String): Boolean = prefs.getBoolean(key(keyTask(id)), false)

    fun enabledShares(): Set<String> = SHARE_TASK_IDS.filter { shareTaskEnabled(it) }.toSet()

    fun setShareTaskEnabled(id: String, enabled: Boolean) =
        prefs.edit().putBoolean(key(keyTask(id)), enabled).apply()

    /**
     * 设备级令牌缓存（x_xhh_tokenid）。
     *
     * 令牌来自官方设备指纹，跟账号无关：同一台机器只有一个指纹。加第二个账号时
     * 直接复用，不必再跑一次 SDK——那一步慢、还会撞上官方组件校验失败。
     */
    internal fun deviceToken(): String? = decrypt(prefs.getString(KEY_DEVICE_TOKEN, null))

    internal fun setDeviceToken(value: String) {
        prefs.edit().putString(KEY_DEVICE_TOKEN, encryptOrThrow(value)).apply()
    }

    /**
     * 官方 App 暴露的真实设备身份（device_id + 数美原生 x_xhh_tokenid）。
     * 只存这两项，pkey 一律不读不存；设备级，所有账号共用。
     */
    fun saveOfficialIdentity(deviceId: String, token: String) {
        prefs.edit()
            .putString(KEY_OFFICIAL_DEVICE_ID, encryptOrThrow(deviceId))
            .putString(KEY_OFFICIAL_TOKEN, encryptOrThrow(token))
            .putLong(KEY_OFFICIAL_AT, System.currentTimeMillis())
            .apply()
    }

    fun officialDeviceId(): String? = decrypt(prefs.getString(KEY_OFFICIAL_DEVICE_ID, null))

    fun officialToken(): String? = decrypt(prefs.getString(KEY_OFFICIAL_TOKEN, null))

    fun officialIdentityAt(): Long = prefs.getLong(KEY_OFFICIAL_AT, 0L)

    /**
     * 设备级 shader 版本，来自官方 `GET /account/getui/fix`。
     * 拿不到时退回内置 14；官方 1.3.402 的签名库与 1.3.398 相同，只有 shader 数据会由服务端轮换。
     */
    fun shaderVersion(): String =
        prefs.getString(KEY_SHADER_VERSION, null)?.takeIf { it.isNotBlank() } ?: HeyboxSign.SHADER_VERSION

    fun shaderCheckedAt(): Long = prefs.getLong(KEY_SHADER_CHECKED_AT, 0L)

    fun shaderCodeSha(): String? = prefs.getString(KEY_SHADER_CODE_SHA, null)

    /** 保存服务端下发的 shader 代码与版本；写入失败不影响签到，下一次自检还会再拉。 */
    fun saveShader(version: String, code: ByteArray) {
        val dir = File(appContext.filesDir, SHADER_DIR)
        dir.mkdirs()
        File(dir, SHADER_CODE_FILE).writeBytes(code)
        val sha = MessageDigest.getInstance("SHA-256").digest(code)
            .joinToString("") { "%02x".format(it) }
        prefs.edit()
            .putString(KEY_SHADER_VERSION, version)
            .putLong(KEY_SHADER_CHECKED_AT, System.currentTimeMillis())
            .putString(KEY_SHADER_CODE_SHA, sha)
            .apply()
    }

    fun shaderCode(): ByteArray? = runCatching {
        File(File(appContext.filesDir, SHADER_DIR), SHADER_CODE_FILE).readBytes()
    }.getOrNull()

    /** 已排定的下一次执行时间，只用于界面展示。 */
    /** 旧版闹钟只清一次：v1.15 的 requestCode 和新版有重叠，每次启动都清会误伤新闹钟。 */
    fun legacyAlarmsCleared(): Boolean = prefs.getBoolean(KEY_LEGACY_ALARMS, false)

    fun markLegacyAlarmsCleared() =
        prefs.edit().putBoolean(KEY_LEGACY_ALARMS, true).apply()

    fun nextTrigger(): Long = prefs.getLong(key(KEY_NEXT_TRIGGER), 0L)

    fun setNextTrigger(ms: Long) = prefs.edit().putLong(key(KEY_NEXT_TRIGGER), ms).apply()

    /** 下次执行是哪种排班；见 [NextKind]。 */
    fun nextKind(): String = NextKind.normalize(prefs.getString(key(KEY_NEXT_KIND), NextKind.NONE))

    fun setNextKind(kind: String) = prefs.edit()
        .putString(key(KEY_NEXT_KIND), NextKind.normalize(kind))
        .apply()

    /** 今天是否已经跑过（成功或确认无需再跑）。用于避免同一天排第二次、以及在窗口过期时补跑。 */
    fun ranToday(day: Int = todayKey()): Boolean = prefs.getInt(key(KEY_LAST_RUN_DAY), 0) == day

    /** 标记「已跑」；跨午夜执行的任务要标回触发那天（[day]），不能占用次日。 */
    fun markRanToday(day: Int = todayKey()) = prefs.edit().putInt(key(KEY_LAST_RUN_DAY), day).apply()

    /** 当天失败后的重试预算，避免夜里失败后每两分钟重试一次、把失败打成高频请求。 */
    fun takeRetry(): Boolean = takeDailyBudget(key(KEY_RETRY_DAY), key(KEY_RETRY_COUNT), MAX_RETRIES)

    fun resetRetry() = prefs.edit().putInt(key(KEY_RETRY_COUNT), 0).apply()

    /**
     * 当晚最后一次补签的预算：窗口结束后才允许用，一天一次。
     * 和 [takeRetry] 分开，是因为它专门给「网络恢复了，但常规重试已经用完」这种情况。
     */
    fun takeLateRetry(): Boolean = takeDailyBudget(key(KEY_LATE_RETRY_DAY), key(KEY_LATE_RETRY_COUNT), 1)

    /** 看门狗 JobService 每次跑过的时间；0 表示还没记录过。 */
    fun watchdogLastAt(): Long = prefs.getLong(KEY_WATCHDOG_LAST_AT, 0L)

    fun setWatchdogLastAt(at: Long) = prefs.edit().putLong(KEY_WATCHDOG_LAST_AT, at).apply()

    /** 当晚未执行审计的预计触发时刻与归属日。 */
    fun nightAuditPlanAt(): Long = prefs.getLong(KEY_NIGHT_AUDIT_PLAN_AT, 0L)

    fun nightAuditPlanDay(): Int = prefs.getInt(KEY_NIGHT_AUDIT_PLAN_DAY, 0)

    fun setNightAuditPlan(at: Long, day: Int) = prefs.edit()
        .putLong(KEY_NIGHT_AUDIT_PLAN_AT, at)
        .putInt(KEY_NIGHT_AUDIT_PLAN_DAY, day)
        .apply()

    fun clearNightAuditPlan() = prefs.edit()
        .remove(KEY_NIGHT_AUDIT_PLAN_AT)
        .remove(KEY_NIGHT_AUDIT_PLAN_DAY)
        .apply()

    /** 当天（按执行归属日）的未执行提醒是否已经处理过，处理过就不再重复发。 */
    fun nightAuditDone(day: Int): Boolean = prefs.getInt(KEY_NIGHT_AUDIT_DONE_DAY, 0) == day

    fun markNightAuditDone(day: Int) =
        prefs.edit().putInt(KEY_NIGHT_AUDIT_DONE_DAY, day).apply()

    /** 汇总推送已经把这个归属日的「今天还没执行」带给用户了。 */
    fun digestStuckDay(): Int = prefs.getInt(KEY_DIGEST_STUCK_DAY, 0)

    fun markDigestStuck(day: Int) =
        prefs.edit().putInt(KEY_DIGEST_STUCK_DAY, day).apply()

    /** 按天计数的预算：跨天自动归零，到上限后返回 false。 */
    private fun takeDailyBudget(dayKey: String, countKey: String, limit: Int): Boolean {
        val today = todayKey()
        val used = if (prefs.getInt(dayKey, 0) == today) prefs.getInt(countKey, 0) else 0
        if (used >= limit) return false
        prefs.edit().putInt(dayKey, today).putInt(countKey, used + 1).apply()
        return true
    }

    private fun todayKey(): Int {
        val calendar = java.util.Calendar.getInstance()
        return calendar.get(java.util.Calendar.YEAR) * 10000 +
            (calendar.get(java.util.Calendar.MONTH) + 1) * 100 +
            calendar.get(java.util.Calendar.DAY_OF_MONTH)
    }

    private fun encryptOrThrow(value: String): String = runCatching {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val body = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        base64(iv) + ":" + base64(body)
    }.getOrElse {
        throw IllegalStateException("Keystore 加密失败，登录态无法安全保存；重启设备或稍后再试", it)
    }

    private fun decrypt(value: String?): String? = runCatching {
        if (value == null) return null
        val parts = value.split(":")
        if (parts.size != 2) return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            secretKey(),
            GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)),
        )
        String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
    }.getOrNull()

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun base64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)

    companion object {
        internal const val PREFS_NAME = "heybox_session"
        /** 历史单独一个文件，别再和设置挤在一起。 */
        internal const val HISTORY_PREFS_NAME = "heybox_history"
        private const val ALIAS = "heybox_session_key"
        internal const val KEY_HEYBOX_ID = "heybox_id"
        private const val KEY_PKEY = "pkey"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_TOKEN = "token"
        private const val KEY_MODEL = "model"
        private const val KEY_OS = "os"
        private const val KEY_WIDTH_DP = "width_dp"
        private const val KEY_LAST_RESULT = "last_result"
        private const val KEY_LAST_STAGE = "last_stage"
        internal const val KEY_RUN_RECORD = "run_record"
        private const val KEY_RUN_HISTORY = "run_history"
        private const val KEY_RUN_HISTORY_BROKEN = "run_history_broken"
        /** 「今天那条」单独存：日期 + 记录本身，界面读它就不用解析整年历史。 */
        private const val KEY_TODAY_DAY = "run_today_day"
        private const val KEY_TODAY_RECORD = "run_today_record"
        internal const val KEY_EXPIRED = "session_expired"
        internal const val KEY_SCHEDULED = "scheduled"
        private const val KEY_WINDOW_START = "window_start"
        private const val KEY_WINDOW_END = "window_end"
        private const val KEY_WINDOW_BIAS = "window_bias"
        private const val KEY_SUCCESS_NOTIFY = "success_notify"
        private const val KEY_NIGHT_QUIET = "night_quiet"
        private const val KEY_PUSH_DIGEST = "push_digest"
        private const val KEY_PUSH_INBOX = "push_inbox"
        private const val KEY_PUSH_DIGEST_FLUSH = "push_digest_flush"
        private const val KEY_OPEN_LOGIN_TOKEN = "open_login_token"
        private const val KEY_SESSION_HEALTH_DAY = "session_health_day"
        private const val KEY_HEALTH_WARNED = "health_warned"
        // v1.12 的企业微信键：只作为读回落的来源，写入会顺手清掉
        private const val KEY_WECOM_WEBHOOK = "wecom_webhook"
        private const val KEY_WECOM_ENABLED = "wecom_enabled"
        internal const val KEY_NEXT_TRIGGER = "next_trigger"
        internal const val KEY_NEXT_KIND = "next_kind"
        internal const val KEY_LEGACY_ALARMS = "legacy_alarms_cleared_v2"
        private const val KEY_LAST_RUN_DAY = "last_run_day"
        private const val KEY_RETRY_DAY = "retry_day"
        private const val KEY_RETRY_COUNT = "retry_count"
        private const val KEY_LATE_RETRY_DAY = "late_retry_day"
        private const val KEY_LATE_RETRY_COUNT = "late_retry_count"
        /** 看门狗周期任务上次真正跑过的时间：运行状态页用来判断兜底还活着。 */
        private const val KEY_WATCHDOG_LAST_AT = "watchdog_last_at"
        /** 当晚未执行审计：计划时刻、归属日（yyyyMMdd）、已经提醒过的归属日。 */
        private const val KEY_NIGHT_AUDIT_PLAN_AT = "night_audit_plan_at"
        private const val KEY_NIGHT_AUDIT_PLAN_DAY = "night_audit_plan_day"
        private const val KEY_NIGHT_AUDIT_DONE_DAY = "night_audit_done_day"
        /** 汇总推送已经带过「今天还没执行」的归属日，本地不再重复提醒。 */
        private const val KEY_DIGEST_STUCK_DAY = "digest_stuck_day"
        /** 自动月报推送过的月份（yyyyMM）。 */
        private const val KEY_MONTHLY_REPORT_PUSHED = "monthly_report_pushed"
        private const val KEY_APPEARANCE = "appearance"
        private const val KEY_HIDE_RECENT = "hide_recent"
        private const val KEY_PAUSED = "paused"
        private const val KEY_NOTICE_VERSION = "notice_version"

        private const val KEY_SKIPPED_VERSION = "skipped_version"
        private const val KEY_PERMISSION_HELP = "permission_help_seen"
        private const val KEY_ONBOARDING_DONE = "onboarding_done"
        private const val KEY_STARTUP_CONFIRMED = "startup_confirmed"
        private const val KEY_BACKUP_PROMPTED = "backup_prompted"
        private const val KEY_BACKUP_HANDLED = "backup_handled"
        private const val KEY_UPDATE_CHECKED_AT = "update_checked_at"
        private const val KEY_UPDATE_CHECK_OK = "update_check_ok"
        private const val KEY_UPDATE_CHECKED_VERSION = "update_checked_version"
        private const val KEY_PENDING_UPDATE = "pending_update"

        /** 已经用通知提醒过的版本号（tag）：同一个版本只提醒一次。 */
        private const val KEY_NOTIFIED_UPDATE = "notified_update"
        private const val KEY_INBOX_CACHE = "inbox_cache"
        private const val KEY_INBOX_READ = "inbox_read"
        private const val KEY_INBOX_CHECKED_AT = "inbox_checked_at"
        private const val KEY_INBOX_CHECK_OK = "inbox_check_ok"
        private const val KEY_FEEDBACK_EMAIL = "feedback_email"
        private const val KEY_ACCOUNTS = "accounts"
        private const val KEY_ACCOUNT_ORDER = "account_order"
        private const val KEY_CURRENT_SLOT = "current_slot"
        private const val KEY_DEVICE_TOKEN = "device_token"
        private const val KEY_OFFICIAL_DEVICE_ID = "official_device_id"
        private const val KEY_OFFICIAL_TOKEN = "official_token"
        private const val KEY_OFFICIAL_AT = "official_identity_at"
        private const val KEY_SHADER_VERSION = "shader_version"
        private const val KEY_SHADER_CHECKED_AT = "shader_checked_at"
        private const val KEY_SHADER_CODE_SHA = "shader_code_sha"
        private const val SHADER_DIR = "shader"
        private const val SHADER_CODE_FILE = "code.bin"

        const val MAX_RETRIES = 2

        /** 历史保留天数。一天一条 JSON，一年也就一百多 KB；年度回顾靠它撑住。 */
        const val HISTORY_DAYS = 365
        const val DEFAULT_START_HOUR = 8
        const val DEFAULT_END_HOUR = 20

        /** 抽签样式：均匀散布 / 尽量早上。 */
        const val WINDOW_BIAS_UNIFORM = "uniform"
        const val WINDOW_BIAS_EARLY = "early"

        /** 夜间静音窗口：22 点到次日 8 点。 */
        const val QUIET_START_HOUR = 22
        const val QUIET_END_HOUR = 8

        /** 静音窗口判定，纯函数方便单测。 */
        fun inQuietHours(nowMillis: Long): Boolean {
            val calendar = java.util.Calendar.getInstance().apply { timeInMillis = nowMillis }
            val hour = calendar.get(java.util.Calendar.HOUR_OF_DAY)
            return hour >= QUIET_START_HOUR || hour < QUIET_END_HOUR
        }

        val SHARE_TASK_IDS = listOf("1", "19", "31")

        /** 分享任务开关的 prefs key；桌面小组件也要读同一批键。 */
        fun shareTaskKey(id: String) = "task_$id"

        private fun keyTask(id: String) = shareTaskKey(id)

        /** 退出账号时要一起清掉的账号级 key（裸 key，实际用时再按槽位加前缀）。 */
        private val ACCOUNT_KEYS = listOf(
            KEY_HEYBOX_ID, KEY_PKEY, KEY_DEVICE_ID, KEY_TOKEN, KEY_EXPIRED, KEY_PAUSED,
            KEY_LAST_RESULT, KEY_LAST_STAGE,
            KEY_RUN_RECORD, KEY_RUN_HISTORY, KEY_RUN_HISTORY_BROKEN,
            KEY_TODAY_DAY, KEY_TODAY_RECORD,
            KEY_NEXT_TRIGGER, KEY_NEXT_KIND, KEY_LAST_RUN_DAY,
            KEY_RETRY_DAY, KEY_RETRY_COUNT,
            KEY_LATE_RETRY_DAY, KEY_LATE_RETRY_COUNT,
        ) + SHARE_TASK_IDS.map { shareTaskKey(it) }

        private fun readCurrentSlot(context: Context): Int {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return prefs.getInt(KEY_CURRENT_SLOT, 0).coerceIn(0, MAX_ACCOUNTS - 1)
        }

        fun deviceInfo(): DeviceInfo = DeviceInfo(
            model = android.os.Build.MODEL ?: "unknown",
            osVersion = android.os.Build.VERSION.RELEASE ?: "unknown",
        )

        /**
         * 官方 `dw` 参数 = 屏幕宽度 dp（`ViewUtils.h0` 就是 px / density，四舍五入）。
         * 拿不到窗口尺寸时退回 360，和官方默认值一致。
         */
        fun screenWidthDp(context: Context): String = runCatching {
            val metrics = context.resources.displayMetrics
            if (metrics.density <= 0f) return@runCatching "360"
            (metrics.widthPixels / metrics.density + 0.5f).toInt().toString()
        }.getOrDefault("360")
    }
}
