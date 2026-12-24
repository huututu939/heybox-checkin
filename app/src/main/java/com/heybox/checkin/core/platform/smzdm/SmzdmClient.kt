package com.heybox.checkin.core.platform.smzdm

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
import java.net.URLDecoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * 什么值得买（SMZDM）协议层。
 *
 * 网页登录后拿到 `sess`，签到走 App 原生接口：App 端签名是固定 MD5，
 * `sk` 是 `DES-ECB(userId + deviceId)` 的 Base64；`deviceId` 按账号确定性派生，
 * `device_rid` 对齐成它的 MD5。这样浏览器 Cookie 也能按 App 的口径发请求，
 * 不会撞上网页签到页的极验验证码（110202）。
 *
 * 参考 MIT 的 `hex-ci/smzdm_script`（2026-11 仍在更新）；
 * `xxy9468615/cat_checkin` 仅用于对照接口形状，未移植代码。
 */
internal class SmzdmClient(private val http: PlatformHttp) {

    companion object {
        const val API = "https://user-api.smzdm.com"
        const val WEB = "https://zhiyou.smzdm.com"

        /** 和脚本保持同一版 App 协议，服务端会按 `v` 校验签名口径。 */
        private const val APP_VERSION = "11.1.98"
        private const val APP_VERSION_REV = "1198"

        /** App 表单签名用的固定盐（第三方协议常量，不是用户凭据；不要写进日志或诊断包）。 */
        private const val SIGN_KEY = "apr1\$AwP!wRRT\$gJ/q.X24poeBInlUJC"

        /** `sk` 的 DES 密钥；只取前 8 字节，和脚本一致。同样是协议常量。 */
        private const val SK_KEY = "geZm53XAspb02exN"

        private const val APP_UA =
            "smzdm_android_V11.1.98 rv:1198 (Redmi Note 3;Android10.0;zh)smzdmapp"
        private const val WEB_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        /** 设备串用的字符集，和 App 的 62 字符集一致。 */
        private const val DEVICE_ALPHABET =
            "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"

        /** 盐值定下就不能改，改了等于所有账号换设备。 */
        private const val DEVICE_SALT = "smzdm_script_device_v1"

        private val ALREADY_WORDS = listOf("已签到", "今日已签", "已经签到", "请勿重复")

        /** 只认明确的登录失效文案；不能只匹配「登录」两个字，风控提示也可能带它。 */
        private val SESSION_WORDS = listOf(
            "请先登录", "请登录", "登录已过期", "登录已失效", "登录失效", "未登录", "重新登录",
        )

        /** 服务端时间缓存 5 分钟，和上游脚本的口径一致。 */
        private const val SERVER_TIME_TTL_MS = 5 * 60 * 1000L
        private const val SERVER_TIME_URL = "https://app-api.smzdm.com/get_server_time"

        private data class ServerClock(val serverMillis: Long, val localMillis: Long)

        /** Set-Cookie 的折行点：只在逗号后面紧跟「名字=」的地方切。 */
        private val COOKIE_SEPARATOR = Regex(",(?=\\s*[^\\s;,=]+\\s*=)")
    }

    /** 服务端时间只在本客户端实例内缓存，一次执行里所有请求共用一个时钟。 */
    @Volatile
    private var serverClock: ServerClock? = null

    /** 登录态解析结果：区分「凭据无效」与「暂时查不到」。 */
    private sealed interface ProfileResult {
        data class Success(val profile: Profile) : ProfileResult
        data object InvalidCredentials : ProfileResult
        data class Unavailable(val kind: FailureKind, val message: String) : ProfileResult
    }

    /** 登录态对应的账号信息。 */
    data class Profile(
        val userId: String,
        val name: String?,
        val cookies: Map<String, String>,
    )

    /**
     * 读账号信息。`sess` 是唯一必需的凭据；`smzdm_id` 可能在网页 Cookie 里，
     * 也可能要从 `/vip` 或网页用户信息接口补。
     *
     * 登录页只关心能不能拿到账号，所以这里仍返回 `Profile?`；签到路径用
     * [profileResult] 区分「凭据无效」和「网络暂时查不到」，避免把断网误判成掉登录。
     */
    fun profile(cookies: Map<String, String>): Profile? =
        (profileResult(cookies) as? ProfileResult.Success)?.profile

    /** 只读登录态探测：复用 [profileResult] 的三态，不把断网当成过期。 */
    internal fun probeSession(cookies: Map<String, String>): SessionProbeResult =
        when (val result = profileResult(cookies)) {
            is ProfileResult.Success -> SessionProbeResult.Ok(
                result.profile.cookies.takeIf { it != cookies },
            )
            ProfileResult.InvalidCredentials -> SessionProbeResult.Expired("什么值得买登录已过期")
            is ProfileResult.Unavailable -> SessionProbeResult.Unavailable(result.kind, result.message)
        }

    private fun profileResult(cookies: Map<String, String>): ProfileResult {
        if (cookies["sess"].isNullOrBlank()) return ProfileResult.InvalidCredentials
        var jar = cookies.filterValues { it.isNotBlank() }

        var vipError: Throwable? = null
        var vipMessage: String? = null
        var userId: String? = null
        var name: String? = null

        val vipAttempt = runCatching { vipInfo(jar) }
        val vip = vipAttempt.getOrNull()
        if (vip != null) {
            val code = vip.json?.opt("error_code")?.toString()
            if (code == "0") {
                jar = mergeCookies(jar, vip.fresh)
                val base = vip.json?.optJSONObject("data")?.optJSONObject("base")
                userId = validUserId(vip.json?.stringOrNull("smzdm_id"))
                    ?: validUserId(base?.stringOrNull("user_smzdm_id"))
                name = base?.stringOrNull("display_name")
            } else {
                vipMessage = vip.json?.stringOrNull("error_msg")
                if (isSessionMessage(vipMessage)) return ProfileResult.InvalidCredentials
            }
        } else {
            vipError = vipAttempt.exceptionOrNull()
        }

        // 有的网页登录 Cookie 只有 sess，昵称和 id 都要再问一次网页接口
        var webError: Throwable? = null
        if (userId.isNullOrBlank() || name.isNullOrBlank()) {
            val webAttempt = runCatching { webInfo(jar) }
            val data = webAttempt.getOrNull()?.optJSONObject("data")
            if (userId.isNullOrBlank()) {
                userId = validUserId(data?.stringOrNull("smzdm_id"))
            }
            if (name.isNullOrBlank()) {
                name = data?.stringOrNull("nickname")
            }
            if (webAttempt.isFailure) webError = webAttempt.exceptionOrNull()
        }

        if (userId.isNullOrBlank()) {
            // 两个接口都试过还是没 id：有异常按异常分类（断网/5xx/限流），
            // 都正常响应但没有 id 才是真的凭据无效。
            val failure = vipError ?: webError
            if (failure != null) {
                val kind = failureKind(failure)
                return if (kind == FailureKind.SESSION) {
                    ProfileResult.InvalidCredentials
                } else {
                    ProfileResult.Unavailable(kind, failure.message.orEmpty())
                }
            }
            if (!vipMessage.isNullOrBlank()) {
                return ProfileResult.Unavailable(FailureKind.OTHER, vipMessage)
            }
            return ProfileResult.InvalidCredentials
        }
        return ProfileResult.Success(Profile(userId, name, jar + ("smzdm_id" to userId)))
    }

    fun runDaily(
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit,
    ): PlatformRunResult {
        if (cookies["sess"].isNullOrBlank()) return sessionExpired()
        // Cookie 里通常已经有 smzdm_id；这时不必再查 /vip，少一次可能因网络抖动误判掉登录的请求
        val knownUserId = knownUserId(cookies)
        val profile = if (knownUserId == null) {
            when (val result = profileResult(cookies)) {
                is ProfileResult.Success -> result.profile
                ProfileResult.InvalidCredentials -> return sessionExpired()
                is ProfileResult.Unavailable -> return PlatformRunResult.failure(
                    "读取账号失败：${result.message.ifBlank { "请稍后重试" }}",
                    result.kind,
                )
            }
        } else {
            null
        }
        val userId = knownUserId ?: profile?.userId ?: return sessionExpired()
        val deviceId = deviceId(userId)
        val sk = makeSk(userId, deviceId)
        val baseCookies = profile?.cookies ?: cookies
        val jar = appCookies(baseCookies, userId)

        onStage("正在签到…")
        val resp = try {
            post(
                "/checkin",
                jar,
                mapOf(
                    "sk" to sk,
                    "captcha" to "",
                    "touchstone_event" to "",
                ),
            )
        } catch (e: RunTimeoutException) {
            // 进程被系统冻结后的超时：交给 CheckInService 记成「卡住」，不能吞成普通失败
            throw e
        } catch (e: HeyboxHttpException) {
            val body = e.body
            if (e.status == 401 || e.status == 403 || isSessionMessage(body)) {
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
            ?: return fail("什么值得买返回了无法解析的内容", resp, baseCookies)
        val code = json.opt("error_code")?.toString().orEmpty()
        val message = json.stringOrNull("error_msg").orEmpty()
        val already = ALREADY_WORDS.any { message.contains(it) }
        if (code != "0" && !already) {
            if (isSessionMessage(message)) return sessionExpired()
            return fail(message.ifBlank { "签到失败（code $code）" }, resp, baseCookies)
        }

        val data = json.optJSONObject("data") ?: JSONObject()
        val days = data.optLong("daily_num", 0L)
        val add = data.optLong("cpadd", data.optLong("add_point", 0L))
        // cpoints 是签到后的积分余额；用来和上一个签到日对账，别和 points_add 的当日增量混用
        val points = data.optLong("cpoints", -1L)
        val gold = data.optLong("cgold", data.optLong("gold", 0L))
        val silver = data.optLong("pre_re_silver", -1L)
        val cards = data.optLong("cards", -1L)

        val summary = when {
            already -> "什么值得买 今日已签到"
            else -> buildString {
                append("什么值得买 签到成功")
                val bits = buildList {
                    if (add > 0L) add("积分 +$add")
                    if (days > 0L) add("连签 $days 天")
                }
                if (bits.isNotEmpty()) append(" · ").append(bits.joinToString(" · "))
            }
        }
        val refreshed = buildMap {
            putAll(baseCookies)
            put("smzdm_id", userId)
            putAll(resp.fresh)
        }.takeIf { it.isNotEmpty() && it != cookies }
        return PlatformRunResult(
            success = true,
            summary = summary,
            tasks = mapOf("checkin" to "finish"),
            rewards = buildMap {
                put("signed", 1L)
                if (days > 0L) put("days", days)
                if (add > 0L) put("points_add", add)
                if (points >= 0L) put("points", points)
                if (data.has("cgold") || data.has("gold")) put("gold", gold)
                if (silver >= 0L) put("silver", silver)
                if (cards >= 0L) put("cards", cards)
            },
            balance = if (data.has("cgold") || data.has("gold")) gold else null,
            refreshedCookies = refreshed?.let { cookies + it },
        )
    }

    /* ------------------------------------------------------------------ 请求 */

    private data class ApiResponse(
        val json: JSONObject?,
        val fresh: Map<String, String>,
    )

    /** `/vip` 的用户资产和会员信息；登录态坏了会回非 0 的 error_code。 */
    private fun vipInfo(cookies: Map<String, String>): ApiResponse {
        val userId = validUserId(cookies["smzdm_id"]).orEmpty()
        return post("/vip", appCookies(cookies, userId), emptyMap())
    }

    /** 网页用户信息只作为 `/vip` 的兜底；Cookie 对就能回 JSONP。 */
    private fun webInfo(cookies: Map<String, String>): JSONObject? {
        val ts = System.currentTimeMillis()
        val text = http.get(
            "$WEB/user/info/jsonp_get_current?_=$ts",
            cookies = cookies,
            headers = mapOf(
                "User-Agent" to WEB_UA,
                "Referer" to "$WEB/user/",
                "Accept" to "*/*",
            ),
        )
        return parseJsonp(text)
    }

    /** App 接口统一带签名、`request_key` 与 App Cookie。 */
    private fun post(
        endpoint: String,
        cookies: Map<String, String>,
        extra: Map<String, String>,
    ): ApiResponse {
        val fields = linkedMapOf(
            "basic_v" to "0",
            "f" to "android",
            "time" to signTimeMillis().toString(),
            "v" to APP_VERSION,
            "weixin" to "1",
            "token" to cookies["sess"].orEmpty(),
        )
        fields.putAll(extra)
        fields["sign"] = sign(fields)
        val response = http.postFormWithHeaders(
            "$API$endpoint",
            form = fields,
            cookies = cookies,
            headers = mapOf(
                "User-Agent" to APP_UA,
                "Accept" to "*/*",
                "request_key" to requestKey(),
            ),
            keepEmptyCookieKeys = setOf("device_type"),
        )
        return ApiResponse(
            json = runCatching { JSONObject(response.body) }.getOrNull(),
            fresh = parseCookies(response.setCookies()),
        )
    }

    /**
     * App 的 sign：字段按字母序、去掉空值、值里去掉空格，拼上固定盐取 MD5 大写。
     */
    internal fun sign(fields: Map<String, String>, key: String = SIGN_KEY): String {
        val payload = fields.keys.sorted()
            .mapNotNull { field ->
                val value = fields[field].orEmpty().replace(" ", "")
                if (value.isEmpty()) null else "$field=$value"
            }
            .joinToString("&") + "&key=$key"
        return md5Hex(payload).uppercase(Locale.ROOT)
    }

    /**
     * 签名时间。
     *
     * 上游 App 用 HTTP `Date` 头拿服务器时间、缓存 5 分钟，并向下取整到秒再补三个 0；
     * 直接用本机毫秒会让时钟偏差超过 5 分钟的设备被服务端判签名过期。这里照做，
     * 取不到服务器时间就退回本机时间（同样按秒对齐）。
     */
    private fun signTimeMillis(): Long {
        val now = System.currentTimeMillis()
        val cached = serverClock
        if (cached != null && now >= cached.localMillis &&
            now - cached.localMillis <= SERVER_TIME_TTL_MS
        ) {
            return cached.serverMillis + (now - cached.localMillis)
        }
        val fetched = runCatching {
            val response = http.getWithHeaders(
                SERVER_TIME_URL,
                headers = mapOf("User-Agent" to APP_UA, "Accept" to "*/*"),
            )
            response.headers["date"]?.firstOrNull()?.let(::parseHttpDate)
        }.getOrNull()
        if (fetched != null) serverClock = ServerClock(fetched, now)
        return fetched ?: now
    }

    private fun parseHttpDate(value: String): Long? = runCatching {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(value)?.time
    }.getOrNull()

    /** 8 位随机数 + 秒级时间戳，和 App 的 request_key 形状一致。 */
    private fun requestKey(): String =
        "${(10_000_000..99_999_999).random()}${signTimeMillis() / 1000L}"

    /**
     * App 会在每次请求里重建一条 Cookie，缺的字段补上、过时的字段删掉。
     * 关键是把 `device_rid` 对齐到 `sk` 实际使用的设备段。
     */
    private fun appCookies(cookies: Map<String, String>, userId: String): Map<String, String> {
        val jar = linkedMapOf<String, String>()
        for ((name, value) in cookies) {
            if (value.isNotBlank()) {
                // 上游会把整条 Cookie 里的 iphone 归一成 android，设备指纹才能对齐 App
                jar[name] = value.replace("iphone", "android").replace("iPhone", "Android")
            }
        }
        jar["v"] = APP_VERSION
        jar["device_smzdm_version_code"] = APP_VERSION_REV
        jar["device_system_version"] = "10.0"
        jar["apk_partner_name"] = "smzdm_download"
        jar["partner_name"] = "smzdm_download"
        jar["device_smzdm"] = "android"
        jar["f"] = "android"
        jar["basic_v"] = "0"
        if ("device_type" !in jar) jar["device_type"] = ""
        jar.remove("smzdm_version")
        jar.remove("device_smzdm_version")
        jar.remove("device_name")
        if (userId.isNotBlank()) {
            jar["smzdm_id"] = userId
            jar["device_rid"] = md5Hex(deviceId(userId))
        }
        return jar
    }

    /* ------------------------------------------------------------------ 加密 */

    /** 32 位设备串：按账号确定性派生，跨运行固定。 */
    internal fun deviceId(userId: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$DEVICE_SALT:$userId".toByteArray(Charsets.UTF_8))
        return buildString(32) {
            for (index in 0 until 32) {
                append(DEVICE_ALPHABET[(digest[index].toInt() and 0xFF) % DEVICE_ALPHABET.length])
            }
        }
    }

    /** `sk` = Base64(DES-ECB-PKCS7(userId + deviceId))。 */
    internal fun makeSk(userId: String, deviceId: String): String {
        val key = SK_KEY.toByteArray(Charsets.UTF_8).copyOf(8)
        val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "DES"))
        return Base64.getEncoder().encodeToString(
            cipher.doFinal((userId + deviceId).toByteArray(Charsets.UTF_8)),
        )
    }

    private fun md5Hex(value: String): String =
        MessageDigest.getInstance("MD5")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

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

    /** 网页 Cookie 里的 `user` 有时是「数字|…」，可能还经过 URL 编码。 */
    private fun userIdFromUserCookie(cookies: Map<String, String>): String? {
        val raw = cookies["user"]?.takeIf { it.isNotBlank() } ?: return null
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        val explicit = Regex("""(?:^|[|;:\s])user[:=](\d{3,})""")
            .find(decoded)?.groupValues?.getOrNull(1)
        return validUserId(explicit)
            ?: Regex("""\d{3,}""").find(decoded)?.value?.let(::validUserId)
    }

    private fun knownUserId(cookies: Map<String, String>): String? =
        validUserId(cookies["smzdm_id"]) ?: userIdFromUserCookie(cookies)

    /** 账号 id 只接受纯数字；`0` 和 `"null"` 都是接口的无效态。 */
    private fun validUserId(value: String?): String? =
        value?.trim()?.takeIf { it.matches(Regex("""\d{3,}""")) && it != "0" }

    /** org.json 的 `optString` 会把 JSON null 变成字符串 "null"，这里统一挡掉。 */
    private fun JSONObject.stringOrNull(key: String): String? {
        val raw = opt(key)
        if (raw == null || raw == JSONObject.NULL) return null
        return raw.toString().trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }

    private fun isSessionMessage(message: String?): Boolean =
        !message.isNullOrBlank() && SESSION_WORDS.any { message.contains(it) }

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

    private fun parseJsonp(text: String): JSONObject? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { JSONObject(text.substring(start, end + 1)) }.getOrNull()
    }

    private fun fail(
        message: String,
        resp: ApiResponse,
        cookies: Map<String, String>,
    ): PlatformRunResult = PlatformRunResult.failure(message).copy(
        refreshedCookies = resp.fresh.takeIf { it.isNotEmpty() }?.let { cookies + it },
    )

    private fun sessionExpired(): PlatformRunResult = PlatformRunResult.failure(
        "登录已过期，请重新登录",
        FailureKind.SESSION,
        sessionExpired = true,
    )
}
