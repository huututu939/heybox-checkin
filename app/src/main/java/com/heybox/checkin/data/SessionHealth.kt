package com.heybox.checkin.data

import android.content.Context
import com.heybox.checkin.core.platform.Platforms
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.work.Notifications
import com.heybox.checkin.work.RunLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 一个账号的登录态体检结论。 */
internal enum class HealthState {
    /** 凭据有效。 */
    OK,

    /** 凭据有效，但快到期了（网易云这类会话能提前知道）。 */
    EXPIRING,

    /** 服务端明确说凭据失效。 */
    EXPIRED,

    /** 这一趟问不到（断网、限流、服务端故障）：不能据此改账号状态。 */
    UNKNOWN,

    /** 该平台没有只读探测入口。 */
    UNSUPPORTED,
}

/** 一个账号的体检结果。 */
internal data class AccountHealth(
    val ref: AccountRef,
    val label: String,
    val platform: Platform,
    val state: HealthState,
    val detail: String,
    val expiresAt: Long? = null,
)

/**
 * 登录态体检：每天问一次「这些账号的凭据还能用吗」。
 *
 * 以前只能等签到失败才发现掉登录——那时用户已经错过一次签到，
 * 而且夜间无人值守时那一晚就白跑了。这里提前问一次：
 * 明确失效就标成过期并提醒重登；问不到就什么都不改，只在自检里说明「无法确认」。
 *
 * 一天只跑一次，且不碰正在执行的签到（[RunLock] 忙就跳过）。
 */
internal object SessionHealth {

    /** 离到期还有几天就算「快到期」。 */
    const val EXPIRING_DAYS = 3

    /** 一轮体检最多花多久：账号多、网差时不能一直占着后台。 */
    const val PROBE_BUDGET_MS = 60_000L

    /** 探测结果里带不带新凭据：服务端轮换了 Cookie 就要写回，不能让探测把会话弄旧。 */
    internal fun refreshedOf(result: SessionProbeResult): Map<String, String>? = when (result) {
        is SessionProbeResult.Ok -> result.refreshedCookies
        is SessionProbeResult.Expired -> result.refreshedCookies
        is SessionProbeResult.Unavailable -> result.refreshedCookies
        SessionProbeResult.Unsupported -> null
    }

    fun daysLeft(expiresAt: Long?, now: Long): Int? =
        expiresAt?.let { ((it - now) / 86_400_000L).toInt() }

    /**
     * 纯函数：把探测结果和账号状态合成一份结论。
     *
     * 关键约束：网络/限流/服务异常只能是 [HealthState.UNKNOWN]，
     * 绝不能变成 [HealthState.EXPIRED]——否则一次断网就会让用户被要求重登。
     */
    fun evaluate(
        accounts: List<AccountEntry>,
        probes: Map<AccountRef, SessionProbeResult>,
        now: Long = System.currentTimeMillis(),
    ): List<AccountHealth> = accounts.map { entry ->
        val expiresAt = entry.expiresAt
        val days = daysLeft(expiresAt, now)
        val expiredByTime = expiresAt != null && expiresAt <= now
        val expiring = !expiredByTime && days != null && days <= EXPIRING_DAYS
        val expiringText = when {
            days == null -> "登录态已过期"
            days <= 0 -> "登录态今天到期"
            else -> "登录 $days 天后到期"
        }
        val probe = probes[entry.ref]
        val state = when (probe) {
            is SessionProbeResult.Expired -> HealthState.EXPIRED
            is SessionProbeResult.Unavailable -> HealthState.UNKNOWN
            SessionProbeResult.Unsupported -> HealthState.UNSUPPORTED
            is SessionProbeResult.Ok -> if (expiring) HealthState.EXPIRING else HealthState.OK
            null -> when {
                entry.expired || expiredByTime -> HealthState.EXPIRED
                expiring -> HealthState.EXPIRING
                else -> HealthState.OK
            }
        }
        val detail = when (probe) {
            is SessionProbeResult.Expired -> probe.detail
            is SessionProbeResult.Unavailable -> probe.detail
            SessionProbeResult.Unsupported -> "这个平台暂时没有只读探测"
            is SessionProbeResult.Ok -> if (expiring) expiringText else "正常"
            null -> when {
                entry.expired || expiredByTime -> "登录已过期"
                expiring -> expiringText
                else -> "正常"
            }
        }
        AccountHealth(entry.ref, entry.label, entry.platform, state, detail, expiresAt)
    }

    /**
     * 到点就跑一次体检；今天已经跑过就直接返回。
     *
     * @param force 自检与诊断包用：不管今天跑没跑过都重新问一遍。
     */
    suspend fun runIfDue(
        context: Context,
        now: Long = System.currentTimeMillis(),
        force: Boolean = false,
    ): List<AccountHealth> = withContext(Dispatchers.IO) {
        val store = SessionStore(context)
        val today = AccountRegistry.todayKey(now)
        if (!force && store.sessionHealthCheckedDay() == today) return@withContext emptyList()
        // 正在签到就别掺和：体检和签到同时打同一个平台，容易撞出限流
        if (RunLock.isBusy()) return@withContext emptyList()

        val accounts = AccountRegistry.all(context).filter { it.hasCredentials && !it.paused }
        if (accounts.isEmpty()) {
            store.markSessionHealthChecked(today)
            return@withContext emptyList()
        }

        val probes = linkedMapOf<AccountRef, SessionProbeResult>()
        val deadline = now + PROBE_BUDGET_MS
        for (entry in accounts) {
            // 账号多的时候一轮体检可能拖很久：给个预算，超了就收工，剩下的明天再问
            if (System.currentTimeMillis() > deadline) break
            val result = probeAccount(context, entry)
            probes[entry.ref] = result
            applyProbe(context, entry, result, today)
        }
        store.markSessionHealthChecked(today)
        evaluate(accounts, probes, now)
    }

    /** 探测单个账号；凭据不在就当「没东西可问」。 */
    suspend fun probeAccount(context: Context, entry: AccountEntry): SessionProbeResult {
        if (entry.platform == Platform.HEYBOX) {
            return Platforms.probeHeybox(context, entry.slot)
        }
        val cookies = PlatformStore(context).cookies(entry.ref)
            ?: return SessionProbeResult.Unsupported
        val result = Platforms.probeSession(context, entry.platform, cookies)
        rememberRefreshed(context, entry, result)
        return result
    }

    /**
     * 探测刷新了凭据就写回。
     *
     * 所有探测路径（每日体检、自检、诊断包）都要走这里：自检以前只拿结论不写回，
     * 杉果刷新出来的新 refresh_token 被丢掉，旧的那张已经作废，下一趟就被判登录过期。
     * 只换 Cookie，不动账号状态。
     */
    internal fun rememberRefreshed(
        context: Context,
        entry: AccountEntry,
        result: SessionProbeResult,
    ) {
        refreshedOf(result)?.let { fresh ->
            runCatching { PlatformStore(context).updateCookies(entry.ref, fresh) }
        }
    }

    /**
     * 逐个账号探测并给出结论；不改任何账号状态（自检与诊断包用它）。
     */
    suspend fun probeAll(
        accounts: List<AccountEntry>,
        now: Long = System.currentTimeMillis(),
        probe: suspend (AccountEntry) -> SessionProbeResult,
    ): List<AccountHealth> {
        val probes = linkedMapOf<AccountRef, SessionProbeResult>()
        for (entry in accounts) {
            probes[entry.ref] = probe(entry)
        }
        return evaluate(accounts, probes, now)
    }

    /**
     * 把探测结果落到本地状态上。
     *
     * 只有「明确失效」才改账号状态；问不到就什么都不改，
     * 只在体检记录和自检里说明无法确认。
     */
    private fun applyProbe(
        context: Context,
        entry: AccountEntry,
        result: SessionProbeResult,
        today: Int,
    ) {
        val store = SessionStore(context)
        // 刷新后的凭据已经由 probeAccount 写回（网易云的 MUSIC_U、杉果的 refresh_token 都会被换）
        when (result) {
            is SessionProbeResult.Expired -> {
                // 今天已经签到成功过，就别因为一次探测把它标成过期：
                // 探测是只读的一次询问，可能碰上活动过期、接口改版这类误判，
                // 而「今天签到了」是更硬的证据。
                val signedToday = AccountRegistry.todayRecord(context, entry.ref)?.signed == true
                if (signedToday) return
                val wasExpired = entry.expired
                AccountRegistry.markExpired(context, entry.ref)
                if (!wasExpired && !store.healthWarnedOn(entry.ref, today)) {
                    store.markHealthWarned(entry.ref, today)
                    Notifications.sessionWarning(
                        context,
                        entry.ref,
                        entry.label,
                        "${result.detail}，今天的自动签到可能会失败",
                        expired = true,
                    )
                }
            }
            is SessionProbeResult.Ok -> {
                if (entry.expired) AccountRegistry.clearExpired(context, entry.ref)
                val days = daysLeft(entry.expiresAt, System.currentTimeMillis())
                if (days != null && days <= EXPIRING_DAYS && !store.healthWarnedOn(entry.ref, today)) {
                    store.markHealthWarned(entry.ref, today)
                    Notifications.sessionWarning(
                        context,
                        entry.ref,
                        entry.label,
                        "登录 $days 天后到期，到期后需要重新登录",
                        expired = false,
                    )
                }
            }
            else -> Unit
        }
    }
}
