package com.heybox.checkin.core.platform.zaimanhua

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.RunTimeoutException
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLDecoder
import java.util.Base64

/**
 * 再漫画（zaimanhua）协议层。
 *
 * 网页登录后拿到 Bearer JWT；签到、任务、领奖都在 `/lpi/v1/task` 系列接口，
 * 无签名、无设备指纹、无验证码（验证码在网页登录页里由页面处理）。
 *
 * 只做每日签到并领取签到任务（id=8）的积分：评论、阅读、抽奖、活动页与 VIP 福利都不碰。
 * 2026-12-27 按公开实现整理协议，**尚未用真实账号验证**；首次真机执行时以日志里的
 * `errno` / `errmsg` 为准，未验证前不要宣称已支持。
 */
internal class ZaimanhuaClient(private val http: PlatformHttp) {

    companion object {
        /** 官方 App 形态：与 Android App 使用同一套 OkHttp 请求，优先走这里。 */
        private const val APP_API = "https://m.zaimanhua.com/lpi/v1"
        private const val APP_ORIGIN = "https://m.zaimanhua.com"
        private const val APP_REFERER = "https://m.zaimanhua.com/"

        /** Web 兜底：网页登录的同一套接口在 i 域也有一份。 */
        private const val WEB_API = "https://i.zaimanhua.com/lpi/v1"
        private const val WEB_ORIGIN = "https://i.zaimanhua.com"
        private const val WEB_REFERER = "https://i.zaimanhua.com/"

        private const val ACCOUNT_API = "https://account-api.zaimanhua.com/v1"
        private const val VERSION = "15"
        private const val CHECKIN_TASK_ID = 8L

        /** 服务端明确表示未登录。 */
        private const val ERRNO_SESSION = 99

        private val ALREADY_WORDS = listOf("已签到", "今日已签到", "已经签到", "请勿重复")
        private val CLAIMED_WORDS = listOf("已领取", "已完成", "已经领取", "重复领取")
        private val SESSION_WORDS = listOf(
            "请先登录", "未登录", "登录已过期", "登录失效", "登录已失效", "重新登录",
        )
        private val JWT = Regex("""eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+""")
    }

    /** 从网页登录态里解析出的账号信息。 */
    data class LoginInfo(
        val uid: String?,
        val token: String,
        val nickname: String?,
        val username: String?,
    )

    /** 登录态对应的账号信息。 */
    data class Profile(
        val uid: String,
        val name: String?,
    )

    /**
     * 解析 `lginfo` / `addinfo` / 单独 token Cookie。
     *
     * `lginfo` 是 URL 编码后再 Base64 的 JSON（也兼容未编码的 JSON）；
     * `addinfo` 是竖线分隔：uid|username|nickname|phone|...|token（索引 6）。
     * 官方网页登录后两种都可能出现，不能只认一种。
     */
    fun loginInfo(cookies: Map<String, String>): LoginInfo? {
        val lginfo = cookies["lginfo"]?.let(::decodeLoginCookie)
        val addinfo = cookies["addinfo"]?.let(::parseAddInfo)

        val token = sequenceOf(
            lginfo?.stringOrNull("token"),
            addinfo?.token,
            cookies["token"]?.takeIf { it.isNotBlank() },
            cookies["access_token"]?.takeIf { it.isNotBlank() },
            cookies.values.firstNotNullOfOrNull { JWT.find(it)?.value },
        ).firstOrNull { !it.isNullOrBlank() } ?: return null

        val uid = sequenceOf(
            lginfo?.stringOrNull("uid"),
            lginfo?.stringOrNull("user_id"),
            addinfo?.uid,
            cookies["uid"]?.takeIf { it.isNotBlank() },
        ).firstOrNull { !it.isNullOrBlank() }

        val nickname = sequenceOf(
            lginfo?.stringOrNull("nickname"),
            lginfo?.stringOrNull("name"),
            addinfo?.nickname,
            cookies["nickname"]?.takeIf { it.isNotBlank() },
        ).firstOrNull { !it.isNullOrBlank() }

        val username = sequenceOf(
            lginfo?.stringOrNull("username"),
            lginfo?.stringOrNull("user_name"),
            addinfo?.username,
        ).firstOrNull { !it.isNullOrBlank() }

        return LoginInfo(uid, token, nickname, username)
    }

    /**
     * 网页登录后读取账号：先用 token 调 `/userInfo/get` 校验，失败时退回 Cookie 里
     * 自带的信息（刚在网页里登录成功时，Cookie 比接口更可靠）。
     */
    fun profile(cookies: Map<String, String>): Profile? {
        val info = loginInfo(cookies) ?: return null
        val remote = runCatching { userInfo(info.token) }.getOrNull()
        val uid = remote?.uid ?: info.uid ?: return null
        return Profile(uid, remote?.name ?: info.nickname ?: info.username)
    }

    /** 只读登录态探测：任务列表回 errno=99 视为登录过期，断网/5xx 不判失效。 */
    fun probeSession(cookies: Map<String, String>): SessionProbeResult {
        val info = loginInfo(cookies) ?: return SessionProbeResult.Expired("再漫画登录已过期")
        return try {
            val result = fetchTaskList(info.token)
            when {
                result.errno == ERRNO_SESSION || result.sessionMessage -> SessionProbeResult.Expired("再漫画登录已过期")
                result.errno != 0 -> SessionProbeResult.Unavailable(
                    FailureKind.OTHER,
                    result.message.ifBlank { "读取任务失败（errno ${result.errno ?: "?"}）" },
                )
                else -> SessionProbeResult.Ok()
            }
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: Exception) {
            when (e) {
                is HeyboxHttpException -> when {
                    e.status == 401 || e.status == 403 -> SessionProbeResult.Expired("再漫画登录已过期")
                    e.status == 429 -> SessionProbeResult.Unavailable(FailureKind.RATE_LIMIT, "请求太频繁")
                    e.status >= 500 -> SessionProbeResult.Unavailable(FailureKind.SERVER, "服务异常")
                    else -> SessionProbeResult.Unavailable(FailureKind.OTHER, "HTTP ${e.status}")
                }
                is IOException -> SessionProbeResult.Unavailable(
                    FailureKind.NETWORK,
                    e.message ?: "网络不通",
                )
                else -> SessionProbeResult.Unavailable(
                    FailureKind.OTHER,
                    e.message?.takeIf(String::isNotBlank) ?: "探测失败",
                )
            }
        }
    }

    fun runDaily(
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit,
    ): PlatformRunResult {
        val info = loginInfo(cookies) ?: return sessionExpired()
        val token = info.token

        onStage("正在签到…")
        val sign = try {
            signIn(token)
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: HeyboxHttpException) {
            return httpFailure(e, "签到失败")
        } catch (e: IOException) {
            return PlatformRunResult.failure("签到失败：${e.message}", FailureKind.NETWORK)
        } catch (e: Exception) {
            return PlatformRunResult.failure(e.message ?: "签到失败")
        }

        if (sign.errno == ERRNO_SESSION || sign.sessionMessage) return sessionExpired()
        val alreadyByMessage = ALREADY_WORDS.any { sign.message.contains(it) }
        if (sign.errno != 0 && sign.errno != 1 && !alreadyByMessage) {
            return PlatformRunResult.failure(
                sign.message.ifBlank { "签到失败（errno ${sign.errno ?: "?"}）" },
                FailureKind.OTHER,
            )
        }
        val already = sign.errno == 1 || alreadyByMessage

        onStage("正在领取签到积分…")
        var tasks: TaskListData? = null
        var claimNetworkIncomplete = false
        try {
            tasks = fetchTaskList(token)
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: IOException) {
            // 签到已经成功，任务列表只是拿积分/连签；不要因为读列表失败就记成签到失败
            claimNetworkIncomplete = true
        } catch (e: Exception) {
            // 同样不吞签到成功；服务端/限流/解析错误也要标待补跑，不能静默把积分丢掉
            claimNetworkIncomplete = true
        }
        // 任务列表返回业务错误（如登录失效/风控）时同样拿不到可领取的积分，标成待补
        if (tasks != null && tasks.errno != 0) claimNetworkIncomplete = true

        var claimedPoints: Long? = null
        val checkTask = tasks?.tasks?.firstOrNull { it.id == CHECKIN_TASK_ID }
        if (tasks != null && tasks.errno == 0 && checkTask?.status == 2) {
            try {
                val claim = claimReward(token, CHECKIN_TASK_ID)
                if (claim.errno == ERRNO_SESSION || claim.sessionMessage) return sessionExpired()
                if (claim.ok || CLAIMED_WORDS.any { claim.message.contains(it) }) {
                    claimedPoints = checkTask.credits
                } else {
                    // 签到成功但积分没领到：不算整次失败，摘要里说明，下次执行会重试
                    claimNetworkIncomplete = true
                }
            } catch (e: RunTimeoutException) {
                throw e
            } catch (e: IOException) {
                claimNetworkIncomplete = true
            } catch (e: Exception) {
                claimNetworkIncomplete = true
            }
        }

        val points = sequenceOf(claimedPoints, sign.points)
            .firstOrNull { it != null && it > 0L }
        val days = sequenceOf(sign.days, tasks?.days).firstOrNull { it != null && it > 0L }
        val summary = buildString {
            append("再漫画 ")
            append(if (already) "今日已签到" else "签到成功")
            if (points != null) append(" · 积分 +").append(points)
            if (days != null) append(" · 连签 ").append(days).append(" 天")
            if (claimNetworkIncomplete) append("（积分领取待重试）")
        }
        return PlatformRunResult(
            success = true,
            summary = summary,
            tasks = mapOf("checkin" to "finish"),
            rewards = buildMap {
                put("signed", 1L)
                points?.let { put("points", it) }
                days?.let { put("days", it) }
            },
            networkIncomplete = claimNetworkIncomplete,
        )
    }

    /* ------------------------------------------------------------------ 请求 */

    private data class Envelope(
        val errno: Int?,
        val message: String,
        val json: JSONObject?,
        val sessionMessage: Boolean,
    ) {
        val ok: Boolean get() = errno == 0
    }

    private data class SignResult(
        val errno: Int?,
        val message: String,
        val sessionMessage: Boolean,
        val points: Long? = null,
        val days: Long? = null,
    )

    private data class TaskInfo(
        val id: Long?,
        val title: String,
        val status: Int?,
        val credits: Long?,
    )

    private data class TaskListData(
        val errno: Int?,
        val message: String,
        val sessionMessage: Boolean,
        val tasks: List<TaskInfo>,
        val days: Long?,
    )

    private fun signIn(token: String): SignResult {
        // App 形态：form `_v=15`，与官方 Android 客户端的请求一致
        val app = try {
            parseEnvelope(
                http.postForm(
                    "$APP_API/task/sign_in",
                    mapOf("_v" to VERSION),
                    headers = apiHeaders(token, APP_ORIGIN, APP_REFERER),
                ),
            )
        } catch (e: HeyboxHttpException) {
            if (e.status != 404 && e.status != 405) throw e
            null
        }
        val env = app ?: parseEnvelope(
            http.postJson(
                "$WEB_API/task/sign_in",
                "",
                headers = apiHeaders(token, WEB_ORIGIN, WEB_REFERER),
            ),
        )
        val data = env.json?.optJSONObject("data")
        return SignResult(
            errno = env.errno,
            message = env.message,
            sessionMessage = env.sessionMessage,
            points = data?.longOrNull("jifen") ?: data?.longOrNull("points") ?: data?.longOrNull("credits"),
            days = data?.longOrNull("continuousSignDays") ?: data?.longOrNull("signDays"),
        )
    }

    private fun fetchTaskList(token: String): TaskListData {
        val env = parseEnvelope(
            http.get(
                "$APP_API/task/list?_v=$VERSION",
                headers = apiHeaders(token, APP_ORIGIN, APP_REFERER),
            ),
        )
        val data = env.json?.optJSONObject("data")
        val task = data?.optJSONObject("task")
        val list = mutableListOf<TaskInfo>()
        fun add(array: JSONArray?) {
            if (array == null) return
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                list += TaskInfo(
                    id = item.longOrNull("id") ?: item.longOrNull("taskId"),
                    title = item.stringOrNull("title") ?: item.stringOrNull("name")
                        ?: item.stringOrNull("taskName").orEmpty(),
                    status = item.intOrNull("status"),
                    credits = item.optJSONObject("currency")?.longOrNull("credits")
                        ?: item.longOrNull("credits"),
                )
            }
        }
        add(task?.optJSONArray("dayTask"))
        add(task?.optJSONArray("newUserTask"))
        add(data?.optJSONArray("tasks"))
        add(data?.optJSONArray("list"))

        val sum = task?.optJSONObject("sumSignTask") ?: data?.optJSONObject("sumSignTask")
        val days = sum?.longOrNull("continuousSignDays")
            ?: sum?.longOrNull("sumSignDays")
            ?: data?.longOrNull("continuousSignDays")
        return TaskListData(
            errno = env.errno,
            message = env.message,
            sessionMessage = env.sessionMessage,
            tasks = list,
            days = days,
        )
    }

    private fun claimReward(token: String, taskId: Long): Envelope {
        val query = "task_id=$taskId&taskId=$taskId&id=$taskId&_v=$VERSION"
        return try {
            parseEnvelope(
                http.get(
                    "$APP_API/task/get_reward?$query",
                    headers = apiHeaders(token, APP_ORIGIN, APP_REFERER),
                ),
            )
        } catch (e: HeyboxHttpException) {
            if (e.status != 404 && e.status != 405) throw e
            parseEnvelope(
                http.get(
                    "$WEB_API/task/get_reward?$query",
                    headers = apiHeaders(token, WEB_ORIGIN, WEB_REFERER),
                ),
            )
        }
    }

    private fun userInfo(token: String): Profile? {
        val env = parseEnvelope(
            http.get(
                "$ACCOUNT_API/userInfo/get",
                headers = apiHeaders(token, WEB_ORIGIN, WEB_REFERER),
            ),
        )
        if (env.errno == ERRNO_SESSION || env.sessionMessage) return null
        if (env.errno != 0) return null
        val data = env.json?.optJSONObject("data") ?: return null
        val user = data.optJSONObject("user") ?: data.optJSONObject("userInfo") ?: data
        val uid = sequenceOf(
            user.stringOrNull("uid"),
            user.stringOrNull("user_id"),
            user.stringOrNull("id"),
            user.stringOrNull("userId"),
        ).firstOrNull { !it.isNullOrBlank() } ?: return null
        val name = sequenceOf(
            user.stringOrNull("nickname"),
            user.stringOrNull("username"),
            user.stringOrNull("name"),
        ).firstOrNull { !it.isNullOrBlank() }
        return Profile(uid, name)
    }

    private fun apiHeaders(token: String, origin: String, referer: String): Map<String, String> = mapOf(
        "Authorization" to "Bearer $token",
        "Accept" to "application/json",
        "Platform" to "h5",
        "Origin" to origin,
        "Referer" to referer,
    )

    private fun parseEnvelope(raw: String?): Envelope {
        val json = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
        val errno = json?.intOrNull("errno") ?: json?.intOrNull("code")
        val message = json?.stringOrNull("errmsg") ?: json?.stringOrNull("message").orEmpty()
        val session = errno == ERRNO_SESSION || SESSION_WORDS.any { message.contains(it) }
        return Envelope(errno, message, json, session)
    }

    private fun httpFailure(e: HeyboxHttpException, prefix: String): PlatformRunResult {
        val kind = when {
            e.status == 401 || e.status == 403 -> FailureKind.SESSION
            e.status == 429 -> FailureKind.RATE_LIMIT
            e.status >= 500 -> FailureKind.SERVER
            else -> FailureKind.OTHER
        }
        if (kind == FailureKind.SESSION) return sessionExpired()
        return PlatformRunResult.failure("$prefix：HTTP ${e.status}", kind)
    }

    private fun sessionExpired(): PlatformRunResult = PlatformRunResult.failure(
        "再漫画登录已过期，请重新登录",
        FailureKind.SESSION,
        sessionExpired = true,
    )

    /* ------------------------------------------------------------------ 解析 */

    private fun decodeLoginCookie(raw: String): JSONObject? {
        var value = raw.trim()
        repeat(3) {
            if (value.startsWith("{")) {
                runCatching { JSONObject(value) }.getOrNull()?.let { return it }
            }
            for (decoder in listOf(Base64.getDecoder(), Base64.getUrlDecoder())) {
                val text = runCatching { String(decoder.decode(value), Charsets.UTF_8) }.getOrNull()
                if (text != null && text.trim().startsWith("{")) {
                    runCatching { JSONObject(text) }.getOrNull()?.let { return it }
                }
            }
            val decoded = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
            if (decoded == value) return null
            value = decoded
        }
        return null
    }

    private data class AddInfo(
        val uid: String?,
        val username: String?,
        val nickname: String?,
        val token: String?,
    )

    private fun parseAddInfo(raw: String): AddInfo? {
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        val parts = decoded.split('|')
        if (parts.size < 4) return null
        val token = parts.getOrNull(6)?.takeIf { it.isNotBlank() }
            ?: JWT.find(decoded)?.value
        return AddInfo(
            uid = parts.getOrNull(0)?.takeIf { it.isNotBlank() },
            username = parts.getOrNull(1)?.takeIf { it.isNotBlank() },
            nickname = parts.getOrNull(2)?.takeIf { it.isNotBlank() },
            token = token,
        )
    }

    private fun JSONObject.intOrNull(key: String): Int? {
        val raw = opt(key) ?: return null
        if (raw == JSONObject.NULL) return null
        return when (raw) {
            is Number -> raw.toInt()
            is String -> raw.trim().toIntOrNull()
            else -> null
        }
    }

    private fun JSONObject.longOrNull(key: String): Long? {
        val raw = opt(key) ?: return null
        if (raw == JSONObject.NULL) return null
        return when (raw) {
            is Number -> raw.toLong()
            is String -> raw.trim().toLongOrNull()
            else -> null
        }
    }

    private fun JSONObject.stringOrNull(key: String): String? {
        val raw = opt(key) ?: return null
        if (raw == JSONObject.NULL) return null
        return raw.toString().trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }
}
