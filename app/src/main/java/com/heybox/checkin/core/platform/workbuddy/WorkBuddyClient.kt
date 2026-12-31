package com.heybox.checkin.core.platform.workbuddy

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.RunTimeoutException
import com.heybox.checkin.core.platform.PlatformAuth
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

/**
 * WorkBuddy 协议层（国内版 / 国际版）。
 *
 * 登录走官方插件授权：申请 state → WebView 打开 authUrl → 轮询 token → 账号信息。
 * 凭据是 accessToken / refreshToken（普通 Bearer，无签名、无设备指纹）；
 * 签到是 `POST {billing}/v2/billing/meter/checkin-activity-status` 与 `daily-checkin`，
 * 请求体都是 `{}`。
 *
 * 国内版（`www.codebuddy.cn` / `www.workbuddy.cn`）带成长中心领奖；
 * 国际版（`www.workbuddy.ai`，`platform=workbuddy-ai`）只做每日签到与月度累计奖励，
 * 没有成长中心。协议参考 L0NE-6/WorkBuddy-Daily（MIT）与
 * 88lin/workbuddy-auto-signin（MIT），2026-12-28 实现时**尚未用真实账号验证**。
 */
internal class WorkBuddyClient(
    private val http: PlatformHttp,
    /** 429「请求处理中」后的回查等待；单测里替换掉，避免真的等 3 秒。 */
    private val sleep: (Long) -> Unit = { ms -> Thread.sleep(ms) },
) {

    enum class Region(val key: String, val label: String) {
        CN("cn", "国内版"),
        INTL("intl", "国际版");

        companion object {
            fun fromKey(value: String?): Region =
                if (value?.trim()?.equals("intl", ignoreCase = true) == true) INTL else CN
        }
    }

    companion object {
        const val KEY_ACCESS = "accessToken"
        const val KEY_REFRESH = "refreshToken"
        const val KEY_UID = "uid"
        const val KEY_ENTERPRISE = "enterpriseId"
        const val KEY_DOMAIN = "domain"
        const val KEY_NICKNAME = "nickname"
        const val KEY_REGION = "region"

        private const val OAUTH_BASE = "https://www.codebuddy.cn"
        private const val CN_BILLING = "https://www.codebuddy.cn"
        private const val WORK_BILLING = "https://www.workbuddy.cn"
        private const val CN_CHAT = "https://copilot.tencent.com"
        private const val INTL_HOST = "www.workbuddy.ai"
        private const val INTL_BASE = "https://www.workbuddy.ai"
        private const val INTL_PLATFORM = "workbuddy-ai"

        private const val OAUTH_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/152.0.0.0 Safari/537.36"
        private const val BILLING_UA = "WorkBuddy/5.11.3"
        private const val INTL_UA =
            "WorkBuddyAI/5.12.5 workbuddy-ai/5.12.5 Chrome/138.0.7204.251 Electron/37.10.3"
        private const val INTL_CLIENT_VERSION = "5.12.5"

        private const val REFRESH_SKEW_MS = 5 * 60_000L
        private const val IN_FLIGHT_WAIT_MS = 3_000L

        /** 「今日已签到」类回执文案：锚定开头，避免「未签到」「已签到失败」误判。 */
        private val ALREADY_REGEX = Regex(
            "^\\s*(?:(?:今日|今天)?已签到(?!失败)|已经签到(?!失败)|(?:已经|已)领取|already\\b)",
            RegexOption.IGNORE_CASE,
        )

        /** 服务器 uid：已有就用，没有则从 JWT 的 sub 解出来。 */
        internal fun uidOf(cookies: Map<String, String>): String? {
            val uid = cookies[KEY_UID]?.trim().orEmpty()
            if (uid.isNotEmpty()) return uid
            return jwtPayload(cookies[KEY_ACCESS].orEmpty())?.optString("sub")?.trim()
                ?.takeIf { it.isNotEmpty() }
        }

        /** 区域：优先读凭据里的 `region`，旧凭据没有时按 `domain` 推断。 */
        fun regionOf(cookies: Map<String, String>): Region {
            val key = cookies[KEY_REGION]?.trim().orEmpty()
            if (key.equals(Region.INTL.key, ignoreCase = true)) return Region.INTL
            if (key.equals(Region.CN.key, ignoreCase = true)) return Region.CN
            val domain = cookies[KEY_DOMAIN].orEmpty().lowercase()
            return if (domain.contains("workbuddy.ai") || domain.contains(INTL_HOST.lowercase())) {
                Region.INTL
            } else {
                Region.CN
            }
        }

        /** 账号标识：国际版加 `intl:` 前缀，避免与国内 uid 在 Store 去重时撞号。 */
        fun accountIdOf(cookies: Map<String, String>): String? {
            val uid = uidOf(cookies) ?: return null
            return if (regionOf(cookies) == Region.INTL) "intl:$uid" else uid
        }

        private fun jwtPayload(token: String): JSONObject? {
            val parts = token.trim().split('.')
            if (parts.size != 3 || parts[1].isEmpty()) return null
            return runCatching {
                val decoded = Base64.getUrlDecoder().decode(parts[1])
                JSONObject(String(decoded, Charsets.UTF_8))
            }.getOrNull()
        }

        private fun deriveDomain(iss: String?): String? {
            val value = iss.orEmpty().lowercase()
            return when {
                value.contains("workbuddy.ai") || value.contains(INTL_HOST.lowercase()) -> INTL_HOST
                value.contains("workbuddy.cn") -> "www.workbuddy.cn"
                value.contains("codebuddy.cn") -> "www.codebuddy.cn"
                else -> null
            }
        }

        /** 按账号稳定派生的设备指纹头：每个账号一台固定虚拟设备。 */
        private fun stableId(purpose: String, uid: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest("wb2a:$purpose:$uid".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                .take(36)
    }

    /* ------------------------------------------------------------------ 类型 */

    data class Profile(val uid: String, val name: String?)

    /** 发起授权的结果：state 用来轮询，authUrl 交给 WebView。 */
    data class LoginStart(val state: String, val authUrl: String)

    /** 轮询到的令牌。 */
    data class LoginToken(
        val accessToken: String,
        val refreshToken: String,
        val domain: String,
        val expiresIn: Long?,
    )

    private data class Reply(val status: Int, val json: JSONObject?)

    private data class Envelope(
        val code: Int?,
        val msg: String,
        val data: JSONObject?,
        val raw: JSONObject?,
    ) {
        val ok: Boolean get() = code == 0
    }

    private sealed interface StatusResult {
        data class Active(
            val checkedIn: Boolean,
            val streakDays: Long?,
            val todayCredit: Long?,
            val activityName: String?,
            val endTime: String?,
            val cumulativeDays: Long? = null,
            val bonusCredit: Long? = null,
        ) : StatusResult

        data class NoActivity(val reason: String?) : StatusResult

        data class Enterprise(val reason: String?) : StatusResult
    }

    private sealed interface ClaimResult {
        data class Claimed(
            val credit: Long?,
            val streakDays: Long?,
            val delayed: Boolean,
            val bonusCredit: Long? = null,
            val cumulativeDays: Long? = null,
        ) : ClaimResult

        data class Already(val message: String) : ClaimResult

        data class InFlight(val message: String) : ClaimResult

        /** 返回码看不出结果（例如 10001 但文案既不明确已签也不是企业号）：回读状态确认。 */
        data class Uncertain(val message: String) : ClaimResult

        data class RetryLater(val message: String) : ClaimResult

        data class Enterprise(val reason: String?) : ClaimResult

        data class Failed(val kind: FailureKind, val message: String) : ClaimResult
    }

    private sealed interface RefreshResult {
        data class Ok(val creds: Map<String, String>) : RefreshResult
        data class Rejected(val message: String) : RefreshResult
        data class Failed(val kind: FailureKind, val message: String) : RefreshResult
    }

    private class AuthExpired : Exception("登录已过期")

    private class ApiError(
        val kind: FailureKind,
        override val message: String,
    ) : Exception(message)

    /* ------------------------------------------------------------------ 登录 */

    fun startLogin(region: Region = Region.CN): LoginStart? {
        val base = oauthBase(region)
        val platform = oauthPlatform(region)
        val reply = try {
            postJson("$base/v2/plugin/auth/state?platform=$platform", oauthHeaders(region))
        } catch (e: RunTimeoutException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val env = envelope(reply)
        if (!env.ok) return null
        val data = env.data ?: return null
        val state = data.optString("state").trim()
        if (state.isEmpty()) return null
        val authUrl = sequenceOf("authUrl", "auth_url", "url")
            .map { data.optString(it).trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: "$base/login?platform=$platform&state=$state"
        return LoginStart(state, authUrl)
    }

    /** 轮询授权结果：未授权返回 null（不是失败，继续等）。 */
    fun pollLogin(state: String, region: Region = Region.CN): LoginToken? {
        val reply = try {
            val text = http.get(
                "${oauthBase(region)}/v2/plugin/auth/token?state=${encode(state)}",
                emptyMap(),
                oauthHeaders(region),
            )
            Reply(200, runCatching { JSONObject(text) }.getOrNull())
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: HeyboxHttpException) {
            Reply(e.status, runCatching { JSONObject(e.body) }.getOrNull())
        } catch (_: Exception) {
            return null
        }
        if (reply.status !in 200..299) return null
        val env = envelope(reply)
        if (!env.ok) return null
        val data = env.data ?: return null
        val access = sequenceOf("accessToken", "access_token")
            .map { data.optString(it).trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: return null
        val refresh = sequenceOf("refreshToken", "refresh_token")
            .map { data.optString(it).trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
        return LoginToken(
            accessToken = access,
            refreshToken = refresh,
            domain = data.optString("domain").trim(),
            expiresIn = longOrNull(data.opt("expiresIn")) ?: longOrNull(data.opt("expires_in")),
        )
    }

    /**
     * 用 state + token 换账号信息并组装凭据。
     *
     * 账号信息接口失败时退回 JWT 里的 sub / iss，不让一次接口抖动把登录卡死。
     */
    fun finishLogin(state: String, token: LoginToken, region: Region = Region.CN): PlatformAuth? {
        val base = oauthBase(region)
        val payload = jwtPayload(token.accessToken)
        val domainHint = token.domain.ifBlank { if (region == Region.INTL) INTL_HOST else "" }
        var uid = ""
        var nickname = ""
        var enterprise = ""
        val accountPaths = if (region == Region.INTL) {
            listOf("/v2/plugin/login/account", "/v2/plugin/account")
        } else {
            listOf("/v2/plugin/login/account")
        }
        for (path in accountPaths) {
            try {
                val headers = buildMap {
                    putAll(oauthHeaders(region))
                    put("Authorization", "Bearer ${token.accessToken}")
                    if (domainHint.isNotBlank()) put("X-Domain", domainHint)
                }
                val text = http.get(
                    "$base$path?state=${encode(state)}",
                    emptyMap(),
                    headers,
                )
                val json = runCatching { JSONObject(text) }.getOrNull()
                val env = envelope(Reply(200, json))
                if (env.ok) {
                    val data = env.data
                    uid = sequenceOf("uid", "userId", "user_id")
                        .map { data?.optString(it)?.trim().orEmpty() }
                        .firstOrNull { it.isNotEmpty() }
                        .orEmpty()
                    nickname = sequenceOf("nickname", "nickName", "nick_name", "name")
                        .map { data?.optString(it)?.trim().orEmpty() }
                        .firstOrNull { it.isNotEmpty() }
                        .orEmpty()
                    enterprise = sequenceOf("enterpriseId", "enterprise_id", "tenantId")
                        .map { data?.optString(it)?.trim().orEmpty() }
                        .firstOrNull { it.isNotEmpty() }
                        .orEmpty()
                    if (uid.isNotEmpty()) break
                }
            } catch (e: RunTimeoutException) {
                throw e
            } catch (_: Exception) {
                // 账号信息接口偶尔抽风：试下一个端点或后面用 JWT 兜底
            }
        }
        if (uid.isEmpty()) uid = payload?.optString("sub")?.trim().orEmpty()
        if (uid.isEmpty()) return null
        if (nickname.isEmpty()) {
            nickname = sequenceOf("nickname", "name", "preferred_username")
                .map { payload?.optString(it)?.trim().orEmpty() }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()
        }
        val domain = token.domain.ifBlank { deriveDomain(payload?.optString("iss")).orEmpty() }
            .ifBlank { if (region == Region.INTL) INTL_HOST else "" }
        val creds = linkedMapOf<String, String>()
        creds[KEY_ACCESS] = token.accessToken
        if (token.refreshToken.isNotBlank()) creds[KEY_REFRESH] = token.refreshToken
        creds[KEY_UID] = uid
        if (enterprise.isNotBlank()) creds[KEY_ENTERPRISE] = enterprise
        if (domain.isNotBlank()) creds[KEY_DOMAIN] = domain
        if (nickname.isNotBlank()) creds[KEY_NICKNAME] = nickname
        creds[KEY_REGION] = region.key
        return PlatformAuth(
            cookies = creds,
            accountId = if (region == Region.INTL) "intl:$uid" else uid,
            displayName = nickname.takeIf { it.isNotBlank() },
        )
    }

    /** 本地读取账号信息（不联网）：用于登录后的展示与账号标识。 */
    fun profile(cookies: Map<String, String>): Profile? {
        val access = cookies[KEY_ACCESS]?.trim().orEmpty()
        if (access.isEmpty()) return null
        val uid = uidOf(cookies) ?: return null
        val payload = jwtPayload(access)
        val name = cookies[KEY_NICKNAME]?.trim()?.takeIf { it.isNotEmpty() }
            ?: sequenceOf("nickname", "name", "preferred_username")
                .map { payload?.optString(it)?.trim().orEmpty() }
                .firstOrNull { it.isNotEmpty() }
        return Profile(uid, name)
    }

    /* ------------------------------------------------------------------ 探测 */

    fun probeSession(cookies: Map<String, String>): SessionProbeResult {
        var creds = cookies
        if (creds[KEY_ACCESS].isNullOrBlank()) {
            return SessionProbeResult.Expired("WorkBuddy 登录已过期")
        }
        var refreshed: Map<String, String>? = null
        var refreshSettled = false
        fun refreshOnce(): RefreshResult {
            if (refreshSettled) return RefreshResult.Rejected("已刷新过")
            val result = refresh(creds)
            if (result is RefreshResult.Ok) {
                creds = result.creds
                refreshed = result.creds
                refreshSettled = true
            } else if (result is RefreshResult.Rejected) {
                refreshSettled = true
            }
            return result
        }

        if (expiresSoon(creds)) {
            when (val r = refreshOnce()) {
                is RefreshResult.Ok -> Unit
                is RefreshResult.Rejected -> return SessionProbeResult.Expired("WorkBuddy 登录已过期")
                is RefreshResult.Failed -> Unit
            }
        }
        return try {
            fetchStatus(creds)
            SessionProbeResult.Ok(refreshedCookies = refreshed?.takeIf { it != cookies })
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: AuthExpired) {
            if (refreshed != null) return SessionProbeResult.Expired("WorkBuddy 登录已过期", refreshed)
            when (val r = refreshOnce()) {
                is RefreshResult.Ok -> {
                    try {
                        fetchStatus(creds)
                        SessionProbeResult.Ok(refreshedCookies = refreshed)
                    } catch (e2: RunTimeoutException) {
                        throw e2
                    } catch (e2: AuthExpired) {
                        SessionProbeResult.Expired("WorkBuddy 登录已过期", refreshed)
                    } catch (e2: Exception) {
                        probeFailure(e2, refreshed)
                    }
                }
                is RefreshResult.Rejected -> SessionProbeResult.Expired("WorkBuddy 登录已过期")
                is RefreshResult.Failed -> SessionProbeResult.Unavailable(r.kind, r.message, refreshed)
            }
        } catch (e: Exception) {
            probeFailure(e, refreshed)
        }
    }

    private fun probeFailure(e: Exception, refreshed: Map<String, String>?): SessionProbeResult = when (e) {
        is AuthExpired -> SessionProbeResult.Expired("WorkBuddy 登录已过期", refreshed)
        is ApiError -> SessionProbeResult.Unavailable(e.kind, e.message, refreshed)
        is HeyboxHttpException -> when {
            e.status == 401 || e.status == 403 -> SessionProbeResult.Expired("WorkBuddy 登录已过期", refreshed)
            e.status == 429 -> SessionProbeResult.Unavailable(FailureKind.RATE_LIMIT, "请求太频繁", refreshed)
            e.status >= 500 -> SessionProbeResult.Unavailable(FailureKind.SERVER, "服务异常", refreshed)
            else -> SessionProbeResult.Unavailable(FailureKind.OTHER, "HTTP ${e.status}", refreshed)
        }
        is IOException -> SessionProbeResult.Unavailable(FailureKind.NETWORK, e.message ?: "网络不通", refreshed)
        else -> SessionProbeResult.Unavailable(
            FailureKind.OTHER,
            e.message?.takeIf { it.isNotBlank() } ?: "探测失败",
            refreshed,
        )
    }

    /* ------------------------------------------------------------------ 日常 */

    fun runDaily(
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit,
    ): PlatformRunResult {
        var creds = cookies
        if (creds[KEY_ACCESS].isNullOrBlank()) return sessionExpired()
        val region = regionOf(creds)

        var refreshed: Map<String, String>? = null
        var didRefresh = false

        fun refreshOnce(): RefreshResult {
            if (didRefresh) return RefreshResult.Rejected("已刷新过")
            val result = refresh(creds)
            return when (result) {
                is RefreshResult.Ok -> {
                    didRefresh = true
                    creds = result.creds
                    refreshed = result.creds
                    result
                }
                is RefreshResult.Rejected -> {
                    didRefresh = true
                    result
                }
                // 网络/服务抖动不算「已经刷新过」：紧接着的状态请求若判定 AuthExpired，
                // 还要允许再换一次，不能直接把账号判成登录过期
                is RefreshResult.Failed -> result
            }
        }

        if (expiresSoon(creds)) {
            when (val r = refreshOnce()) {
                is RefreshResult.Ok -> Unit
                is RefreshResult.Rejected -> return sessionExpired(refreshed)
                // 网络/服务抖动：继续拿旧令牌试一次，真正的判定交给状态接口
                is RefreshResult.Failed -> Unit
            }
        }

        onStage("正在读取签到状态…")
        val status = try {
            fetchStatus(creds)
        } catch (e: AuthExpired) {
            when (val r = refreshOnce()) {
                is RefreshResult.Ok -> try {
                    fetchStatus(creds)
                } catch (e2: AuthExpired) {
                    return sessionExpired(refreshed)
                } catch (e2: Exception) {
                    return failureFrom(e2, refreshed)
                }
                is RefreshResult.Rejected -> return sessionExpired(refreshed)
                is RefreshResult.Failed -> return failureFrom(e, refreshed)
            }
        } catch (e: Exception) {
            return failureFrom(e, refreshed)
        }

        val tasks = linkedMapOf<String, String>()
        val rewards = linkedMapOf<String, Long>()
        var signedOk = false
        var claimed = false
        var delayed = false
        var enterprise = false
        var streak: Long? = (status as? StatusResult.Active)?.streakDays?.takeIf { it > 0L }
        var todayCredit: Long? = (status as? StatusResult.Active)?.todayCredit?.takeIf { it > 0L }
        var cumulativeDays: Long? = (status as? StatusResult.Active)?.cumulativeDays?.takeIf { it > 0L }
        var bonusCredit: Long? = (status as? StatusResult.Active)?.bonusCredit?.takeIf { it > 0L }

        fun applyStatus(a: StatusResult.Active) {
            a.streakDays?.takeIf { it > 0L }?.let { streak = it }
            a.todayCredit?.takeIf { it > 0L }?.let { todayCredit = it }
            a.cumulativeDays?.takeIf { it > 0L }?.let { cumulativeDays = it }
            a.bonusCredit?.takeIf { it > 0L }?.let { bonusCredit = it }
        }

        when (status) {
            is StatusResult.Enterprise -> {
                enterprise = true
                tasks["checkin"] = "skipped"
            }
            is StatusResult.NoActivity -> {
                tasks["checkin"] = "skipped"
            }
            is StatusResult.Active -> {
                if (status.checkedIn) {
                    signedOk = true
                    tasks["checkin"] = "finish"
                } else {
                    onStage("正在签到…")
                    val claim = try {
                        fetchClaim(creds)
                    } catch (e: AuthExpired) {
                        when (val r = refreshOnce()) {
                            is RefreshResult.Ok -> try {
                                fetchClaim(creds)
                            } catch (e2: AuthExpired) {
                                return sessionExpired(refreshed)
                            } catch (e2: Exception) {
                                return failureFrom(e2, refreshed)
                            }
                            is RefreshResult.Rejected -> return sessionExpired(refreshed)
                            is RefreshResult.Failed -> return failureFrom(e, refreshed)
                        }
                    } catch (e: Exception) {
                        return failureFrom(e, refreshed)
                    }
                    when (claim) {
                        is ClaimResult.Claimed -> {
                            claimed = true
                            signedOk = true
                            tasks["checkin"] = "finish"
                            delayed = claim.delayed
                            claim.credit?.takeIf { it > 0L }?.let { todayCredit = it }
                            claim.streakDays?.takeIf { it > 0L }?.let { streak = it }
                            claim.bonusCredit?.takeIf { it > 0L }?.let { bonusCredit = it }
                            claim.cumulativeDays?.takeIf { it > 0L }?.let { cumulativeDays = it }
                            if (streak == null || (region == Region.INTL && cumulativeDays == null)) {
                                // 回执没带连签/累计天数：回读一次，失败不影响签到结果
                                (fetchStatusQuietly(creds) as? StatusResult.Active)?.let(::applyStatus)
                            }
                        }
                        is ClaimResult.Already -> {
                            signedOk = true
                            tasks["checkin"] = "finish"
                            // 回执说已签，但刚才的状态查询可能还没刷新：再读一次拿准确的连签与今日积分
                            (fetchStatusQuietly(creds) as? StatusResult.Active)?.let(::applyStatus)
                        }
                        is ClaimResult.Enterprise -> {
                            enterprise = true
                            tasks["checkin"] = "skipped"
                        }
                        is ClaimResult.InFlight -> {
                            sleep(IN_FLIGHT_WAIT_MS)
                            val again = fetchStatusQuietly(creds)
                            if (again is StatusResult.Active && again.checkedIn) {
                                signedOk = true
                                tasks["checkin"] = "finish"
                                applyStatus(again)
                            } else {
                                return PlatformRunResult.failure(
                                    "WorkBuddy 签到处理中，稍后自动确认",
                                    FailureKind.VERIFY,
                                ).copy(refreshedCookies = refreshed)
                            }
                        }
                        is ClaimResult.Uncertain -> {
                            val again = fetchStatusQuietly(creds)
                            if (again is StatusResult.Active && again.checkedIn) {
                                signedOk = true
                                tasks["checkin"] = "finish"
                                applyStatus(again)
                            } else {
                                return PlatformRunResult.failure(
                                    claim.message.ifBlank { "WorkBuddy 签到未确认" },
                                    FailureKind.OTHER,
                                ).copy(refreshedCookies = refreshed)
                            }
                        }
                        is ClaimResult.RetryLater -> {
                            return PlatformRunResult.failure(
                                claim.message.ifBlank { "WorkBuddy 服务繁忙，稍后自动重试" },
                                FailureKind.SERVER,
                            ).copy(refreshedCookies = refreshed)
                        }
                        is ClaimResult.Failed -> {
                            return PlatformRunResult.failure(claim.message, claim.kind)
                                .copy(refreshedCookies = refreshed)
                        }
                    }
                }
            }
        }

        if (!signedOk && tasks["checkin"] != "skipped") {
            return PlatformRunResult.failure("WorkBuddy 签到失败", FailureKind.OTHER)
                .copy(refreshedCookies = refreshed)
        }

        // 成长中心只在国内版有；国际版只做每日签到与月度累计奖励。
        // 签到已经拿到结果了，成长中心出问题不许把当天的签到判死。
        var growthCredit = 0L
        var growthEnergy = 0L
        var growthNote: String? = null
        if (region == Region.CN && options.growth) {
            onStage("正在领取成长中心奖励…")
            val growth = try {
                WorkBuddyGrowthClient(http).run(creds) { stage -> onStage(stage) }
            } catch (e: RunTimeoutException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (growth != null) {
                tasks.putAll(growth.tasks)
                growthCredit = growth.credits
                growthEnergy = growth.energy
                growthNote = growth.note
            }
        }

        // 余额放在最后读：成长中心领到的积分也要算进去。
        onStage("正在读取积分…")
        val balance = safeBalance(creds)

        if (signedOk) {
            rewards["signed"] = 1L
            todayCredit?.takeIf { it > 0L }?.let { rewards["credit"] = it }
            if (region == Region.INTL) {
                cumulativeDays?.takeIf { it > 0L }?.let { rewards["month_days"] = it }
                bonusCredit?.takeIf { it > 0L }?.let { rewards["bonus"] = it }
            } else {
                streak?.takeIf { it > 0L }?.let { rewards["days"] = it }
            }
        }
        growthCredit.takeIf { it > 0L }?.let { rewards["growth"] = it }
        growthEnergy.takeIf { it > 0L }?.let { rewards["energy"] = it }

        val summary = buildString {
            append("WorkBuddy ")
            when {
                tasks["checkin"] == "skipped" && enterprise -> append("企业账号不支持个人签到")
                tasks["checkin"] == "skipped" -> append("当前没有签到活动")
                claimed -> {
                    append("签到成功")
                    if (delayed && (todayCredit ?: 0L) <= 0L) {
                        append("（积分稍后入账）")
                    } else {
                        todayCredit?.takeIf { it > 0L }?.let { append(" · +").append(it).append(" 积分") }
                        if (region == Region.INTL) {
                            bonusCredit?.takeIf { it > 0L }?.let {
                                append("（含月度奖励 +").append(it).append("）")
                            }
                        }
                    }
                    if (region == Region.INTL) {
                        cumulativeDays?.takeIf { it > 0L }?.let {
                            append(" · 本月累计 ").append(it).append(" 天")
                        }
                    } else {
                        streak?.takeIf { it > 0L }?.let { append(" · 连签 ").append(it).append(" 天") }
                    }
                }
                else -> {
                    append("今日已签到")
                    if (region == Region.INTL) {
                        cumulativeDays?.takeIf { it > 0L }?.let {
                            append(" · 本月累计 ").append(it).append(" 天")
                        }
                    } else {
                        streak?.takeIf { it > 0L }?.let { append(" · 连签 ").append(it).append(" 天") }
                    }
                }
            }
            growthCredit.takeIf { it > 0L }?.let { append(" · 成长 +").append(it).append(" 积分") }
            balance?.let { append(" · 积分余额 ").append(it) }
            growthNote?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
        }

        return PlatformRunResult(
            success = true,
            summary = summary,
            tasks = tasks,
            rewards = rewards,
            balance = balance,
            refreshedCookies = refreshed,
        )
    }

    /* ------------------------------------------------------------------ 接口 */

    private fun fetchStatus(creds: Map<String, String>): StatusResult {
        val region = regionOf(creds)
        val base = billingBase(creds)
        val headers = billingHeaders(creds, base)
        val paths = if (region == Region.INTL) {
            listOf(
                "/v2/billing/meter/checkin-activity-status",
                "/billing/meter/checkin-activity-status",
                "/v2/billing/meter/checkin-status",
                "/billing/meter/checkin-status",
            )
        } else {
            listOf(
                "/v2/billing/meter/checkin-activity-status",
                "/v2/billing/meter/checkin-status",
            )
        }
        var reply = postJson("$base${paths.first()}", headers)
        for (path in paths.drop(1)) {
            if (reply.status != 404 && reply.status != 405) break
            reply = postJson("$base$path", headers)
        }
        if (reply.status == 401 || reply.status == 403) throw AuthExpired()
        if (reply.status == 429) throw ApiError(FailureKind.RATE_LIMIT, "请求太频繁，稍后再试")
        if (reply.status >= 500) {
            throw ApiError(FailureKind.SERVER, "WorkBuddy 服务异常（HTTP ${reply.status}）")
        }
        val env = envelope(reply)
        if (isRiskDenied(env)) throw ApiError(FailureKind.RATE_LIMIT, "触发 WorkBuddy 风控，请稍后再试")
        if (isChannelDenied(env)) throw ApiError(FailureKind.OTHER, "WorkBuddy 渠道校验未通过（11-128）")
        if (isEnterpriseDenial(reply.status, env)) return StatusResult.Enterprise(env.msg)
        if (reply.status !in 200..299) {
            if (reply.status == 400 && env.code != null) {
                if (isNoActivity(env)) return StatusResult.NoActivity(env.msg)
                throw ApiError(
                    FailureKind.OTHER,
                    "WorkBuddy 请求失败（HTTP ${reply.status}，code ${env.code}）：${env.msg.ifBlank { "请稍后再试" }}",
                )
            }
            throw ApiError(FailureKind.OTHER, "WorkBuddy 请求失败（HTTP ${reply.status}）")
        }
        val codeOk = env.code == 0 || (env.code == null && env.data != null)
        if (!codeOk) {
            // 只有明确的「没有活动」才按跳过处理；其它业务码（处理中/风控/系统忙）
            // 必须判失败，否则会把没签成的一天静默记成成功且不再重试
            if (isNoActivity(env)) return StatusResult.NoActivity(env.msg)
            throw ApiError(
                FailureKind.OTHER,
                "WorkBuddy 状态异常${env.code?.let { "（code $it）" }.orEmpty()}：${env.msg.ifBlank { "请稍后再试" }}",
            )
        }
        val data = env.data ?: throw ApiError(FailureKind.OTHER, "WorkBuddy 没有返回签到活动数据")
        if (data.has("active") && !flag(data.opt("active"))) {
            return StatusResult.NoActivity(env.msg.ifBlank { data.optString("activity_name") })
        }
        return StatusResult.Active(
            checkedIn = flag(data.opt("today_checked_in")),
            streakDays = longOrNull(data.opt("streak_days"))?.takeIf { it > 0L },
            // 只有 today_credit 才是「今天到账」；daily_credit 是每日固定额度，
            // 没签到时拿它当今日积分会把未到账渲染成已到账
            todayCredit = longOrNull(data.opt("today_credit"))?.takeIf { it > 0L },
            activityName = data.optString("activity_name").trim().takeIf { it.isNotEmpty() },
            endTime = data.optString("end_time").trim().takeIf { it.isNotEmpty() },
            cumulativeDays = longOrNull(data.opt("cumulative_days"))?.takeIf { it > 0L },
            bonusCredit = longOrNull(data.opt("bonus_credit"))?.takeIf { it > 0L },
        )
    }

    private fun fetchClaim(creds: Map<String, String>): ClaimResult {
        val region = regionOf(creds)
        val base = billingBase(creds)
        val headers = billingHeaders(creds, base)
        val paths = if (region == Region.INTL) {
            listOf("/v2/billing/meter/daily-checkin", "/billing/meter/daily-checkin")
        } else {
            listOf("/v2/billing/meter/daily-checkin")
        }
        var reply = postJson("$base${paths.first()}", headers)
        for (path in paths.drop(1)) {
            if (reply.status != 404 && reply.status != 405) break
            reply = postJson("$base$path", headers)
        }
        val env = envelope(reply)
        val status = reply.status
        val msg = env.msg
        if (isRiskDenied(env)) return ClaimResult.Failed(FailureKind.RATE_LIMIT, "触发 WorkBuddy 风控，请稍后再试")
        if (isChannelDenied(env)) return ClaimResult.Failed(FailureKind.OTHER, "WorkBuddy 渠道校验未通过（11-128）")
        if (status == 401 || status == 403) throw AuthExpired()
        if (isEnterpriseDenial(status, env)) return ClaimResult.Enterprise(msg)
        if (region == Region.INTL && env.code == 1001) return ClaimResult.Already(msg)
        if (looksAlready(msg)) return ClaimResult.Already(msg)
        if (status in 200..299) {
            val codeOk = env.code == 0 || (env.code == null && env.data != null)
            if (!codeOk) return ClaimResult.Uncertain(msg.ifBlank { "WorkBuddy 签到未确认" })
            val data = env.data ?: return ClaimResult.Uncertain(msg)
            return ClaimResult.Claimed(
                credit = creditOf(data),
                streakDays = longOrNull(data.opt("streak_days"))?.takeIf { it > 0L },
                delayed = flag(data.opt("credit_delayed")),
                bonusCredit = longOrNull(data.opt("bonus_credit"))?.takeIf { it > 0L },
                cumulativeDays = longOrNull(data.opt("cumulative_days"))?.takeIf { it > 0L },
            )
        }
        if (status == 429) {
            if (env.code == 10001 && msg.contains("请求处理中")) return ClaimResult.InFlight(msg)
            throw ApiError(FailureKind.RATE_LIMIT, "请求太频繁，稍后再试")
        }
        if (status >= 500) {
            if (env.code == 10001 && msg.contains("稍后重试")) return ClaimResult.RetryLater(msg)
            throw ApiError(FailureKind.SERVER, "WorkBuddy 服务异常（HTTP $status）")
        }
        if (status == 400) {
            if (env.code == 10001) return ClaimResult.Uncertain(msg.ifBlank { "WorkBuddy 签到未确认" })
            return ClaimResult.Failed(FailureKind.OTHER, msg.ifBlank { "WorkBuddy 签到失败" })
        }
        throw ApiError(FailureKind.OTHER, "WorkBuddy 请求失败（HTTP $status）")
    }

    private fun fetchStatusQuietly(creds: Map<String, String>): StatusResult? = try {
        fetchStatus(creds)
    } catch (e: RunTimeoutException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun fetchBalance(creds: Map<String, String>): Long? {
        val base = billingBase(creds)
        val headers = billingHeaders(creds, base)
        val summaryUrls = listOf(
            "$base/billing/meter/get-user-resource-summary",
            "$base/v2/billing/meter/get-user-resource-summary",
        )
        for (url in summaryUrls) {
            val reply = try {
                postJson(url, headers)
            } catch (e: RunTimeoutException) {
                throw e
            } catch (_: IOException) {
                continue
            }
            if (reply.status == 401 || reply.status == 403) throw AuthExpired()
            if (reply.status == 429) throw ApiError(FailureKind.RATE_LIMIT, "请求太频繁")
            if (reply.status >= 500) throw ApiError(FailureKind.SERVER, "WorkBuddy 服务异常")
            if (reply.status !in 200..299) continue
            val env = envelope(reply)
            if (!env.ok) continue
            val data = env.data ?: continue
            longOrNull(data.opt("TotalCredits"))?.let { return it }
            val packages = data.optJSONArray("Packages") ?: data.optJSONArray("packages")
            if (packages != null) {
                var sum = 0.0
                var any = false
                for (index in 0 until packages.length()) {
                    val item = packages.optJSONObject(index) ?: continue
                    val value = number(item.opt("CycleRemainCapacityPrecise"))
                        ?: number(item.opt("CycleRemainCapacity"))
                        ?: continue
                    sum += value
                    any = true
                }
                if (any && sum.isFinite() && sum >= 0.0) return Math.floor(sum).toLong()
            }
        }
        val reply = try {
            postJson("$base/v2/billing/meter/get-user-resource", headers)
        } catch (e: RunTimeoutException) {
            throw e
        } catch (_: IOException) {
            return null
        }
        if (reply.status == 401 || reply.status == 403) throw AuthExpired()
        if (reply.status !in 200..299) return null
        val env = envelope(reply)
        if (!env.ok) return null
        val data = env.data ?: return null
        val response = data.optJSONObject("Response") ?: data.optJSONObject("response") ?: data
        val inner = response.optJSONObject("Data") ?: response.optJSONObject("data") ?: response
        val accounts = inner.optJSONArray("Accounts") ?: inner.optJSONArray("accounts") ?: return null
        var sum = 0.0
        for (index in 0 until accounts.length()) {
            val account = accounts.optJSONObject(index) ?: continue
            val remain = number(account.opt("CapacityRemainPrecise"))
                ?: number(account.opt("CapacityRemain"))
                ?: continue
            val cycleRemain = number(account.opt("CycleCapacityRemainPrecise"))
                ?: number(account.opt("CycleCapacityRemain"))
            val cycleSize = number(account.opt("CycleCapacitySizePrecise"))
                ?: number(account.opt("CycleCapacitySize"))
                ?: number(account.opt("CycleTotalCapacity"))
                ?: 0.0
            sum += if (cycleRemain != null && cycleSize > 0.0) minOf(remain, cycleRemain) else remain
        }
        if (!sum.isFinite() || sum < 0.0) return null
        return Math.floor(sum).toLong()
    }

    private fun safeBalance(creds: Map<String, String>): Long? = try {
        fetchBalance(creds)
    } catch (e: RunTimeoutException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun refresh(creds: Map<String, String>): RefreshResult {
        val region = regionOf(creds)
        val refreshToken = creds[KEY_REFRESH]?.trim().orEmpty()
        if (refreshToken.isEmpty()) return RefreshResult.Rejected("没有 refreshToken")
        val access = creds[KEY_ACCESS]?.trim().orEmpty()
        val uid = creds[KEY_UID].orEmpty()
        val enterprise = creds[KEY_ENTERPRISE].orEmpty()
        val rawDomain = creds[KEY_DOMAIN]?.trim().orEmpty()
        val domain = when {
            region == Region.INTL &&
                (rawDomain.isEmpty() || rawDomain.lowercase() in setOf("workbuddy.ai", INTL_HOST.lowercase())) ->
                INTL_HOST
            rawDomain.isNotEmpty() -> rawDomain
            else -> "www.workbuddy.cn"
        }
        val originBase = if (region == Region.INTL) INTL_BASE else OAUTH_BASE
        val headers = buildMap {
            put("Accept", "application/json")
            put("User-Agent", if (region == Region.INTL) INTL_UA else BILLING_UA)
            put("Origin", originBase)
            put("Referer", "$originBase/")
            put("X-Refresh-Token", refreshToken)
            put("X-Auth-Refresh-Source", "plugin")
            put("X-Domain", domain)
            put("X-Request-ID", UUID.randomUUID().toString().replace("-", ""))
            if (access.isNotEmpty()) put("Authorization", "Bearer $access")
            if (uid.isNotEmpty()) put("X-User-Id", uid)
            if (enterprise.isNotEmpty()) {
                put("X-Enterprise-Id", enterprise)
                put("X-Tenant-Id", enterprise)
            }
        }
        val reply = try {
            val url = if (region == Region.INTL) {
                "$INTL_BASE/v2/plugin/auth/token/refresh"
            } else {
                "$CN_CHAT/v2/plugin/auth/token/refresh"
            }
            postJson(url, headers)
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: IOException) {
            return RefreshResult.Failed(FailureKind.NETWORK, "网络不通")
        }
        val json = reply.json
        val code = json?.let { codeOf(it)?.toString() } ?: ""
        val error = json?.optString("error")?.trim().orEmpty()
        if (reply.status == 401 || reply.status == 403 || code == "12153" || error == "invalid_grant") {
            return RefreshResult.Rejected("refresh token 被拒绝")
        }
        if (reply.status == 429) return RefreshResult.Failed(FailureKind.RATE_LIMIT, "续期请求太频繁")
        if (reply.status !in 200..299) {
            return RefreshResult.Failed(FailureKind.SERVER, "续期失败（HTTP ${reply.status}）")
        }
        if (code.isNotEmpty() && code != "0" && code != "200") {
            return RefreshResult.Failed(FailureKind.OTHER, "续期失败（code $code）")
        }
        val body = json?.optJSONObject("data") ?: json
        val newAccess = sequenceOf("accessToken", "access_token")
            .map { body?.optString(it)?.trim().orEmpty() }
            .firstOrNull { it.isNotEmpty() }
            ?: return RefreshResult.Failed(FailureKind.OTHER, "续期响应缺少 accessToken")
        val newRefresh = sequenceOf("refreshToken", "refresh_token")
            .map { body?.optString(it)?.trim().orEmpty() }
            .firstOrNull { it.isNotEmpty() }
            ?: refreshToken
        val newDomain = body?.optString("domain")?.trim().orEmpty()
        val merged = creds.toMutableMap()
        merged[KEY_ACCESS] = newAccess
        merged[KEY_REFRESH] = newRefresh
        if (newDomain.isNotEmpty()) merged[KEY_DOMAIN] = newDomain
        merged[KEY_REGION] = region.key
        return RefreshResult.Ok(merged)
    }

    /* ------------------------------------------------------------------ 工具 */

    private fun oauthBase(region: Region): String = if (region == Region.INTL) INTL_BASE else OAUTH_BASE

    private fun oauthPlatform(region: Region): String = if (region == Region.INTL) INTL_PLATFORM else "workbuddy"

    private fun oauthHeaders(region: Region = Region.CN): Map<String, String> = buildMap {
        val base = oauthBase(region)
        put("Accept", "application/json, text/plain, */*")
        put("User-Agent", OAUTH_UA)
        put("Origin", base)
        put("Referer", "$base/")
        if (region == Region.INTL) {
            put("X-Domain", INTL_HOST)
            put("X-No-Authorization", "true")
            put("X-No-User-Id", "true")
            put("X-No-Enterprise-Id", "true")
            put("X-No-Department-Info", "true")
        }
    }

    private fun billingBase(creds: Map<String, String>): String {
        val domain = creds[KEY_DOMAIN].orEmpty().trim().trimEnd('/')
        if (regionOf(creds) == Region.INTL) {
            val lower = domain.lowercase()
            if (domain.isNotEmpty() && lower != "workbuddy.ai" && lower != INTL_HOST.lowercase()) {
                if (domain.startsWith("http://", ignoreCase = true) ||
                    domain.startsWith("https://", ignoreCase = true)
                ) return domain
                return "https://$domain"
            }
            return INTL_BASE
        }
        return if (domain.lowercase().contains("workbuddy.cn")) WORK_BILLING else CN_BILLING
    }

    private fun billingHeaders(
        creds: Map<String, String>,
        base: String,
        accessToken: String = creds[KEY_ACCESS].orEmpty(),
    ): Map<String, String> = buildMap {
        val region = regionOf(creds)
        val uid = creds[KEY_UID].orEmpty()
        val enterprise = creds[KEY_ENTERPRISE].orEmpty()
        val domain = creds[KEY_DOMAIN].orEmpty().trim()
            .let { value ->
                if (region == Region.INTL && value.lowercase() in setOf("workbuddy.ai", INTL_HOST.lowercase())) {
                    INTL_HOST
                } else {
                    value
                }
            }
            .ifEmpty { if (region == Region.INTL) INTL_HOST else "" }
        put("Authorization", "Bearer $accessToken")
        put("Accept", "application/json")
        put("Accept-Language", if (region == Region.INTL) "en-US,en;q=0.9" else "zh-CN")
        put("User-Agent", if (region == Region.INTL) INTL_UA else BILLING_UA)
        put("Origin", base)
        put("Referer", "$base/")
        put("X-Requested-With", "XMLHttpRequest")
        put("X-CodeBuddy-Request", "1")
        if (region == Region.INTL) {
            put("X-Client-Version", INTL_CLIENT_VERSION)
            put("X-Client-Platform", "windows")
            put("X-Client-Product", INTL_PLATFORM)
            put("X-Request-ID", UUID.randomUUID().toString().replace("-", ""))
        }
        if (uid.isNotEmpty()) {
            put("X-User-Id", uid)
            put("X-Machine-ID", stableId("machine", uid))
            put("X-Session-ID", stableId("session", uid))
        }
        if (enterprise.isNotEmpty()) {
            put("X-Enterprise-Id", enterprise)
            put("X-Tenant-Id", enterprise)
        }
        if (domain.isNotEmpty()) put("X-Domain", domain)
    }

    private fun postJson(url: String, headers: Map<String, String>): Reply = try {
        val text = http.postJson(url, "{}", emptyMap(), headers)
        Reply(200, runCatching { JSONObject(text) }.getOrNull())
    } catch (e: RunTimeoutException) {
        throw e
    } catch (e: HeyboxHttpException) {
        Reply(e.status, runCatching { JSONObject(e.body) }.getOrNull())
    }

    private fun envelope(reply: Reply): Envelope {
        val raw = reply.json
        return Envelope(
            code = codeOf(raw),
            msg = msgOf(raw),
            data = raw?.optJSONObject("data"),
            raw = raw,
        )
    }

    private fun codeOf(json: JSONObject?): Int? {
        if (json == null || !json.has("code")) return null
        return when (val value = json.opt("code")) {
            is Number -> value.toInt()
            is String -> value.trim().toIntOrNull()
            else -> null
        }
    }

    private fun msgOf(json: JSONObject?): String = sequenceOf("msg", "message", "error_description", "error")
        .map { json?.optString(it)?.trim().orEmpty() }
        .firstOrNull { it.isNotEmpty() }
        .orEmpty()

    private fun looksAlready(message: String): Boolean = ALREADY_REGEX.containsMatchIn(message)

    /** 明确的「没有签到活动」：已知业务码 10002 / 1003 / 12302 或文案。其它错误码不算，按失败处理。 */
    private fun isNoActivity(env: Envelope): Boolean {
        if (env.code == 10002 || env.code == 1003 || env.code == 12302) return true
        val text = env.msg.lowercase()
        return text.contains("no activity") || env.msg.contains("没有签到活动") || env.msg.contains("无签到活动")
    }

    private fun isRiskDenied(env: Envelope): Boolean = env.code == 11140

    private fun isChannelDenied(env: Envelope): Boolean {
        val blob = env.msg + " " + env.raw?.toString().orEmpty()
        return blob.contains("11-128")
    }

    private fun isEnterpriseDenial(status: Int, env: Envelope): Boolean {
        val blob = (env.msg + " " + (env.raw?.optString("error").orEmpty())).lowercase()
        val enterprise = blob.contains("企业") || blob.contains("enterprise")
        if (status == 403) {
            return enterprise || blob.contains("growth system") || blob.contains("personal user") ||
                (blob.contains("成长") && blob.contains("个人"))
        }
        if (env.code == 10001 && enterprise) return true
        return status == 400 && enterprise
    }

    private fun expiresSoon(creds: Map<String, String>): Boolean {
        val exp = jwtPayload(creds[KEY_ACCESS].orEmpty())?.optLong("exp", 0L) ?: 0L
        if (exp <= 0L) return false
        return System.currentTimeMillis() >= exp * 1000L - REFRESH_SKEW_MS
    }

    private fun creditOf(data: JSONObject): Long? {
        val direct = longOrNull(data.opt("credit"))
        if (direct != null && direct != 0L) return direct
        val parts = listOf("daily_credit", "bonus_credit")
            .mapNotNull { longOrNull(data.opt(it)) }
        if (parts.isNotEmpty()) return parts.sum()
        return direct
    }

    private fun flag(value: Any?): Boolean = when (value) {
        is Boolean -> value
        is Number -> value.toInt() != 0
        is String -> when (value.trim().lowercase()) {
            "true", "1" -> true
            else -> false
        }
        else -> false
    }

    private fun number(value: Any?): Double? = when (value) {
        is Number -> value.toDouble()
        is String -> value.trim().toDoubleOrNull()
        else -> null
    }

    private fun longOrNull(value: Any?): Long? =
        number(value)?.takeIf { it.isFinite() }?.let { Math.floor(it).toLong() }

    private fun encode(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")

    private fun failureFrom(e: Throwable, refreshed: Map<String, String>?): PlatformRunResult = when (e) {
        is AuthExpired -> sessionExpired(refreshed)
        is ApiError -> PlatformRunResult.failure(e.message, e.kind)
            .copy(refreshedCookies = refreshed)
        is HeyboxHttpException -> when {
            e.status == 401 || e.status == 403 -> sessionExpired(refreshed)
            e.status == 429 -> PlatformRunResult.failure("请求太频繁，稍后再试", FailureKind.RATE_LIMIT)
                .copy(refreshedCookies = refreshed)
            e.status >= 500 -> PlatformRunResult.failure(
                "WorkBuddy 服务异常（HTTP ${e.status}）",
                FailureKind.SERVER,
            ).copy(refreshedCookies = refreshed)
            else -> PlatformRunResult.failure(
                "WorkBuddy 请求失败（HTTP ${e.status}）",
                FailureKind.OTHER,
            ).copy(refreshedCookies = refreshed)
        }
        is IOException -> PlatformRunResult.failure(
            "网络不通：${e.message?.take(40) ?: "连接失败"}",
            FailureKind.NETWORK,
        ).copy(refreshedCookies = refreshed)
        else -> PlatformRunResult.failure(
            e.message?.takeIf { it.isNotBlank() } ?: "WorkBuddy 请求失败",
            FailureKind.OTHER,
        ).copy(refreshedCookies = refreshed)
    }

    private fun sessionExpired(refreshed: Map<String, String>? = null): PlatformRunResult =
        PlatformRunResult.failure(
            "WorkBuddy 登录已过期，请重新登录",
            FailureKind.SESSION,
            sessionExpired = true,
        ).copy(refreshedCookies = refreshed)
}
