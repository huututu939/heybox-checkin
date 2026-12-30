package com.heybox.checkin.core.platform.vivo

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.HttpStatusException
import com.heybox.checkin.core.RunTimeoutException
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.json.JSONObject
import java.io.IOException

/**
 * vivo 社区（官网社区）协议层。
 *
 * 网页登录后拿到社区 Cookie；登录态与账号信息走 `auth/auth`（社区页面加载时自己也会调它），
 * 每日签到走 `signIn/querySignInfo`，带 Cookie 发 JSON——无签名、无设备指纹、无验证码。
 * 只做每日签到，不碰抽奖、社区任务，也不发帖/评论。
 *
 * 2026-12-26 真实账号实测确认：2026-04-09 官网签到页改版后旧接口仍可签到，
 * 成功响应里 `signInResult.prizes.point.points` 是当天积分、`signInIndex` 是本轮第几天。
 */
internal class VivoClient(private val http: PlatformHttp) {

    companion object {
        const val API = "https://bbs.vivo.com.cn"
        const val WEB = "$API/newbbs/"
        const val AUTH = "$API/api/community/auth/auth"
        const val SIGN_IN = "$API/api/community/signIn/querySignInfo"

        private const val ACCEPT = "application/json, text/plain, */*"

        /** 服务端明确表示没登录 / 登录失效的 code。 */
        private val SESSION_CODES = setOf(40000, 40004)

        /** 社区前端也把 0 / 200 / 16001 当成功。 */
        private val OK_CODES = setOf(0, 200, 16001)

        private val ALREADY_WORDS = listOf("已签到", "今日已签到", "今日已签", "已经签到", "请勿重复")

        /** 只认明确的登录失效文案；不能只匹配「登录」两个字，风控提示也可能带它。 */
        private val SESSION_WORDS = listOf(
            "未登录", "登录已过期", "登录失效", "登录已失效", "请先登录", "请登录", "重新登录",
        )

        /** Set-Cookie 的折行点：只在逗号后面紧跟「名字=」的地方切。 */
        private val COOKIE_SEPARATOR = Regex(",(?=\\s*[^\\s;,=]+\\s*=)")
    }

    /** 登录态解析结果：区分「凭据无效」与「暂时查不到」。 */
    private sealed interface ProfileResult {
        data class Success(val profile: Profile) : ProfileResult
        data object InvalidCredentials : ProfileResult
        data class Unavailable(val kind: FailureKind, val message: String) : ProfileResult
    }

    /** 登录态对应的账号信息。 */
    data class Profile(
        val uid: String,
        val name: String?,
        val cookies: Map<String, String>,
    )

    /**
     * 读账号信息。
     *
     * 登录态与账号都在 Cookie 里，uid / 昵称要问 `auth/auth`；登录页只关心
     * 能不能拿到账号，所以这里返回 `Profile?`。签到路径用 [profileResult]
     * 区分「凭据无效」和「网络暂时查不到」，避免把断网误判成掉登录。
     */
    fun profile(cookies: Map<String, String>): Profile? =
        (profileResult(cookies) as? ProfileResult.Success)?.profile

    /** 只读登录态探测：复用 [profileResult] 的三态，不把断网当成过期。 */
    internal fun probeSession(cookies: Map<String, String>): SessionProbeResult =
        when (val result = profileResult(cookies)) {
            is ProfileResult.Success -> SessionProbeResult.Ok(
                result.profile.cookies.takeIf { it != cookies },
            )
            ProfileResult.InvalidCredentials -> SessionProbeResult.Expired("vivo社区登录已过期")
            is ProfileResult.Unavailable -> SessionProbeResult.Unavailable(result.kind, result.message)
        }

    private fun profileResult(cookies: Map<String, String>): ProfileResult {
        if (cookies.isEmpty()) return ProfileResult.InvalidCredentials
        val resp = try {
            post(AUTH, "{}", cookies)
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: Exception) {
            val kind = failureKind(e)
            if (kind == FailureKind.SESSION) return ProfileResult.InvalidCredentials
            return ProfileResult.Unavailable(
                kind,
                e.message?.takeIf { it.isNotBlank() } ?: "读取账号失败",
            )
        }
        val json = resp.json
            ?: return ProfileResult.Unavailable(FailureKind.OTHER, "vivo社区返回了无法解析的内容")
        val code = json.intOrNull("code")
        val message = json.optString("msg").trim()
        if (code in SESSION_CODES || isSessionMessage(message)) {
            return ProfileResult.InvalidCredentials
        }
        if (code !in OK_CODES) {
            return ProfileResult.Unavailable(
                FailureKind.OTHER,
                message.ifBlank { "读取账号失败（code ${code ?: "?"}）" },
            )
        }
        val user = json.optJSONObject("data")?.optJSONObject("user")
            ?: return ProfileResult.InvalidCredentials
        val uid = user.stringOrNull("openId")
            ?: user.opt("uid")?.takeIf { it != JSONObject.NULL }?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: return ProfileResult.InvalidCredentials
        val name = user.stringOrNull("bbsName")
        return ProfileResult.Success(Profile(uid, name, mergeCookies(cookies, resp.fresh)))
    }

    fun runDaily(
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit,
    ): PlatformRunResult {
        if (!hasCredential(cookies)) return sessionExpired()
        onStage("正在签到…")
        val base = cookies.filterValues { it.isNotBlank() }
        val resp = try {
            post(SIGN_IN, """{"signInId":1}""", base)
        } catch (e: RunTimeoutException) {
            // 进程被系统冻结后的超时：交给 CheckInService 记成「卡住」，不能吞成普通失败
            throw e
        } catch (e: HeyboxHttpException) {
            if (e.status == 401 || e.status == 403 || isSessionMessage(e.body)) {
                return sessionExpired()
            }
            if (e.status == 429) {
                return PlatformRunResult.failure("请求太频繁，稍后自动重试", FailureKind.RATE_LIMIT)
            }
            return PlatformRunResult.failure(
                "签到失败：HTTP ${e.status}",
                if (e.status >= 500) FailureKind.SERVER else FailureKind.OTHER,
            )
        } catch (e: IOException) {
            return PlatformRunResult.failure("签到失败：${e.message}", FailureKind.NETWORK)
        } catch (e: Exception) {
            return PlatformRunResult.failure(e.message ?: "签到失败")
        }

        val json = resp.json
            ?: return fail("vivo社区返回了无法解析的内容", resp, base)
        val code = json.intOrNull("code")
        val message = json.optString("msg").trim()
        if (code in SESSION_CODES || isSessionMessage(message)) return sessionExpired()
        val alreadyByMessage = ALREADY_WORDS.any { message.contains(it) }
        if (code !in OK_CODES && !alreadyByMessage) {
            return fail(message.ifBlank { "签到失败（code ${code ?: "?"}）" }, resp, base)
        }

        // 真实响应（2026-12-26 实测）：签到成功时 signInResult.nowSignInFlag=1、
        // prizes.point.points 是当天积分、signInIndex 是本轮第几天；
        // 同一天再调一次仍回 code 0，但 nowSignInFlag=0、prizes 为 null、todaySignInFlag=1。
        val data = json.optJSONObject("data")
        val signIn = data?.optJSONObject("signIn")
        val result = signIn?.optJSONObject("signInResult")
        if ((code == 0 || code == 200) && result == null && !alreadyByMessage) {
            // HTTP 200 + code 0 但 data/signIn/signInResult 缺失：假成功，不能记成已签到
            return PlatformRunResult.failure("vivo社区没有返回签到结果，请稍后再试", FailureKind.VERIFY)
        }
        val alreadyByResult = result != null && (
            result.intOrNull("nowSignInFlag") == 0 ||
                result.opt("prizes") == null ||
                result.opt("prizes") == JSONObject.NULL
            )
        val already = alreadyByMessage || alreadyByResult
        val points = if (already) {
            null
        } else {
            result?.optJSONObject("prizes")?.optJSONObject("point")?.intOrNull("points")?.toLong()
        }
        val days = result?.intOrNull("signInIndex")?.toLong()?.takeIf { it > 0L }
            ?: signIn?.optJSONObject("signInActivity")?.intOrNull("signInIndex")?.toLong()?.takeIf { it > 0L }

        // 已签到那一次可能不带积分；只把服务端真给了的数字写进 rewards
        val summary = if (already) {
            "vivo社区 今日已签到"
        } else {
            buildString {
                append("vivo社区 签到成功")
                val bits = buildList {
                    if (points != null && points > 0L) add("积分 +$points")
                    if (days != null) add("连签 $days 天")
                }
                if (bits.isNotEmpty()) append(" · ").append(bits.joinToString(" · "))
            }
        }
        val refreshed = mergeCookies(base, resp.fresh).takeIf { it != cookies }
        return PlatformRunResult(
            success = true,
            summary = summary,
            tasks = mapOf("checkin" to "finish"),
            rewards = buildMap {
                put("signed", 1L)
                if (points != null && points > 0L) put("points", points)
                if (days != null) put("days", days)
            },
            refreshedCookies = refreshed,
        )
    }

    /* ------------------------------------------------------------------ 请求 */

    private data class ApiResponse(
        val json: JSONObject?,
        val fresh: Map<String, String>,
    )

    private fun post(url: String, body: String, cookies: Map<String, String>): ApiResponse {
        val response = http.postJsonWithHeaders(
            url = url,
            body = body,
            cookies = cookies,
            headers = mapOf(
                "Accept" to ACCEPT,
                "Origin" to API,
                "Referer" to WEB,
            ),
        )
        return ApiResponse(
            json = runCatching { JSONObject(response.body) }.getOrNull(),
            fresh = parseCookies(response.setCookies()),
        )
    }

    /* ------------------------------------------------------------------ 解析 */

    /**
     * 登录态凭据：HttpOnly 的 `refresh_token`（真正的会话凭据），
     * 或登录后才下发的 `BBS-CSRF-TOKEN`。可见的 sessionId/cookieId 单独调接口仍是「未登录」。
     */
    private fun hasCredential(cookies: Map<String, String>): Boolean =
        !cookies["refresh_token"].isNullOrBlank() || !cookies["BBS-CSRF-TOKEN"].isNullOrBlank()

    private fun isSessionMessage(message: String?): Boolean =
        !message.isNullOrBlank() && SESSION_WORDS.any { message.contains(it) }

    private fun JSONObject.intOrNull(key: String): Int? {
        val raw = opt(key) ?: return null
        if (raw == JSONObject.NULL) return null
        return when (raw) {
            is Number -> raw.toInt()
            is String -> raw.trim().toIntOrNull()
            else -> null
        }
    }

    /** org.json 的 `optString` 会把 JSON null 变成字符串 "null"，这里统一挡掉。 */
    private fun JSONObject.stringOrNull(key: String): String? {
        val raw = opt(key)
        if (raw == null || raw == JSONObject.NULL) return null
        return raw.toString().trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }

    private fun failureKind(error: Throwable): FailureKind = when {
        error is HttpStatusException -> when {
            error.status == 401 || error.status == 403 -> FailureKind.SESSION
            error.status == 429 -> FailureKind.RATE_LIMIT
            error.status >= 500 -> FailureKind.SERVER
            else -> FailureKind.OTHER
        }
        error is IOException -> FailureKind.NETWORK
        else -> FailureKind.OTHER
    }

    private fun fail(
        message: String,
        resp: ApiResponse,
        cookies: Map<String, String>,
    ): PlatformRunResult = PlatformRunResult.failure(message).copy(
        refreshedCookies = mergeCookies(cookies, resp.fresh).takeIf { it != cookies },
    )

    private fun sessionExpired(): PlatformRunResult = PlatformRunResult.failure(
        "登录已过期，请重新登录",
        FailureKind.SESSION,
        sessionExpired = true,
    )

    /* ------------------------------------------------------------------ Cookie */

    private fun parseCookies(lines: List<String>): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (line in lines) {
            for (part in line.split(COOKIE_SEPARATOR)) {
                val pair = part.substringBefore(';').trim()
                val name = pair.substringBefore('=').trim()
                val value = pair.substringAfter('=', "").trim()
                if (name.isNotEmpty()) out[name] = value
            }
        }
        return out
    }

    private fun mergeCookies(
        current: Map<String, String>,
        fresh: Map<String, String>,
    ): Map<String, String> {
        if (fresh.isEmpty()) return current
        // Map 的 plus 是右边赢，新值放后面；空值代表服务端要求删除，也要保留这个覆盖语义
        return current + fresh
    }
}
