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
        if (platform == Platform.HEYBOX) return null
        if (slot !in 0 until MAX_ACCOUNTS_PER_PLATFORM) return null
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

    fun setAlias(ref: AccountRef, alias: String) {
        val trimmed = alias.trim().take(20)
        if (trimmed.isEmpty()) return
        val list = accounts().map { if (it.ref == ref) it.copy(alias = trimmed) else it }
        prefs.edit().putString(KEY_ACCOUNTS, encodePlatformAccounts(list)).apply()
    }

    /** 退出账号：清掉 Cookie、历史、选项与排程状态；不影响另一个平台/账号。 */
    fun remove(ref: AccountRef) {
        val editor = prefs.edit()
        ACCOUNT_KEYS.forEach { base -> editor.remove(key(ref, base)) }
        editor.apply()
        val remaining = accounts().filterNot { it.ref == ref }
        prefs.edit().putString(KEY_ACCOUNTS, encodePlatformAccounts(remaining)).apply()
        if (activeRef() == ref) setActiveRef(remaining.firstOrNull()?.ref)
    }

    fun activeRef(): AccountRef? = AccountRef.parse(prefs.getString(KEY_ACTIVE, null))

    fun setActiveRef(ref: AccountRef?) {
        prefs.edit().apply {
            if (ref == null) remove(KEY_ACTIVE) else putString(KEY_ACTIVE, ref.id)
        }.apply()
    }

    /* ---------------------------------------------------------------- 凭据 */

    fun saveCookies(ref: AccountRef, cookies: Map<String, String>, displayName: String? = null) {
        val json = JSONObject().apply {
            cookies.forEach { (name, value) -> put(name, value) }
        }.toString()
        val editor = prefs.edit()
            .putString(key(ref, KEY_COOKIE), encryptOrThrow(json))
            .putBoolean(key(ref, KEY_EXPIRED), false)
        displayName?.trim()?.take(40)?.takeIf { it.isNotEmpty() }
            ?.let { editor.putString(key(ref, KEY_DISPLAY_NAME), it) }
        editor.apply()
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
        .apply()

    fun markExpired(ref: AccountRef) = prefs.edit().putBoolean(key(ref, KEY_EXPIRED), true).apply()

    fun expired(ref: AccountRef): Boolean = prefs.getBoolean(key(ref, KEY_EXPIRED), false)

    fun clearExpired(ref: AccountRef) = prefs.edit().putBoolean(key(ref, KEY_EXPIRED), false).apply()

    fun paused(ref: AccountRef): Boolean = prefs.getBoolean(key(ref, KEY_PAUSED), false)

    fun setPaused(ref: AccountRef, paused: Boolean) =
        prefs.edit().putBoolean(key(ref, KEY_PAUSED), paused).apply()

    /* ---------------------------------------------------------------- 运行状态 */

    fun lastResult(ref: AccountRef): String? = prefs.getString(key(ref, KEY_LAST_RESULT), null)

    fun setLastResult(ref: AccountRef, value: String) =
        prefs.edit().putString(key(ref, KEY_LAST_RESULT), value.take(200)).apply()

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
        val name = displayName?.trim()?.take(40)?.takeIf { it.isNotEmpty() }
        val list = accounts().map { meta ->
            if (meta.ref == ref) {
                meta.copy(accountId = accountId.take(80), displayName = name ?: meta.displayName)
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

    fun history(ref: AccountRef): List<RunRecord> {
        val raw = prefs.getString(key(ref, KEY_RUN_HISTORY), null) ?: return emptyList()
        val parsed = runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.let { runRecordFromJson(it) }
            }
        }.getOrNull()
        if (parsed == null) {
            // 解析失败时留一份原文：下一次写入不能把用户的历史直接抹掉。
            // 不能截断——一年记录上百 KB，砍掉的部分正是找不回来的那些；
            // 同时清掉坏键，免得每次读都重新失败、反复重写这份副本。
            prefs.edit()
                .putString(key(ref, KEY_RUN_HISTORY_BROKEN), raw)
                .remove(key(ref, KEY_RUN_HISTORY))
                .apply()
            return emptyList()
        }
        return parsed
    }

    /** 备份恢复用：按天合并，同一天以后写的为准。 */
    fun mergeHistory(ref: AccountRef, records: List<RunRecord>) {
        if (records.isEmpty()) return
        val byDay = history(ref).associateBy { dayKey(it.at) }.toMutableMap()
        records.forEach { byDay[dayKey(it.at)] = it }
        val list = byDay.values.sortedByDescending { it.at }.take(SessionStore.HISTORY_DAYS)
        val array = JSONArray()
        list.forEach { array.put(it.toJsonObject()) }
        prefs.edit().putString(key(ref, KEY_RUN_HISTORY), array.toString()).apply()
        list.firstOrNull()?.let { newest ->
            prefs.edit().putString(key(ref, KEY_RUN_RECORD), newest.toJsonObject().toString()).apply()
        }
    }

    fun saveRun(ref: AccountRef, record: RunRecord) {
        prefs.edit().putString(key(ref, KEY_RUN_RECORD), record.toJsonObject().toString()).apply()
        val day = dayKey(record.at)
        val kept = history(ref).filter { dayKey(it.at) != day }
        val list = (listOf(record) + kept).take(SessionStore.HISTORY_DAYS)
        val array = JSONArray()
        list.forEach { array.put(it.toJsonObject()) }
        prefs.edit().putString(key(ref, KEY_RUN_HISTORY), array.toString()).apply()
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
        const val ALIAS = "platform_session_key"

        const val KEY_ACCOUNTS = "accounts"
        const val KEY_ACTIVE = "active_account"
        const val KEY_COOKIE = "cookie"
        const val KEY_DISPLAY_NAME = "display_name"
        const val KEY_EXPIRED = "session_expired"
        const val KEY_PAUSED = "paused"
        const val KEY_LAST_RESULT = "last_result"
        const val KEY_OPTIONS = "options"
        const val KEY_RUN_RECORD = "run_record"
        const val KEY_RUN_HISTORY = "run_history"
        const val KEY_RUN_HISTORY_BROKEN = "run_history_broken"
        const val KEY_NEXT_TRIGGER = "next_trigger"
        const val KEY_NEXT_KIND = "next_kind"
        const val KEY_LAST_RUN_DAY = "last_run_day"
        const val KEY_RETRY_DAY = "retry_day"
        const val KEY_RETRY_COUNT = "retry_count"
        const val KEY_LATE_RETRY_DAY = "late_retry_day"
        const val KEY_LATE_RETRY_COUNT = "late_retry_count"
        const val KEY_PARTIAL_DAY = "partial_retry_day"
        const val KEY_PARTIAL_COUNT = "partial_retry_count"

        /** 退出账号时要一起清掉的账号级 key（实际用时再拼平台与槽位）。 */
        val ACCOUNT_KEYS = listOf(
            KEY_COOKIE, KEY_DISPLAY_NAME, KEY_EXPIRED, KEY_PAUSED,
            KEY_LAST_RESULT, KEY_OPTIONS,
            KEY_RUN_RECORD, KEY_RUN_HISTORY, KEY_RUN_HISTORY_BROKEN,
            KEY_NEXT_TRIGGER, KEY_NEXT_KIND, KEY_LAST_RUN_DAY,
            KEY_RETRY_DAY, KEY_RETRY_COUNT,
            KEY_LATE_RETRY_DAY, KEY_LATE_RETRY_COUNT,
            KEY_PARTIAL_DAY, KEY_PARTIAL_COUNT,
        )
    }
}
