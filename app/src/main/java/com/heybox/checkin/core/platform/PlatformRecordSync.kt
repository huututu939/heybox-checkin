package com.heybox.checkin.core.platform

import android.content.Context
import com.heybox.checkin.core.platform.bilibili.BilibiliClient
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.Platform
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

    suspend fun refreshToday(context: Context) = withContext(Dispatchers.IO) {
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
            val summary = record.summary?.replace("经验 +0", "经验 +$exp") ?: "经验 +$exp"
            AccountRegistry.saveRun(
                context,
                entry.ref,
                record.copy(
                    rewards = record.rewards + ("exp" to exp),
                    summary = summary,
                ),
            )
        }
    }
}
