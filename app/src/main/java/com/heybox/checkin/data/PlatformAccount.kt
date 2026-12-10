package com.heybox.checkin.data

import org.json.JSONArray
import org.json.JSONObject

/** 新平台账号的元数据。凭据不在这里，只有平台给的账号 id / 昵称与用户备注。 */
internal data class PlatformAccountMeta(
    val platform: Platform,
    val slot: Int,
    val accountId: String,
    val displayName: String? = null,
    val alias: String = "",
    val addedAt: Long = 0L,
) {
    val ref: AccountRef get() = AccountRef(platform, slot)
}

/** 界面 / 通知用的一份新平台账号摘要。 */
internal data class PlatformAccountSummary(
    val ref: AccountRef,
    val accountId: String,
    val displayName: String?,
    val alias: String,
    val expired: Boolean,
    val paused: Boolean,
) {
    val label: String
        get() = alias.ifBlank {
            displayName?.takeIf { it.isNotBlank() } ?: "${ref.platform.label} ${ref.slot + 1}"
        }
}

internal fun encodePlatformAccounts(accounts: List<PlatformAccountMeta>): String = JSONArray().apply {
    accounts.forEach { account ->
        put(
            JSONObject().apply {
                put("p", account.platform.id)
                put("slot", account.slot)
                put("id", account.accountId)
                account.displayName?.let { put("name", it) }
                put("alias", account.alias)
                put("added", account.addedAt)
            },
        )
    }
}.toString()

internal fun decodePlatformAccounts(raw: String?): List<PlatformAccountMeta> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val platform = Platform.entries.firstOrNull { it.id == item.optString("p") }
                ?: return@mapNotNull null
            // 小黑盒账号仍由 SessionStore 管理，这里不接
            if (platform == Platform.HEYBOX) return@mapNotNull null
            val slot = item.optInt("slot", -1)
            val id = item.optString("id").trim()
            if (slot !in 0 until MAX_ACCOUNTS_PER_PLATFORM || id.isEmpty()) return@mapNotNull null
            PlatformAccountMeta(
                platform = platform,
                slot = slot,
                accountId = id.take(80),
                displayName = item.optString("name").trim().takeIf { it.isNotEmpty() }?.take(40),
                alias = item.optString("alias").trim().take(20),
                addedAt = item.optLong("added"),
            )
        }.distinctBy { it.platform to it.slot }
            .sortedWith(compareBy({ it.platform.ordinal }, { it.slot }))
            .take(MAX_ACCOUNTS_TOTAL)
    }.getOrDefault(emptyList())
}
