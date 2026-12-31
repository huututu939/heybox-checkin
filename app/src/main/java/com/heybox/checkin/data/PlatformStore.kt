package com.heybox.checkin.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * B 站 / 贴吧的本地会话。
 *
 * 为什么和小黑盒分开：小黑盒的 SessionStore 已经承担了 pkey、设备令牌、历史、备份
 * 等一整套 v1.x 行为，直接把平台维度塞进去会把已稳定的升级路径一起改掉。
 * 这里用独立的 prefs 文件 + 独立 Keystore key 存新平台，账号列表由 UI 合并；
 * 小黑盒的槽位、历史、备份和小组件完全不动。
 *
 * Cookie 等价于账号密码，整个 JSON 用 AES-GCM 加密后再落 prefs；昵称与 UID 不是秘密，明文存。
 */
internal class PlatformStore(context: Context) {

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

    /* ---------------------------------------------------------------- 账号列表 */

    fun accounts(): List<PlatformAccountMeta> =
        decodePlatformAccounts(prefs.getString(KEY_ACCOUNTS, null))

    fun accountSummaries(): List<PlatformAccountSummary> = accounts().map { meta ->
        PlatformAccountSummary(
            ref = meta.ref,
            accountId = meta.accountId,
            displayName = meta.displayName,
            alias = meta.alias,
            expired = prefs.getBoolean(key(meta.ref, KEY_EXPIRED), false),
            paused = prefs.getBoolean(key(meta.ref, KEY_PAUSED), false),
        )
    }

    fun countFor(platform: Platform): Int = accounts().count { it.platform == platform }

    fun findRef(platform: Platform, accountId: String): AccountRef? =
        accounts().firstOrNull { it.platform == platform && it.accountId == accountId }?.ref

    /**
     * 登录成功后登记。同一个平台 UID 已在另一个槽位时返回那个槽位；
     * 目标槽位被另一个 UID 占用时返回 null，由登录页提示换一个槽位。
     */
    fun upsert(
        platform: Platform,
        slot: Int,
        accountId: String,
        displayName: String? = null,
        alias: String? = null,
        now: Long = System.currentTimeMillis(),
    ): AccountRef? {
        if (platform == Platform.HEYBOX || platform == Platform.CUSTOM) return null
        if (slot !in 0 until maxSlots(platform)) return null
        if (accountId.isBlank()) return null
        val list = accounts().toMutableList()
        list.firstOrNull { it.platform == platform && it.accountId == accountId && it.slot != slot }
            ?.let { return it.ref }
        if (list.any { it.platform == platform && it.slot == slot && it.accountId != accountId }) return null
        val existing = list.firstOrNull { it.platform == platform && it.slot == slot }
        val meta = PlatformAccountMeta(
            platform = platform,
            slot = slot,
            accountId = accountId.take(80),
            displayName = displayName?.trim()?.take(40)?.takeIf { it.isNotEmpty() } ?: existing?.displayName,
            alias = alias?.trim()?.take(20)?.takeIf { it.isNotEmpty() } ?: existing?.alias ?: "",
            addedAt = existing?.addedAt ?: now,
        )
        list.removeAll { it.platform == platform && it.slot == slot }
        list += meta
        val sorted = list.sortedWith(compareBy({ it.platform.ordinal }, { it.slot }))
        prefs.edit().putString(KEY_ACCOUNTS, encodePlatformAccounts(sorted)).apply()
        return meta.ref
    }

    /**
     * 给账号起个名字。
     *
     * 空名字表示「不要备注」：显示时回落到平台给的昵称，昵称为空再回落到
     * 「平台名 + 序号」。所以这里不能像以前那样空串直接返回——那会让用户
     * 没法把备注撤掉。
     */
    fun setAlias(ref: AccountRef, alias: String) {
        val trimmed = normalizeAlias(alias)
        val list = accounts().map { if (it.ref == ref) it.copy(alias = trimmed) else it }
        prefs.edit().putString(KEY_ACCOUNTS, encodePlatformAccounts(list)).apply()
    }

    /** 退出账号：清掉 Cookie、历史、选项与排程状态；不影响另一个平台/账号。 */
    fun remove(ref: AccountRef) {
        val editor = prefs.edit()
        val historyEditor = historyPrefs.edit()
        ACCOUNT_KEYS.forEach { base ->
            editor.remove(key(ref, base))
            historyEditor.remove(key(ref, base))
        }
        editor.apply()
        historyEditor.apply()
        HistoryCache.invalidate(key(ref, KEY_RUN_HISTORY))
        val remaining = accounts().filterNot { it.ref == ref }
        prefs.edit().putString(KEY_ACCOUNTS, encodePlatformAccounts(remaining)).apply()
        if (activeRef() == ref) setActiveRef(remaining.firstOrNull()?.ref)
        // 槽位被删后可能换号：清掉旧账号攒着的汇总结果，别让同槽位的新账号继承它
        SessionStore(appContext).clearPushEntry(ref.id)
    }

    fun activeRef(): AccountRef? = AccountRef.parse(prefs.getString(KEY_ACTIVE, null))

    fun setActiveRef(ref: AccountRef?) {
        prefs.edit().apply {
            if (ref == null) remove(KEY_ACTIVE) else putString(KEY_ACTIVE, ref.id)
        }.apply()
    }

    /* ---------------------------------------------------------------- 凭据 */

    /**
     * 存一份新凭据。
     *
     * [expiresAt] 是这次拿到的到期时间（毫秒时间戳）：有值就覆盖，
     * 没有就**保留原来那份**——刷新凭据不等于换了账号，原来的到期时间还有参考价值。
     * 真正要清掉它的地方是重新登录，那由 [clearExpiresAt] 显式做。
     */
    fun saveCookies(
        ref: AccountRef,
        cookies: Map<String, String>,
        displayName: String? = null,
        expiresAt: Long? = null,
    ) {
        val editor = prefs.edit()
            .putString(key(ref, KEY_COOKIE), encryptOrThrow(encodeCookies(cookies)))
            .putBoolean(key(ref, KEY_EXPIRED), false)
        expiresAt?.let { editor.putLong(key(ref, KEY_EXPIRES_AT), it) }
        displayName?.trim()?.take(40)?.takeIf { it.isNotEmpty() }
            ?.let { editor.putString(key(ref, KEY_DISPLAY_NAME), it) }
        editor.apply()
    }

    /**
     * 只把刷新后的凭据写回，不动「已过期」标记、昵称和到期时间。
     *
     * 登录态探测自己也可能把凭据换一轮：杉果刷新会让旧 refresh_token 立刻作废，
     * 网易云的 MUSIC_U、B 站的 bili_ticket 也会被轮换。自检只是「问一句还在不在」，
     * 不该顺手改账号状态，但新凭据必须留下——丢掉它，下一趟手里就是一张已经作废的
     * 旧令牌，刷新被拒后账号会被判成登录过期。
     */
    fun updateCookies(ref: AccountRef, cookies: Map<String, String>) {
        prefs.edit()
            .putString(key(ref, KEY_COOKIE), encryptOrThrow(encodeCookies(cookies)))
            .apply()
    }

    private fun encodeCookies(cookies: Map<String, String>): String =
        JSONObject().apply {
            cookies.forEach { (name, value) -> put(name, value) }
        }.toString()

    /** 清掉记着的到期时间：重新登录后那份已经不准了。 */
    fun clearExpiresAt(ref: AccountRef) {
        prefs.edit().remove(key(ref, KEY_EXPIRES_AT)).apply()
    }

    fun cookies(ref: AccountRef): Map<String, String>? = runCatching {
        val raw = decrypt(prefs.getString(key(ref, KEY_COOKIE), null)) ?: return null
        val json = JSONObject(raw)
        buildMap {
            json.keys().forEach { name ->
                val value = json.optString(name)
                if (value.isNotEmpty()) put(name, value)
            }
        }
    }.getOrNull()

    fun displayName(ref: AccountRef): String? = prefs.getString(key(ref, KEY_DISPLAY_NAME), null)

    fun hasCookies(ref: AccountRef): Boolean = prefs.contains(key(ref, KEY_COOKIE))

    fun clearCredentials(ref: AccountRef) = prefs.edit()
        .remove(key(ref, KEY_COOKIE))
        .remove(key(ref, KEY_DISPLAY_NAME))
        .remove(key(ref, KEY_EXPIRED))
        .remove(key(ref, KEY_EXPIRES_AT))
        .apply()

    /**
     * 凭据什么时候到期（毫秒时间戳）。
     *
     * 网易云这类会话凭据会过期，只是「过期时间」平时拿不到——
     * 只有服务端在 Set-Cookie 里给了 `Max-Age` / `Expires` 才知道。
     * 存下来就能在掉登录之前提醒用户重新登录，而不是等签到失败才发现。
     */
    fun setExpiresAt(ref: AccountRef, at: Long) {
        prefs.edit().putLong(key(ref, KEY_EXPIRES_AT), at).apply()
    }

    fun expiresAt(ref: AccountRef): Long? =
        prefs.getLong(key(ref, KEY_EXPIRES_AT), 0L).takeIf { it > 0L }

    /** 标成登录过期：到期时间留着，诊断里还要看它当初是几号到期的。 */
    fun markExpired(ref: AccountRef) = prefs.edit()
        .putBoolean(key(ref, KEY_EXPIRED), true)
        .apply()

    fun expired(ref: AccountRef): Boolean = prefs.getBoolean(key(ref, KEY_EXPIRED), false)

    fun clearExpired(ref: AccountRef) = prefs.edit().putBoolean(key(ref, KEY_EXPIRED), false).apply()

    fun paused(ref: AccountRef): Boolean = prefs.getBoolean(key(ref, KEY_PAUSED), false)

    fun setPaused(ref: AccountRef, paused: Boolean) =
        prefs.edit().putBoolean(key(ref, KEY_PAUSED), paused).apply()

    /* ---------------------------------------------------------------- 运行状态 */

    fun lastResult(ref: AccountRef): String? = prefs.getString(key(ref, KEY_LAST_RESULT), null)

    fun setLastResult(ref: AccountRef, value: String) =
        prefs.edit().putString(key(ref, KEY_LAST_RESULT), value.take(200)).apply()

    /**
     * 上次执行停在哪个阶段（正在签到 / 等待网络 / 完成……）。
     *
     * 和 [lastResult] 分开：结果会被「完成 / 失败」覆盖，阶段只记最后停在哪，
     * 卡住的时候诊断里就靠这一行。
     */
    fun lastStage(ref: AccountRef): String? = prefs.getString(key(ref, KEY_LAST_STAGE), null)

    fun setLastStage(ref: AccountRef, value: String) =
        prefs.edit().putString(key(ref, KEY_LAST_STAGE), value.take(80)).apply()

    fun options(ref: AccountRef): PlatformOptions {
        val raw = prefs.getString(key(ref, KEY_OPTIONS), null)
        return if (raw == null) {
            PlatformOptions.defaultFor(ref.platform)
        } else {
            PlatformOptions.fromJson(raw).migratedFor(ref.platform)
        }
    }

    fun setOptions(ref: AccountRef, options: PlatformOptions) =
        prefs.edit().putString(key(ref, KEY_OPTIONS), options.toJson().toString()).apply()

    fun nextTrigger(ref: AccountRef): Long = prefs.getLong(key(ref, KEY_NEXT_TRIGGER), 0L)

    fun setNextTrigger(ref: AccountRef, ms: Long) =
        prefs.edit().putLong(key(ref, KEY_NEXT_TRIGGER), ms).apply()

    /** 下次执行是哪种排班；见 [NextKind]。 */
    fun nextKind(ref: AccountRef): String =
        NextKind.normalize(prefs.getString(key(ref, KEY_NEXT_KIND), NextKind.NONE))

    fun setNextKind(ref: AccountRef, kind: String) = prefs.edit()
        .putString(key(ref, KEY_NEXT_KIND), NextKind.normalize(kind))
        .apply()

    fun ranToday(ref: AccountRef, day: Int = todayKey()): Boolean =
        prefs.getInt(key(ref, KEY_LAST_RUN_DAY), 0) == day

    fun markRanToday(ref: AccountRef, day: Int = todayKey()) =
        prefs.edit().putInt(key(ref, KEY_LAST_RUN_DAY), day).apply()

    /** 当天重试次数：跨天自动归零，和小黑盒的预算逻辑一致。 */
    fun retryCount(ref: AccountRef, day: Int = todayKey()): Int =
        if (prefs.getInt(key(ref, KEY_RETRY_DAY), 0) == day) {
            prefs.getInt(key(ref, KEY_RETRY_COUNT), 0)
        } else {
            0
        }

    fun setRetryCount(ref: AccountRef, day: Int, count: Int) {
        prefs.edit()
            .putInt(key(ref, KEY_RETRY_DAY), day)
            .putInt(key(ref, KEY_RETRY_COUNT), count)
            .apply()
    }

    /** 当晚补签的预算：一天一次。 */
    fun lateRetryCount(ref: AccountRef, day: Int = todayKey()): Int =
        if (prefs.getInt(key(ref, KEY_LATE_RETRY_DAY), 0) == day) {
            prefs.getInt(key(ref, KEY_LATE_RETRY_COUNT), 0)
        } else {
            0
        }

    /**
     * 断网漏项的补跑预算：一天一次，和「整次失败重试」分开算。
     *
     * 这次执行虽然算成功（其余任务已做成），但有任务被断网打断，
     * 需要隔一会儿补跑一次把漏的补上。单独算是不想让补跑吃掉整次失败的那两次；
     * 也**不随成功清零**——网络反复抖动时，清了预算就会一路重试到半夜。
     */
    fun partialRetryCount(ref: AccountRef, day: Int = todayKey()): Int =
        if (prefs.getInt(key(ref, KEY_PARTIAL_DAY), 0) == day) {
            prefs.getInt(key(ref, KEY_PARTIAL_COUNT), 0)
        } else {
            0
        }

    fun setPartialRetryCount(ref: AccountRef, day: Int, count: Int) {
        prefs.edit()
            .putInt(key(ref, KEY_PARTIAL_DAY), day)
            .putInt(key(ref, KEY_PARTIAL_COUNT), count)
            .apply()
    }

    /**
     * B 站分享被风控拦过：在 [now] 之前不再自动尝试。
     *
     * 分享 -403 不是登录过期，重试只会让账号标记更重；停几天再试，
     * 手动执行仍允许主动试一次。
     */
    fun shareBlocked(ref: AccountRef, now: Long = System.currentTimeMillis()): Boolean =
        prefs.getLong(key(ref, KEY_SHARE_BLOCKED_UNTIL), 0L) > now

    fun setShareBlocked(ref: AccountRef, untilMillis: Long) {
        prefs.edit().putLong(key(ref, KEY_SHARE_BLOCKED_UNTIL), untilMillis).apply()
    }

    fun clearShareBlocked(ref: AccountRef) {
        prefs.edit().remove(key(ref, KEY_SHARE_BLOCKED_UNTIL)).apply()
    }

    /** 成功后清预算：否则用过一次之后每天都会被判成「额度已用完」。 */
    fun resetRetry(ref: AccountRef) {
        prefs.edit()
            .putInt(key(ref, KEY_RETRY_COUNT), 0)
            .putInt(key(ref, KEY_LATE_RETRY_COUNT), 0)
            .apply()
    }

    /** 重登换了账号时更新元数据，避免列表里一直挂着旧昵称/旧 ID。 */
    fun updateIdentity(ref: AccountRef, accountId: String, displayName: String?) {
        if (accountId.isBlank()) return
        val newId = accountId.take(80)
        val name = displayName?.trim()?.take(40)?.takeIf { it.isNotEmpty() }
        val current = accounts()
        val old = current.firstOrNull { it.ref == ref }
        if (old != null && old.accountId != newId) {
            // 同一槽位重登成了另一个账号：历史、今日记录、重试/排程/风控状态都属于旧账号，
            // 不清掉会被新账号继承（今天可能直接显示「已完成」、连签和年报也会串）。
            // 选项保留（平台级偏好），暂停状态也清掉——暂停是旧账号的选择。
            val editor = prefs.edit()
            val historyEditor = historyPrefs.edit()
            IDENTITY_RESET_KEYS.forEach { base ->
                editor.remove(key(ref, base))
                historyEditor.remove(key(ref, base))
            }
            editor.apply()
            historyEditor.apply()
            HistoryCache.invalidate(key(ref, KEY_RUN_HISTORY))
            SessionStore(appContext).clearPushEntry(ref.id)
        }
        val list = current.map { meta ->
            if (meta.ref == ref) {
                meta.copy(accountId = newId, displayName = name ?: meta.displayName)
            } else {
                meta
            }
        }
        prefs.edit().putString(KEY_ACCOUNTS, encodePlatformAccounts(list)).apply()
    }

    fun setLateRetryCount(ref: AccountRef, day: Int, count: Int) {
        prefs.edit()
            .putInt(key(ref, KEY_LATE_RETRY_DAY), day)
            .putInt(key(ref, KEY_LATE_RETRY_COUNT), count)
            .apply()
    }

    /* ---------------------------------------------------------------- 历史 */

    fun runRecord(ref: AccountRef): RunRecord? = runCatching {
        val raw = prefs.getString(key(ref, KEY_RUN_RECORD), null) ?: return null
        runRecordFromJson(JSONObject(raw))
    }.getOrNull()

    /**
     * 历史原文：优先从新文件读，老文件里还有就抄过来。
     *
     * 抄写顺序是「先写新的、确认落盘、再删老的」：
     * 中途进程被杀也不会丢——两份都在，新的那份算数。
     */
    private fun historyRaw(ref: AccountRef): String? {
        val fresh = historyPrefs.getString(key(ref, KEY_RUN_HISTORY), null)
        if (fresh != null) return fresh
        val legacy = prefs.getString(key(ref, KEY_RUN_HISTORY), null) ?: return null
        historyPrefs.edit().putString(key(ref, KEY_RUN_HISTORY), legacy).commit()
        if (historyPrefs.getString(key(ref, KEY_RUN_HISTORY), null) == legacy) {
            prefs.edit().remove(key(ref, KEY_RUN_HISTORY)).apply()
        }
        return legacy
    }

    fun history(ref: AccountRef): List<RunRecord> {
        val cacheKey = key(ref, KEY_RUN_HISTORY)
        val cached = HistoryCache.entry(cacheKey)
        // 解析一次就留着：以前每次重组都要把整年历史重新解析一遍
        if (cached.historyLoaded) return cached.history.orEmpty()
        val raw = historyRaw(ref)
        val parsed = if (raw == null) {
            emptyList()
        } else {
            runCatching {
                val array = JSONArray(raw)
                (0 until array.length()).mapNotNull { index ->
                    array.optJSONObject(index)?.let { runRecordFromJson(it) }
                }
            }.getOrNull()
        }
        if (parsed == null) {
            // 解析失败时留一份原文：下一次写入不能把用户的历史直接抹掉。
            // 不能截断——一年记录上百 KB，砍掉的部分正是找不回来的那些；
            // 同时清掉坏键，免得每次读都重新失败、反复重写这份副本。
            historyPrefs.edit()
                .putString(key(ref, KEY_RUN_HISTORY_BROKEN), raw)
                .remove(key(ref, KEY_RUN_HISTORY))
                .apply()
            cached.history = emptyList()
            cached.historyLoaded = true
            return emptyList()
        }
        cached.history = parsed
        cached.historyLoaded = true
        return parsed
    }

    /**
     * 今天那条记录。
     *
     * 单独存一份（几百字节），界面问「今天签得怎么样」时只读这一条，
     * 不用把整年历史重新解析一遍。
     */
    fun todayRecord(ref: AccountRef, now: Long = System.currentTimeMillis()): RunRecord? {
        val cacheKey = key(ref, KEY_RUN_HISTORY)
        val cached = HistoryCache.entry(cacheKey)
        if (!cached.todayLoaded) {
            val storedDay = historyPrefs.getInt(key(ref, KEY_TODAY_DAY), 0)
            val record = if (storedDay > 0) {
                historyPrefs.getString(key(ref, KEY_TODAY_RECORD), null)?.let { raw ->
                    runCatching { runRecordFromJson(JSONObject(raw)) }.getOrNull()
                }
            } else {
                // 老数据没有单独存的那份：全量解析一次，找到今天这条（此后再不解析）
                history(ref).firstOrNull { dayKey(it.at) == dayKey(now) }
            }
            cached.todayDay = if (storedDay > 0) storedDay else dayKey(now)
            cached.today = record
            cached.todayLoaded = true
        }
        // 存的那天不是今天，就说明今天还没跑（跨过零点也对得上）
        return if (cached.todayDay == dayKey(now)) cached.today else null
    }

    /** 已经解析过的历史；没解析过是 null。 */
    fun cachedHistory(ref: AccountRef): List<RunRecord>? = HistoryCache.parsed(key(ref, KEY_RUN_HISTORY))

    /**
     * 把「今天那条」单独存一份。
     *
     * 只在「不早于已存的那天」时覆盖：补签昨天不能把今天的挤掉。
     */
    private fun writeToday(ref: AccountRef, record: RunRecord) {
        val day = dayKey(record.at)
        val stored = historyPrefs.getInt(key(ref, KEY_TODAY_DAY), 0)
        if (!shouldReplaceToday(stored, day, todayKey())) return
        historyPrefs.edit()
            .putInt(key(ref, KEY_TODAY_DAY), day)
            .putString(key(ref, KEY_TODAY_RECORD), record.toJsonObject().toString())
            .apply()
    }

    /** 备份恢复用：按天合并，同一天以后写的为准。 */
    fun mergeHistory(ref: AccountRef, records: List<RunRecord>) {
        if (records.isEmpty()) return
        val byDay = history(ref).associateBy { dayKey(it.at) }.toMutableMap()
        records.forEach { byDay[dayKey(it.at)] = it }
        val list = byDay.values.sortedByDescending { it.at }.take(SessionStore.HISTORY_DAYS)
        val array = JSONArray()
        list.forEach { array.put(it.toJsonObject()) }
        historyPrefs.edit().putString(key(ref, KEY_RUN_HISTORY), array.toString()).apply()
        list.firstOrNull()?.let { newest ->
            prefs.edit().putString(key(ref, KEY_RUN_RECORD), newest.toJsonObject().toString()).apply()
        }
        // 备份里带了今天的记录，「今天那条」要跟着更新
        list.firstOrNull { dayKey(it.at) == dayKey(System.currentTimeMillis()) }?.let { writeToday(ref, it) }
        HistoryCache.invalidate(key(ref, KEY_RUN_HISTORY))
    }

    /** 历史数据解析失败过，原文留在 broken key 里；自检与备份写入据此提示/暂停。 */
    fun historyCorrupted(ref: AccountRef): Boolean =
        historyPrefs.contains(key(ref, KEY_RUN_HISTORY_BROKEN)) ||
            prefs.contains(key(ref, KEY_RUN_HISTORY_BROKEN))

    fun clearHistoryCorrupted(ref: AccountRef) {
        historyPrefs.edit().remove(key(ref, KEY_RUN_HISTORY_BROKEN)).apply()
        prefs.edit().remove(key(ref, KEY_RUN_HISTORY_BROKEN)).apply()
    }

    fun saveRun(ref: AccountRef, record: RunRecord) {
        prefs.edit().putString(key(ref, KEY_RUN_RECORD), record.toJsonObject().toString()).apply()
        val day = dayKey(record.at)
        val kept = history(ref).filter { dayKey(it.at) != day }
        // 按时间倒序收尾：补签昨天时新记录不是最新的，不排序的话
        // 「最近一次」会取错人。
        val list = (listOf(record) + kept).sortedByDescending { it.at }.take(SessionStore.HISTORY_DAYS)
        val array = JSONArray()
        list.forEach { array.put(it.toJsonObject()) }
        historyPrefs.edit().putString(key(ref, KEY_RUN_HISTORY), array.toString()).apply()
        writeToday(ref, record)
        HistoryCache.invalidate(key(ref, KEY_RUN_HISTORY))
    }

    /* ---------------------------------------------------------------- 内部 */

    private fun key(ref: AccountRef, base: String): String = "${ref.platform.id}_${ref.slot}_$base"

    private fun dayKey(millis: Long): Int {
        val calendar = java.util.Calendar.getInstance().apply { timeInMillis = millis }
        return calendar.get(java.util.Calendar.YEAR) * 10000 +
            (calendar.get(java.util.Calendar.MONTH) + 1) * 100 +
            calendar.get(java.util.Calendar.DAY_OF_MONTH)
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
        throw IllegalStateException("Keystore 加密失败，平台登录态无法安全保存；重启设备或稍后再试", it)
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

    private companion object {
        const val PREFS_NAME = "platform_session"
        /** 历史单独一个文件，别再和设置挤在一起。 */
        const val HISTORY_PREFS_NAME = "platform_history"
        const val ALIAS = "platform_session_key"

        const val KEY_ACCOUNTS = "accounts"
        const val KEY_ACTIVE = "active_account"
        const val KEY_COOKIE = "cookie"
        const val KEY_DISPLAY_NAME = "display_name"
        const val KEY_EXPIRED = "session_expired"
        const val KEY_EXPIRES_AT = "expires_at"
        const val KEY_PAUSED = "paused"
        const val KEY_LAST_RESULT = "last_result"
        const val KEY_LAST_STAGE = "last_stage"
        const val KEY_OPTIONS = "options"
        const val KEY_RUN_RECORD = "run_record"
        const val KEY_RUN_HISTORY = "run_history"
        const val KEY_RUN_HISTORY_BROKEN = "run_history_broken"
        /** 「今天那条」单独存：日期 + 记录本身，界面读它就不用解析整年历史。 */
        const val KEY_TODAY_DAY = "run_today_day"
        const val KEY_TODAY_RECORD = "run_today_record"
        const val KEY_NEXT_TRIGGER = "next_trigger"
        const val KEY_NEXT_KIND = "next_kind"
        const val KEY_LAST_RUN_DAY = "last_run_day"
        const val KEY_RETRY_DAY = "retry_day"
        const val KEY_RETRY_COUNT = "retry_count"
        const val KEY_LATE_RETRY_DAY = "late_retry_day"
        const val KEY_LATE_RETRY_COUNT = "late_retry_count"
        // 投币功能已移除，这两个 key 只留着给退出账号时清理旧数据
        const val KEY_COIN_BLOCKED_DAY = "coin_blocked_day"
        const val KEY_FINGERPRINT_REFRESH = "fingerprint_refresh"
        const val KEY_FINGERPRINT_REFRESH_DAY = "fingerprint_refresh_day"
        /** B 站分享被风控后，暂停到什么时候（毫秒时间戳）。 */
        const val KEY_SHARE_BLOCKED_UNTIL = "share_blocked_until"
        const val KEY_PARTIAL_DAY = "partial_retry_day"
        const val KEY_PARTIAL_COUNT = "partial_retry_count"

        /** 退出账号时要一起清掉的账号级 key（实际用时再拼平台与槽位）。 */
        val ACCOUNT_KEYS = listOf(
            KEY_COOKIE, KEY_DISPLAY_NAME, KEY_EXPIRED, KEY_PAUSED, KEY_EXPIRES_AT,
            KEY_LAST_RESULT, KEY_LAST_STAGE, KEY_OPTIONS,
            KEY_RUN_RECORD, KEY_RUN_HISTORY, KEY_RUN_HISTORY_BROKEN,
            KEY_TODAY_DAY, KEY_TODAY_RECORD,
            KEY_NEXT_TRIGGER, KEY_NEXT_KIND, KEY_LAST_RUN_DAY,
            KEY_RETRY_DAY, KEY_RETRY_COUNT,
            KEY_LATE_RETRY_DAY, KEY_LATE_RETRY_COUNT,
            KEY_PARTIAL_DAY, KEY_PARTIAL_COUNT,
            KEY_COIN_BLOCKED_DAY, KEY_FINGERPRINT_REFRESH, KEY_FINGERPRINT_REFRESH_DAY,
            KEY_SHARE_BLOCKED_UNTIL,
        )

        /**
         * 同槽位换成另一个账号时要清掉的 key。
         *
         * 与 [ACCOUNT_KEYS] 不同：选项与昵称由登录流程另写、保留平台级偏好，
         * 只清属于旧账号的历史与运行状态。
         */
        val IDENTITY_RESET_KEYS = listOf(
            KEY_COOKIE, KEY_DISPLAY_NAME, KEY_EXPIRED, KEY_PAUSED, KEY_EXPIRES_AT,
            KEY_LAST_RESULT, KEY_LAST_STAGE,
            KEY_RUN_RECORD, KEY_RUN_HISTORY, KEY_RUN_HISTORY_BROKEN,
            KEY_TODAY_DAY, KEY_TODAY_RECORD,
            KEY_NEXT_TRIGGER, KEY_NEXT_KIND, KEY_LAST_RUN_DAY,
            KEY_RETRY_DAY, KEY_RETRY_COUNT,
            KEY_LATE_RETRY_DAY, KEY_LATE_RETRY_COUNT,
            KEY_PARTIAL_DAY, KEY_PARTIAL_COUNT,
            KEY_COIN_BLOCKED_DAY, KEY_FINGERPRINT_REFRESH, KEY_FINGERPRINT_REFRESH_DAY,
            KEY_SHARE_BLOCKED_UNTIL,
        )
    }
}
