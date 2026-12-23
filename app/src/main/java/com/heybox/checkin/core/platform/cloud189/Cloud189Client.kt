package com.heybox.checkin.core.platform.cloud189

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.platform.PlatformAuth
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.core.platform.QrState
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.net.URL
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 天翼云盘（CLOUD189）协议层。
 *
 * 登录只有官方的扫码登录一条路：`getUUID.do` 给一段链接，画成二维码让天翼云盘 App 扫，
 * 轮询 `qrcodeLoginState.do`，扫完拿回调地址换 `sessionKey` 和一对 token。
 * 之后每天用 `accessToken` 换新的 `sessionKey`，被拒了再用 `refreshToken` 续。
 *
 * 不做账号密码，也不做网页登录：新设备用密码登录会撞上设备锁，要短信二次验证；
 * 网页登录在手机上只剩「本机号码一键登录」，没有电信卡加移动数据就是白屏。
 *
 * 协议按 wes-lin/cloud189-sdk（MIT）移植；签到与容量是网页端自己的请求，不带 App 签名。
 */
internal class Cloud189Client(
    private val http: PlatformHttp,
    /**
     * 跟随重定向的 GET，返回页面内容。登录页的入口是个 302，统一传输层不跟随，
     * 所以这一步单独做。
     */
    private val follow: (url: String) -> String = ::followRedirects,
    private val now: () -> Long = { System.currentTimeMillis() },
) {

    /** 服务端明确不收手里的凭据或票据：换不出新的，只能重新登录。 */
    private class Rejected(message: String) : Exception(message)

    /** 接口回了但读不懂，或者是服务端自己的问题；不能据此判定掉登录。 */
    private class Unreadable(message: String, val kind: FailureKind) : Exception(message)

    /** 换会话的几种结局。 */
    private sealed interface Session {
        class Ok(val cookies: Map<String, String>, val sessionKey: String) : Session

        /**
         * 手里的凭据换不出新的。
         *
         * [refreshed] 是途中已经换到的新凭据：续期成功、后面的步骤却失败时，
         * 旧的 refresh_token 多半已经作废，不写回去第二天一定要求重登。
         */
        class Rejected(val refreshed: Map<String, String>? = null) : Session
        class Unreachable(
            val message: String,
            val kind: FailureKind,
            val refreshed: Map<String, String>? = null,
        ) : Session
    }

    companion object {
        private const val LABEL = "天翼云盘"
        private const val WEB = "https://cloud.189.cn"
        private const val AUTH = "https://open.e.189.cn"
        private const val API = "https://api.cloud.189.cn"
        private const val APP_ID = "8025431004"
        private const val RETURN_URL =
            "https://m.cloud.189.cn/zhuanti/2020/loginErrorPc/index.html"

        /** 登录和接口都用同一个桌面 UA，跟参考实现一致。 */
        private const val UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        private const val ACCEPT = "application/json;charset=UTF-8"

        /** 凭据 Map 里的键。 */
        const val KEY_ACCESS = "accessToken"
        const val KEY_REFRESH = "refreshToken"
        const val KEY_SESSION = "sessionKey"

        /** 扫码轮询的状态码。 */
        private const val QR_SUCCESS = 0
        private const val QR_WAITING = -106
        private const val QR_SCANNED = -11002
        private const val QR_EXPIRED = -11001

        /** `refreshToken.do` 的这个结果码表示 refresh_token 本身作废了。 */
        private const val RESULT_REFRESH_INVALID = -117

        /** 我们的请求没带参数。只会在代码写错时出现，和凭据无关。 */
        private const val RES_INVALID_ARGUMENT = "InvalidArgument"

        /**
         * 明确表示「手里的凭据不被接受」的业务码。
         *
         * 只有这些才允许把账号标成登录过期；SystemBusy、参数错误等一律按暂时失败走重试。
         */
        private val REJECT_CODES = setOf(
            "UserInvalidOpenToken", "InvalidSessionKey", "InvalidSession",
            "InvalidAccessToken", "InvalidToken", "InvalidRefreshToken",
            "UserInvalidToken", "SessionExpired", "LoginExpired", "UserNotLogin",
            // 扫码回调地址是一次性的：用过 / 超时就该提示重新扫码
            "AnalysisRedirectURLAbnormal",
        )

        private val CHECK_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

        /** 账号 id：账号名多半是手机号，不能明文落进账号列表，存哈希。 */
        internal fun accountHash(loginName: String): String {
            val sha = MessageDigest.getInstance("SHA-256")
                .digest(loginName.trim().lowercase().toByteArray(Charsets.UTF_8))
            return sha.joinToString("") { "%02x".format(it) }.take(16)
        }

        /** 界面上只露账号名的头尾。 */
        internal fun maskLoginName(name: String): String {
            val at = name.indexOf('@')
            if (at > 0) return name.take(minOf(2, at)) + "***" + name.substring(at)
            return when {
                name.length >= 7 -> name.take(3) + "****" + name.takeLast(4)
                name.length >= 3 -> name.take(1) + "***" + name.takeLast(1)
                else -> "***"
            }
        }

        /**
         * 天翼的布尔值两种写法都见过：JSON 的 true / false，和字符串 "true" / "false"。
         * 只认一种会把「刚签上」读成「已签过」。
         */
        internal fun flag(value: Any?): Boolean? = when (value) {
            is Boolean -> value
            is Number -> value.toInt() != 0
            is String -> when (value.trim().lowercase()) {
                "true", "1" -> true
                "false", "0" -> false
                else -> null
            }
            else -> null
        }

        /** 成功时 `res_code` 是 0，失败时是一段大写开头的英文说明。 */
        private fun resCode(json: JSONObject): String? =
            json.opt("res_code")?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != "0" }

        /**
         * org.json 的 `optString` 对 JSON null 会返回字符串 "null"，
         * 直接判 `isNotBlank()` 会把 null 当成有效 token 写回存储。
         */
        private fun JSONObject.stringOrNull(key: String): String? {
            val raw = opt(key)
            if (raw == null || raw == JSONObject.NULL) return null
            return raw.toString().trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
        }

        /** 登录页的入口；真正的登录表单在它 302 过去的那一页上。 */
        private fun unifyUrl(stamp: Long): String =
            "$WEB/api/portal/unifyLoginForPC.action?appId=$APP_ID&clientType=10020" +
                "&returnURL=${encode(RETURN_URL)}&timeStamp=$stamp"

        private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

        private fun webHeaders(): Map<String, String> = mapOf(
            "Accept" to ACCEPT,
            "User-Agent" to UA,
            "Referer" to "$WEB/web/main/",
        )

        private fun authHeaders(): Map<String, String> = mapOf(
            "Accept" to ACCEPT,
            "User-Agent" to UA,
            "Referer" to AUTH,
        )

        private fun followRedirects(url: String): String {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 10_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "text/html,*/*")
            }
            try {
                val code = conn.responseCode
                val stream = if (code in 200..399) conn.inputStream else conn.errorStream
                val body = stream?.use { it.readBytes() }?.toString(Charsets.UTF_8).orEmpty()
                if (code !in 200..399) throw HeyboxHttpException(code, body.take(200))
                return body
            } finally {
                conn.disconnect()
            }
        }
    }

    /* ------------------------------------------------------------------ 登录 */

    /** 登录二维码：第一项是要画成码的链接，第二项是轮询用的 key。 */
    fun generateQr(): Pair<String, String> {
        val html = follow(unifyUrl(now()))
        fun pick(name: String) = Regex("""\b$name = "(.+?)"""")
            .find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
        val lt = pick("lt") ?: throw Unreadable("天翼登录页读取失败", FailureKind.SERVER)
        val paramId = pick("paramId") ?: throw Unreadable("天翼登录页读取失败", FailureKind.SERVER)
        val reqId = pick("reqId") ?: throw Unreadable("天翼登录页读取失败", FailureKind.SERVER)

        val json = post(
            "$AUTH/api/logbox/oauth2/getUUID.do",
            mapOf("appId" to APP_ID),
        )
        // uuid 本身就是二维码的内容：天翼云盘 App 扫到它才会去确认登录
        val uuid = json.stringOrNull("uuid")
            ?: throw Unreadable("天翼没有返回二维码", FailureKind.OTHER)
        val encry = json.stringOrNull("encryuuid")
            ?: throw Unreadable("天翼没有返回二维码", FailureKind.OTHER)
        val key = JSONObject().apply {
            put("uuid", uuid)
            put("encry", encry)
            put("lt", lt)
            put("paramId", paramId)
            put("reqId", reqId)
        }.toString()
        return uuid to key
    }

    /** 轮询一次扫码状态。扫完直接换好会话，交给界面落库。 */
    fun pollQr(key: String): QrState {
        val qr = runCatching { JSONObject(key) }.getOrNull()
            ?: return QrState.Failed("二维码已失效，正在换一张")
        val json = try {
            post(
                "$AUTH/api/logbox/oauth2/qrcodeLoginState.do",
                mapOf(
                    "appId" to APP_ID,
                    "clientType" to "10020",
                    "returnUrl" to RETURN_URL,
                    "paramId" to qr.stringOrNull("paramId").orEmpty(),
                    "uuid" to qr.stringOrNull("uuid").orEmpty(),
                    "encryuuid" to qr.stringOrNull("encry").orEmpty(),
                    "date" to CHECK_DATE.format(
                        Instant.ofEpochMilli(now()).atZone(ZoneId.of("Asia/Shanghai")),
                    ),
                    "timeStamp" to now().toString(),
                ),
                headers = mapOf(
                    "Reqid" to qr.stringOrNull("reqId").orEmpty(),
                    "lt" to qr.stringOrNull("lt").orEmpty(),
                ),
            )
        } catch (e: Exception) {
            // 轮询失败换一张码就好：票据有时效，卡在旧的上没有意义
            return QrState.Failed(e.message?.takeIf { it.isNotBlank() } ?: "网络异常")
        }
        if (!json.has("status")) {
            // 票据失效时不用 status 报，走的是 result / msg
            val msg = json.stringOrNull("msg") ?: "二维码已失效"
            return QrState.Failed(msg)
        }
        return when (json.optInt("status", Int.MIN_VALUE)) {
            QR_WAITING -> QrState.Waiting
            QR_SCANNED -> QrState.Scanned
            QR_EXPIRED -> QrState.Expired
            QR_SUCCESS -> {
                val redirect = json.stringOrNull("redirectUrl")
                    ?: return QrState.Failed("天翼没有返回登录结果")
                try {
                    QrState.Success(authOf(sessionFor(mapOf("redirectURL" to redirect))))
                } catch (e: Rejected) {
                    // 回调地址是一次性的：确认得太慢或已经用过，都只能重新扫
                    QrState.Failed("登录结果已失效，请重新扫码")
                } catch (e: Exception) {
                    QrState.Failed(e.message?.takeIf { it.isNotBlank() } ?: "登录失败")
                }
            }
            // 其他状态码没见过：把号码交给用户，别自己猜
            else -> QrState.Failed("天翼返回了未知的扫码状态（${json.opt("status")}）")
        }
    }

    /* ------------------------------------------------------------------ 每日 */

    fun runDaily(
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit,
    ): PlatformRunResult {
        if (cookies[KEY_ACCESS].isNullOrBlank() && cookies[KEY_REFRESH].isNullOrBlank()) {
            return expired(null)
        }

        onStage("正在获取天翼云盘登录态…")
        val session = openSession(cookies)
        val refreshed = when (session) {
            is Session.Ok -> session.cookies.takeIf { it != cookies }
            is Session.Rejected -> return expired(session.refreshed)
            is Session.Unreachable ->
                return PlatformRunResult.failure(session.message, session.kind)
                    .copy(refreshedCookies = session.refreshed)
        }

        onStage("正在签到…")
        val (fresh, bonus) = try {
            userSign(session.sessionKey)
        } catch (e: IOException) {
            return PlatformRunResult.failure("签到失败：${e.message}", FailureKind.NETWORK)
                .copy(refreshedCookies = refreshed)
        } catch (e: Unreadable) {
            return PlatformRunResult.failure(e.message ?: "签到失败", e.kind)
                .copy(refreshedCookies = refreshed)
        } catch (e: Exception) {
            // 会话是刚换的，签到却被拒：多半是风控或时序，不算掉登录，走常规重试
            return PlatformRunResult.failure(e.message ?: "签到失败", FailureKind.OTHER)
                .copy(refreshedCookies = refreshed)
        }

        // 容量只是给界面看的，读不到不影响签到结果
        val totalMb = runCatching { capacityMb(session.sessionKey) }.getOrNull()

        val rewards = buildMap {
            put("signed", 1L)
            // 已签过时接口自报的数字含义不确定，不当成「今天又得了这么多」记下来
            if (fresh && bonus > 0L) put("bonus", bonus)
            totalMb?.let { put("capacity", it) }
        }
        return PlatformRunResult(
            success = true,
            summary = when {
                !fresh -> "$LABEL 今日已签到"
                bonus > 0L -> "$LABEL 签到成功 +$bonus MB"
                else -> "$LABEL 签到成功"
            },
            tasks = mapOf("sign" to "finish"),
            rewards = rewards,
            refreshedCookies = refreshed,
        )
    }

    /**
     * 每天跑之前换一个新的 sessionKey。
     *
     * 先用手里的 accessToken；被拒了再拿 refreshToken 续一张。
     * 网络不通、服务端故障、被限流都算「暂时问不到」，不能把账号标成登录过期。
     */
    private fun openSession(cookies: Map<String, String>): Session {
        cookies[KEY_ACCESS]?.takeIf { it.isNotBlank() }?.let { access ->
            when (val first = trySession(cookies, access)) {
                is Session.Ok -> return first
                is Session.Rejected -> Unit
                is Session.Unreachable -> return first
            }
        }
        val refresh = cookies[KEY_REFRESH]?.takeIf { it.isNotBlank() }
            // accessToken 被拒、又没有 refreshToken 可续：只能重新登录
            ?: return Session.Rejected()
        val tokens = try {
            val json = renew(refresh)
            val access = json.stringOrNull(KEY_ACCESS)
                ?: throw Unreadable("天翼没有返回新的登录凭据", FailureKind.SERVER)
            cookies + mapOf(
                KEY_ACCESS to access,
                KEY_REFRESH to (json.stringOrNull(KEY_REFRESH) ?: refresh),
            )
        } catch (e: Rejected) {
            return Session.Rejected()
        } catch (e: Unreadable) {
            return Session.Unreachable(e.message ?: "续期失败", e.kind)
        } catch (e: IOException) {
            return Session.Unreachable("续期登录凭据失败：${e.message}", FailureKind.NETWORK)
        } catch (e: Exception) {
            return Session.Unreachable(e.message ?: "续期失败", FailureKind.OTHER)
        }
        when (val second = trySession(tokens, tokens.getValue(KEY_ACCESS))) {
            is Session.Ok -> return second
            is Session.Rejected -> return Session.Rejected(tokens)
            is Session.Unreachable ->
                return Session.Unreachable(second.message, second.kind, tokens)
        }
    }

    /**
     * 只读登录态探测。
     *
     * 换一张 sessionKey 就够判断凭据还有没有效；换不出来分两种：
     * 服务端明确拒绝（凭据作废）和暂时问不到（网络/服务异常），后者不能当过期。
     */
    internal fun probeSession(cookies: Map<String, String>): SessionProbeResult {
        if (cookies[KEY_ACCESS].isNullOrBlank() && cookies[KEY_REFRESH].isNullOrBlank()) {
            return SessionProbeResult.Expired("没有天翼云盘登录凭据")
        }
        return when (val session = openSession(cookies)) {
            is Session.Ok -> SessionProbeResult.Ok(session.cookies.takeIf { it != cookies })
            is Session.Rejected -> SessionProbeResult.Expired(
                "天翼云盘登录已过期",
                session.refreshed,
            )
            is Session.Unreachable -> SessionProbeResult.Unavailable(
                session.kind,
                session.message,
                session.refreshed,
            )
        }
    }

    /** 用 accessToken 换 sessionKey。 */
    private fun trySession(cookies: Map<String, String>, access: String): Session {
        val session = try {
            sessionFor(mapOf(KEY_ACCESS to access))
        } catch (e: Rejected) {
            return Session.Rejected()
        } catch (e: Unreadable) {
            return Session.Unreachable(e.message ?: "获取登录态失败", e.kind)
        } catch (e: IOException) {
            return Session.Unreachable("获取登录态失败：${e.message}", FailureKind.NETWORK)
        } catch (e: Exception) {
            return Session.Unreachable(e.message ?: "获取登录态失败", FailureKind.OTHER)
        }
        // 服务端可能顺手换发新 token：每次都带回去，免得手里的那张悄悄过期
        val next = cookies + tokenCookies(session)
        val sessionKey = session.stringOrNull(KEY_SESSION)
            ?: return Session.Unreachable("天翼没有返回登录态", FailureKind.SERVER)
        return Session.Ok(next, sessionKey)
    }

    /** `refreshToken.do`：拿 refresh_token 换一对新的。 */
    private fun renew(refresh: String): JSONObject {
        val json = post(
            "$AUTH/api/oauth2/refreshToken.do",
            mapOf(
                "clientId" to APP_ID,
                "refreshToken" to refresh,
                "grantType" to "refresh_token",
                "format" to "json",
            ),
        )
        val access = json.stringOrNull(KEY_ACCESS)
        // 成功时只回 expiresIn / accessToken / refreshToken，不带 result；带了 result 就是出错了
        val result = json.opt("result")
        if (result == null || result == 0 || result == "0") {
            // 成功却没有新 token：这张 refresh_token 已经换不出东西了，等于凭据作废。
            // 当成「暂时问不到」会让账号一直空跑，用户还以为是天翼在抽风。
            if (access == null) throw Rejected("登录已过期")
            return json
        }
        if (json.optInt("result", -1) == RESULT_REFRESH_INVALID) throw Rejected("登录已过期")
        // 其他业务码（系统繁忙、参数错误、风控等）只是这一趟没续成，不能据此把账号标过期
        val message = json.stringOrNull("msg") ?: "续期失败（$result）"
        val kind = when {
            message.contains("频繁") || message.contains("限流") -> FailureKind.RATE_LIMIT
            message.contains("繁忙") || message.contains("稍后") -> FailureKind.SERVER
            else -> FailureKind.OTHER
        }
        throw Unreadable(message, kind)
    }

    /** 换会话：参数在地址里、请求体为空，和网页端一致。 */
    private fun sessionFor(param: Map<String, String>): JSONObject {
        val query = buildString {
            append("appId=").append(APP_ID)
            append("&clientType=TELEPC&version=6.2&channelId=web_cloud.189.cn&rand=").append(now())
            param.forEach { (key, value) -> append('&').append(key).append('=').append(encode(value)) }
        }
        val json = request {
            http.postForm("$API/getSessionForPC.action?$query", form = emptyMap(), headers = webHeaders())
        }
        val sessionKey = json.stringOrNull(KEY_SESSION)
        if (sessionKey == null) {
            val code = resCode(json)
            // 明确的凭据拒绝码才算掉登录；其他（系统繁忙等）按暂时问不到处理
            if (code != null && code in REJECT_CODES) {
                throw Rejected("天翼没有换到登录态（$code）")
            }
            throw Unreadable(
                "天翼没有换到登录态（${code ?: "无说明"}）",
                if (code == null) FailureKind.SERVER else FailureKind.OTHER,
            )
        }
        // 用 accessToken 换会话时响应里只有 sessionKey / sessionSecret / loginName，
        // 不带 accessToken、refreshToken（2026-12-21 真机日志），token 只在扫码回调换会话时下发。
        return json
    }

    /**
     * 签到。返回（这次是不是新签的, 接口自报的空间奖励 MB）。
     *
     * `isSign` 说的是**调之前**签没签过：false 表示这一下签上了。没有可对照的第二份账本，
     * 奖励只能读接口自报的数字。
     */
    private fun userSign(sessionKey: String): Pair<Boolean, Long> {
        // 旧路径 /mkt/userSign.action 会 302 到 /api/portal/mkt/userSign.action（2026-12-21 实测），
        // 盒签的传输层不跟随重定向，直接走新路径
        val json = request {
            http.get(
                "$WEB/api/portal/mkt/userSign.action?rand=${now()}&clientType=TELEANDROID&version=9.0.6" +
                    "&model=KB2000&sessionKey=${encode(sessionKey)}",
                headers = webHeaders(),
            )
        }
        val already = flag(json.opt("isSign"))
        if (already == null && !json.has("netdiskBonus")) {
            // 两个字段都没有就不是签到结果：别把一句「成功」或空对象当成签过了
            throw Unreadable("天翼返回了无法识别的签到结果", FailureKind.OTHER)
        }
        return (already != true) to json.optLong("netdiskBonus", 0L)
    }

    /** 个人云的总容量（MB）。响应里的字节数按 1024 换算。 */
    private fun capacityMb(sessionKey: String): Long? {
        val json = request {
            http.get(
                "$WEB/api/portal/getUserSizeInfo.action?sessionKey=${encode(sessionKey)}",
                headers = webHeaders(),
            )
        }
        val total = json.optJSONObject("cloudCapacityInfo")?.optLong("totalSize", 0L) ?: return null
        return (total / 1_048_576L).takeIf { it > 0L }
    }

    /* ------------------------------------------------------------------ 请求 */

    /** 登录域的表单接口。 */
    private fun post(
        url: String,
        form: Map<String, String>,
        headers: Map<String, String> = emptyMap(),
    ): JSONObject = request {
        http.postForm(url, form = form, headers = authHeaders() + headers)
    }

    /**
     * 发请求并解析 JSON，把失败归成三类。
     *
     * 天翼被拒时的形状（2026-12 用无效凭据实测）：换会话是 400 + `res_code` 一段英文说明，
     * 容量是 400 + `errorCode: InvalidSessionKey`，签到遇到无效会话直接 302 跳走。
     * 只有这些才是「凭据不被接受」；限流、5xx、回一整页 HTML 都只是这一趟没问成。
     */
    private fun request(block: () -> String): JSONObject {
        val text = try {
            block()
        } catch (e: HeyboxHttpException) {
            when {
                e.status in 300..399 -> throw Rejected("登录已失效")
                e.status == 401 || e.status == 403 -> throw Rejected("登录已失效")
                e.status == 429 -> throw Unreadable("请求太频繁，稍后自动重试", FailureKind.RATE_LIMIT)
                e.status >= 500 -> throw Unreadable("天翼服务异常（HTTP ${e.status}）", FailureKind.SERVER)
            }
            val json = runCatching { JSONObject(e.body) }.getOrNull()
                ?: throw Unreadable("天翼返回了无法解析的内容（HTTP ${e.status}）", FailureKind.SERVER)
            val code = json.stringOrNull("errorCode")
            val res = resCode(json)
            val message = json.stringOrNull("errorMsg")
                ?: json.stringOrNull("res_message")
                ?: "HTTP ${e.status}"
            when {
                code in REJECT_CODES || res in REJECT_CODES -> throw Rejected(message)
                code == null && res == null -> throw Unreadable(message, FailureKind.OTHER)
                res == RES_INVALID_ARGUMENT || code == RES_INVALID_ARGUMENT ->
                    throw Unreadable("请求参数缺失", FailureKind.OTHER)
                message.contains("频繁") || message.contains("限流") ->
                    throw Unreadable(message, FailureKind.RATE_LIMIT)
                message.contains("繁忙") || message.contains("稍后") ->
                    throw Unreadable(message, FailureKind.SERVER)
                else -> throw Unreadable(message, FailureKind.OTHER)
            }
        }
        return runCatching { JSONObject(text) }.getOrElse {
            // 风控或网关会回一整页 HTML：读不懂不等于掉登录
            throw Unreadable("天翼返回了无法解析的内容", FailureKind.SERVER)
        }
    }

    /**
     * 会话里能长期用的部分。
     *
     * `sessionKey` 不存：每天都会换一个新的，存下来只会让每次执行都白写一遍存储。
     */
    private fun tokenCookies(session: JSONObject): Map<String, String> = buildMap {
        session.stringOrNull(KEY_ACCESS)?.let { put(KEY_ACCESS, it) }
        session.stringOrNull(KEY_REFRESH)?.let { put(KEY_REFRESH, it) }
    }

    /**
     * 把会话变成一份登录结果。
     *
     * 账号 id 用账号名的哈希：账号名可能是手机号，不能明文落进账号列表；
     * 实在没给账号名时才拿 accessToken 凑一个，这种会话重登后会变成另一个账号。
     */
    private fun authOf(session: JSONObject): PlatformAuth {
        val cookies = tokenCookies(session)
        val access = cookies[KEY_ACCESS] ?: throw Rejected("天翼返回的登录凭据不完整")
        if (cookies[KEY_REFRESH].isNullOrBlank()) throw Rejected("天翼返回的登录凭据不完整")
        val loginName = session.stringOrNull("loginName")
        return PlatformAuth(
            cookies = cookies,
            accountId = accountHash(loginName ?: access),
            displayName = loginName?.let(::maskLoginName),
        )
    }

    private fun expired(refreshed: Map<String, String>?) = PlatformRunResult.failure(
        "登录已过期，请用天翼云盘 App 重新扫码",
        FailureKind.SESSION,
        sessionExpired = true,
    ).copy(refreshedCookies = refreshed)
}
