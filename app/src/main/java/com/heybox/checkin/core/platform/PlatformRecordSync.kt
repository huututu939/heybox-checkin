package com.heybox.checkin.core.platform

import android.content.Context
import com.heybox.checkin.core.platform.bilibili.BilibiliClient
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 平台记录的补账。
 *
 * B 站经验是服务端异步结算的：执行时日志可能还是空的，过一阵才出现当天的经验。
 * 每次回到 App 时重读一次，把当天记录里的「经验 +0」补成结算后的数字。
 */
internal object PlatformRecordSync {

    /** 有没有 B 站账号今天的记录还停在「经验 +0」。 */
    fun pending(context: Context): Boolean = AccountRegistry.all(context).any { entry ->
        entry.platform == Platform.BILIBILI &&
            entry.hasCredentials &&
            AccountRegistry.todayRecord(context, entry.ref)
                ?.let { it.signed && (it.rewards["exp"] ?: 0L) <= 0L } == true
    }

    suspend fun refreshToday(context: Context): Boolean = withContext(Dispatchers.IO) {
        var fixed = false
        for (entry in AccountRegistry.all(context)) {
            if (entry.platform != Platform.BILIBILI || !entry.hasCredentials) continue
            val snapshot = AccountRegistry.todayRecord(context, entry.ref) ?: continue
            if (!snapshot.signed || (snapshot.rewards["exp"] ?: 0L) > 0L) continue
            val cookies = AccountRegistry.cookies(context, entry.ref) ?: continue
            val exp = runCatching {
                BilibiliClient(
                    PlatformHttp(
                        Platforms.transport(context),
                        userAgent = Platforms.webViewUserAgent(context),
                    ),
                ).todayExp(cookies)
            }.getOrNull() ?: continue
            if (exp <= 0L) continue
            // 请求期间可能刚跑完一次：重新读一遍，别用旧快照覆盖新记录
            val record = AccountRegistry.todayRecord(context, entry.ref) ?: continue
            if (!record.signed || (record.rewards["exp"] ?: 0L) > 0L) continue
            AccountRegistry.saveRun(context, entry.ref, settleExp(record, exp))
            fixed = true
        }
        fixed
    }
}

/**
 * 经验后来到账了，把「未入账」的结论撤掉。
 *
 * 之前只把数字补上、没动标记，于是记录里同时挂着「经验 +10」和「经验未入账」，
 * 界面照着标记写「平台侧限制」——看着像账号被风控，其实只是 B 站结算慢。
 *
 * 服务端结算的经验一旦出现在流水里，「未入账」就不成立了：
 * 摘要里的提示要去掉，[RunRecord.signUnpaid] 也要置回 false。
 */
internal fun settleExp(record: RunRecord, exp: Long): RunRecord {
    if (exp <= 0L) return record
    val summary = record.summary
        ?.replace("经验 +0", "经验 +$exp")
        ?.replace(" · 经验未入账", "")
        ?: "经验 +$exp"
    return record.copy(
        rewards = record.rewards + ("exp" to exp),
        summary = summary,
        signUnpaid = false,
    )
}
