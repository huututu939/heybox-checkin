package com.heybox.checkin.core.platform.sonkwo

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 杉果（SONKWO）协议层。
 *
 * 网页登录后凭据以 Cookie 形式落在 `.sonkwo.cn`：`access_token` 是 Bearer，
 * `id` 是账号标识，`refresh_token` 用来在过期后换新，不用重新登录。
 * 签到现在走任务中心的 `activity/clockIn`，每天一次，奖励果豆。
 *
 * 参考 qd-today 的杉果签到模板与官网前端（接口是公开的网页请求，未使用 App 签名）。
 */
internal class SonkwoClient(private val http: PlatformHttp) {

    companion object {
        const val API = "https://api.sonkwo.cn"

        private const val ACCEPT = "application/vnd.sonkwo.v2+json"

        private const val UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

        private const val FORM = "sonkwo_version=1&sonkwo_client=web"

        /** 令牌过期时换新的地址；和网页端用的是同一个。 */
        private const val REFRESH_URL = "$API/auth/session/login/refresh"
    }

    private class SessionExpired : Exception()

    /** 今天已经签过：服务端用 greater_than 表示「积分不能再加」。 */
    private class AlreadyChecked : Exception()

    private class ApiError(message: String) : Exception(message)

    /**
     * 刷新令牌的结果。
     *
     * 「网络问不到」和「服务端明确拒绝」必须分开：前者只是这一趟没成功，账号还是好的；
     * 后者才是真的掉登录。混在一起的话，网络一抖就会把账号标成「登录已过期」，
     * 用户明明没动过却被要求重新登录。
     */
    private sealed interface Refresh {
        /** 换到了新凭据。 */
        data class Ok(val cookies: Map<String, String>) : Refresh

        /** 服务端明确拒绝：refresh_token 本身无效或过期。 */
        data object Rejected : Refresh

        /** 暂时问不到（网络或服务端故障），过一会儿还能再试。 */
        data class Unreachable(val message: String, val kind: FailureKind) : Refresh
    }

    fun runDaily(
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit,
    ): PlatformRunResult {
        var jar = cookies
        var refreshed: Map<String, String>? = null
        if (jar["access_token"].isNullOrBlank()) return sessionExpired(null)

        // 刷新过就尽量把新凭据带回去，哪怕这次签到失败，下次也不用再拿旧 refresh_token 试
        fun fail(message: String, kind: FailureKind = FailureKind.OTHER) =
            PlatformRunResult.failure(message, kind).copy(refreshedCookies = refreshed)

        fun expired() = sessionExpired(refreshed)

        fun unreachable(refresh: Refresh.Unreachable) =
            fail("刷新登录凭据失败：${refresh.message}", refresh.kind)

        onStage("正在检查杉果签到状态…")
        // 网页端把过期时间写进 Cookie（绝对毫秒）。快到期就先换，
        // 省掉一次注定 401 的请求，也不依赖服务端用哪种错误码表示过期。
        if (accessExpiring(jar)) {
            when (val next = refresh(jar)) {
                is Refresh.Ok -> {
                    jar = next.cookies
                    refreshed = next.cookies
                }
                // 主动刷新被拒：手里的 access_token 也许还没真过期，继续往下试
                Refresh.Rejected -> Unit
                is Refresh.Unreachable -> return unreachable(next)
            }
        }
        val before = try {
            clockInfo(jar)
        } catch (e: SessionExpired) {
            // 网页端的 access_token 会过期，先拿 refresh_token 换一张再试；
            // 换不了才让用户重新登录。
            val next = refresh(jar)
            if (next !is Refresh.Ok) {
                return if (next is Refresh.Unreachable) unreachable(next) else expired()
            }
            jar = next.cookies
            refreshed = jar
            try {
                clockInfo(jar)
            } catch (e2: SessionExpired) {
                return expired()
            } catch (e2: IOException) {
                return fail("检查签到状态失败：${e2.message}", FailureKind.NETWORK)
            } catch (e2: Exception) {
                return fail(e2.message ?: "检查签到状态失败")
            }
        } catch (e: IOException) {
            return fail("检查签到状态失败：${e.message}", FailureKind.NETWORK)
        } catch (e: Exception) {
            return fail(e.message ?: "检查签到状态失败")
        }

        if (signedToday(before)) {
            return PlatformRunResult(
                success = true,
                summary = "杉果 今日已签到",
                tasks = mapOf("clock_in" to "finish"),
                rewards = mapOf("signed" to 1L),
                refreshedCookies = refreshed,
            )
        }

        onStage("正在签到…")
        val score = try {
            doClockIn(jar)
        } catch (e: AlreadyChecked) {
            return PlatformRunResult(
                success = true,
                summary = "杉果 今日已签到",
                tasks = mapOf("clock_in" to "finish"),
                rewards = mapOf("signed" to 1L),
                refreshedCookies = refreshed,
            )
        } catch (e: SessionExpired) {
            val next = refresh(jar)
            if (next !is Refresh.Ok) {
                return if (next is Refresh.Unreachable) unreachable(next) else expired()
            }
            jar = next.cookies
            refreshed = next.cookies
            try {
                doClockIn(jar)
            } catch (e2: AlreadyChecked) {
                return PlatformRunResult(
                    success = true,
                    summary = "杉果 今日已签到",
                    tasks = mapOf("clock_in" to "finish"),
                    rewards = mapOf("signed" to 1L),
                    refreshedCookies = refreshed,
                )
            } catch (e2: SessionExpired) {
                return expired()
            } catch (e2: IOException) {
                return fail("签到失败：${e2.message}", FailureKind.NETWORK)
            } catch (e2: Exception) {
                return fail(e2.message ?: "签到失败")
            }
        } catch (e: IOException) {
            return fail("签到失败：${e.message}", FailureKind.NETWORK)
        } catch (e: Exception) {
            return fail(e.message ?: "签到失败")
        }

        return PlatformRunResult(
            success = true,
            summary = if (score > 0) "杉果 果豆 +$score" else "杉果 签到成功",
            tasks = mapOf("clock_in" to "finish"),
            rewards = buildMap {
                put("signed", 1L)
                if (score > 0) put("beans", score)
            },
            refreshedCookies = refreshed,
        )
    }

    /**
     * access_token 是否已经到期或马上到期。
     *
     * Cookie 里的 `access_token_expires_in` 是网页端写的绝对毫秒时间戳；
     * 只认这个量级，存的是秒数或纯时长时不猜，等 401 之后再走刷新。
     */
    private fun accessExpiring(cookies: Map<String, String>): Boolean {
        val at = cookies["access_token_expires_in"]?.toLongOrNull() ?: return false
        if (at < 1_000_000_000_000L) return false
        return at - System.currentTimeMillis() <= 5 * 60_000L
    }

    /** 今天的签到记录：网页端也是先读 lastClockInAt 再决定要不要提交。 */
    private fun clockInfo(cookies: Map<String, String>): JSONObject {
        val json = request {
            http.get("$API/activity/clockIn/clockInfo?$FORM", headers = headers(cookies))
        }
        ensureOk(json)
        return json
    }

    /**
     * 只读登录态探测：签到记录接口同样要求有效 token。
     *
     * 关键点和 [runDaily] 一样：`access_token` 过期时先用 `refresh_token` 换新。
     * 以前这里直接查 clockInfo，token 过期就报「登录已过期」——用户去签一次到
     * （runDaily 会刷新）又好了，自检却误报成掉登录。
     */
    internal fun probeSession(cookies: Map<String, String>): SessionProbeResult {
        var jar = cookies
        var refreshed: Map<String, String>? = null

        // 快到期就先换，省掉一次注定 401 的请求。
        if (accessExpiring(jar)) {
            when (val next = refresh(jar)) {
                is Refresh.Ok -> {
                    jar = next.cookies
                    refreshed = jar
                }
                Refresh.Rejected -> Unit
                is Refresh.Unreachable ->
                    return SessionProbeResult.Unavailable(next.kind, next.message, refreshed)
            }
        }

        fun probeOnce(): SessionProbeResult = try {
            clockInfo(jar)
            SessionProbeResult.Ok(refreshed)
        } catch (e: AlreadyChecked) {
            // 「今天已经签过」不是登录问题，凭据还有效
            SessionProbeResult.Ok(refreshed)
        } catch (e: SessionExpired) {
            // access_token 过期：换一张再试；换不了才让用户重新登录。
            when (val next = refresh(jar)) {
                is Refresh.Ok -> {
                    jar = next.cookies
                    refreshed = jar
                    try {
                        clockInfo(jar)
                        SessionProbeResult.Ok(refreshed)
                    } catch (e2: AlreadyChecked) {
                        SessionProbeResult.Ok(refreshed)
                    } catch (e2: SessionExpired) {
                        SessionProbeResult.Expired("杉果登录已过期", refreshed)
                    } catch (e2: IOException) {
                        SessionProbeResult.Unavailable(
                            FailureKind.NETWORK,
                            e2.message ?: "网络不通",
                            refreshed,
                        )
                    } catch (e2: Exception) {
                        SessionProbeResult.Unavailable(
                            FailureKind.OTHER,
                            e2.message ?: "探测失败",
                            refreshed,
                        )
                    }
                }
                Refresh.Rejected -> SessionProbeResult.Expired("杉果登录已过期", refreshed)
                is Refresh.Unreachable ->
                    SessionProbeResult.Unavailable(next.kind, next.message, refreshed)
            }
        } catch (e: IOException) {
            SessionProbeResult.Unavailable(FailureKind.NETWORK, e.message ?: "网络不通", refreshed)
        } catch (e: Exception) {
            SessionProbeResult.Unavailable(FailureKind.OTHER, e.message ?: "探测失败", refreshed)
        }

        return probeOnce()
    }

    /** 提交签到，返回拿到的果豆数；0 表示没带奖励字段。 */
    private fun doClockIn(cookies: Map<String, String>): Long {
        val json = request {
            http.postForm(
                "$API/activity/clockIn/doClockIn",
                form = mapOf("sonkwo_version" to "1", "sonkwo_client" to "web"),
                headers = headers(cookies),
            )
        }
        ensureOk(json)
        return json.optJSONObject("data")?.optLong("score", 0L) ?: 0L
    }

    /**
     * 统一把 HTTP 错误翻译成三类：登录失效、今天已签、普通失败。
     *
     * 杉果的错误大多是非 2xx JSON，`errorMsg` 已经是给用户看的中文。
     */
    private fun request(block: () -> String): JSONObject {
        val text = try {
            block()
        } catch (e: HeyboxHttpException) {
            val json = runCatching { JSONObject(e.body) }.getOrNull()
            when {
                json?.optInt("errorCode") == 1000 || json?.optInt("errorCode") == 401 -> throw SessionExpired()
                e.status == 401 || e.status == 403 -> throw SessionExpired()
                json != null && alreadyChecked(json) -> throw AlreadyChecked()
                else -> throw ApiError(
                    json?.optString("errorMsg")?.takeIf { it.isNotBlank() }
                        ?: "HTTP ${e.status}",
                )
            }
        }
        val json = runCatching { JSONObject(text) }.getOrNull()
            ?: throw ApiError("杉果返回了无法解析的内容")
        if (json.optInt("errorCode") == 1000 || json.optInt("errorCode") == 401) throw SessionExpired()
        return json
    }

    private fun ensureOk(json: JSONObject) {
        if (json.optBoolean("success", true)) return
        if (alreadyChecked(json)) throw AlreadyChecked()
        throw ApiError(json.optString("errorMsg").takeIf { it.isNotBlank() } ?: "杉果签到失败")
    }

    private fun alreadyChecked(json: JSONObject): Boolean {
        val messages = json.optJSONObject("messages") ?: return false
        return messages.opt("operation")?.toString().orEmpty().contains("greater_than")
    }

    /** 今天是否已经签过：网页端也读 lastClockInAt，可能给字符串也可能给时间戳。 */
    private fun signedToday(json: JSONObject): Boolean {
        val raw = json.optJSONObject("data")?.opt("lastClockInAt") ?: return false
        val zone = ZoneId.of("Asia/Shanghai")
        val today = LocalDate.now(zone)
        val last = when (raw) {
            is Number -> {
                val value = raw.toLong()
                // 秒和毫秒都见过：小于 1e12 的先按秒处理
                val ms = if (value < 1_000_000_000_000L) value * 1000 else value
                Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
            }
            is String -> raw.take(10).takeIf { it.length == 10 }
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            else -> null
        }
        return last == today
    }

    /**
     * 用 refresh_token 换新的 access_token。
     *
     * 请求体和网页端保持一致：字段名是驼峰的 `refreshToken`。发 `refresh_token`
     * 服务端会当成没带令牌，回 400 + `{"errorCode":401,"errorMsg":"未登录"}`——
     * 表现就是每天第一次自动执行都「掉登录」，要用户重新登录。
     *
     * 只有服务端**明确拒绝**令牌时才返回 [Refresh.Rejected]；网络不通、5xx、返回的不是
     * JSON 都算「暂时问不到」，交给调用方按网络/服务端失败重试，不能把账号标成过期。
     */
    private fun refresh(cookies: Map<String, String>): Refresh {
        val refreshToken = cookies["refresh_token"]?.takeIf { it.isNotBlank() }
            ?: return Refresh.Rejected
        val body = """{"refreshToken":${JSONObject.quote(refreshToken)}}"""
        val text = try {
            http.postJson(
                REFRESH_URL,
                body = body,
                cookies = cookies,
                headers = mapOf(
                    "Accept" to ACCEPT,
                    "User-Agent" to UA,
                    "Origin" to "https://www.sonkwo.cn",
                    "Referer" to "https://www.sonkwo.cn/points",
                    "X-STAGING-REGION" to "cn",
                ),
            )
        } catch (e: IOException) {
            return Refresh.Unreachable(e.message ?: "网络不可用", FailureKind.NETWORK)
        } catch (e: HeyboxHttpException) {
            return when {
                // 5xx 是服务端临时故障，429 是请求太快：都不是掉登录
                e.status in 500..599 -> Refresh.Unreachable("HTTP ${e.status}", FailureKind.SERVER)
                e.status == 429 -> Refresh.Unreachable("请求太频繁", FailureKind.RATE_LIMIT)
                // 400/401 才是「这枚 refresh_token 换不了」
                else -> Refresh.Rejected
            }
        } catch (e: Exception) {
            return Refresh.Unreachable(e.message ?: "请求失败", FailureKind.SERVER)
        }
        val json = runCatching { JSONObject(text) }.getOrElse {
            // 风控/网关偶尔回一整页 HTML，不能据此判定登录过期
            return Refresh.Unreachable("杉果返回了无法解析的内容", FailureKind.SERVER)
        }
        val data = json.optJSONObject("data") ?: return Refresh.Rejected
        // optString 会把 JSON null 读成字符串 "null"，不能拿它覆盖有效凭据
        fun textOf(key: String): String? =
            if (data.isNull(key)) null else data.optString(key).takeIf { it.isNotBlank() && it != "null" }
        val token = textOf("token") ?: textOf("access_token") ?: return Refresh.Rejected
        val next = cookies.toMutableMap()
        next["access_token"] = token
        // 响应是驼峰（网页端拿到后才转成下划线存 Cookie），两种都认
        (textOf("refreshToken") ?: textOf("refresh_token"))?.let { next["refresh_token"] = it }
        // 网页端把过期时间存成绝对毫秒：created_at + expires_in * 1000。
        // 响应没给时间就把旧值删掉，免得已过期的旧戳让之后每次都白刷一遍。
        val createdAt = data.optLong("createdAt", data.optLong("created_at", 0L))
        val expiresIn = data.optLong("expiresIn", data.optLong("expires_in", 0L))
        if (createdAt > 0L && expiresIn > 0L) {
            next["access_token_expires_in"] = (createdAt + expiresIn * 1000L).toString()
        } else {
            next.remove("access_token_expires_in")
        }
        return Refresh.Ok(next)
    }

    private fun headers(cookies: Map<String, String>): Map<String, String> = mapOf(
        "Accept" to ACCEPT,
        "Authorization" to "Bearer ${cookies["access_token"].orEmpty()}",
        "User-Agent" to UA,
        "Origin" to "https://www.sonkwo.cn",
        "Referer" to "https://www.sonkwo.cn/points",
        // 网页端会给所有请求带上区域标记，国内站固定 cn
        "X-STAGING-REGION" to "cn",
    )

    /**
     * 登录过期的统一结果。刷新过就把新凭据带回去——哪怕这次仍然失败，
     * 下次也不用再拿已经被服务端换掉的旧 refresh_token 试。
     */
    private fun sessionExpired(
        refreshed: Map<String, String>?,
    ) = PlatformRunResult.failure(
        "登录已过期，请在杉果网页重新登录",
        FailureKind.SESSION,
        sessionExpired = true,
    ).copy(refreshedCookies = refreshed)
}
