package com.heybox.checkin.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 小黑盒的槽位数。
 *
 * 和小黑盒是「平台之一」这套模型里的 [`MAX_ACCOUNTS_PER_PLATFORM`] 是同一个值；
 * 这里保留别名是因为槽位 0/1 直接决定 prefs key 前缀（见 [accountKey]），
 * 单独叫一个名字更容易看懂。两边必须相等，所以直接引用它，避免以后只改一处。
 */
internal const val MAX_ACCOUNTS = MAX_ACCOUNTS_PER_PLATFORM

/** 槽位 0 沿用 v1.13 及以前的裸 prefs key，槽位 1 加 a1_ 前缀，升级不用搬数据。 */
internal fun accountKey(base: String, slot: Int): String =
    if (slot == 0) base else "a${slot}_$base"

internal fun defaultAccountAlias(slot: Int): String = "账号 ${slot + 1}"

/** 账号列表里的元数据。不存凭据，heybox_id 本身不是秘密。 */
internal data class AccountMeta(
    val slot: Int,
    val heyboxId: String,
    val alias: String,
    val addedAt: Long = 0L,
)

/** 界面用的一份账号摘要：备注名、ID、是否过期、是否当前账号。 */
internal data class AccountSummary(
    val slot: Int,
    val heyboxId: String,
    val alias: String,
    val expired: Boolean,
    val current: Boolean,
    /** 这个账号是否暂停自动执行（账号级，不影响另一个账号）。 */
    val paused: Boolean = false,
) {
    /** 通知、推送、账号 chip 的短标识：备注名 + ID 后四位。 */
    val label: String
        get() = if (heyboxId.length > 4) "$alias · ${heyboxId.takeLast(4)}" else alias
}

internal fun encodeAccounts(accounts: List<AccountMeta>): String = JSONArray().apply {
    accounts.forEach { account ->
        put(
            JSONObject().apply {
                put("slot", account.slot)
                put("id", account.heyboxId)
                put("alias", account.alias)
                put("added", account.addedAt)
            },
        )
    }
}.toString()

internal fun decodeAccounts(raw: String?): List<AccountMeta> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val slot = item.optInt("slot", -1)
            val id = item.optString("id").trim()
            if (slot !in 0 until MAX_ACCOUNTS || id.isEmpty()) return@mapNotNull null
            AccountMeta(
                slot = slot,
                heyboxId = id,
                alias = item.optString("alias").trim().takeIf { it.isNotEmpty() }
                    ?.take(20)
                    ?: defaultAccountAlias(slot),
                addedAt = item.optLong("added"),
            )
        }.distinctBy { it.slot }.sortedBy { it.slot }
    }.getOrDefault(emptyList())
}