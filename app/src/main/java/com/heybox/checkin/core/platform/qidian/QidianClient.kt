package com.heybox.checkin.core.platform.qidian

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
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 起点读书（qidian）协议层。
 *
 * 起点没有可用的网页签到入口，签到只在 App 的福利中心里；接口是
 * `h5.if.qidian.com/argus/api/v2/checkin/checkin` 这一组，请求必须带 `SDKSign` 请求头，
 * Cookie 里要有 `QDInfo`、`ywkey`、`ywguid`。
 *
 * 这四项都是从起点 App 抓一次包得到的：QDInfo / SDKSign 是 3DES-CBC 加密的
 * `|` 分段字符串，每次请求只需要在本地刷新「时间戳 + Hash(URL)」重新加密，
 * 不需要重复抓包；`ywkey` 会过期，过期后要重新抓。
 *
 * 只做每日签到与签到详情，不碰宝箱、广告、游戏中心等福利任务。
 * 2026-12-27 按公开实现整理协议，**尚未用真实账号验证**；首次真机执行时
 * 以日志里的 `Result` / `Message` 为准，未验证前不要宣称已支持。
 */
internal class QidianClient(private val http: PlatformHttp) {

    companion object {
        private const val API = "https://h5.if.qidian.com/argus/api"

        /** QDInfo 的 DES-EDE3-CBC 密钥与 IV（固定协议常量）。 */
        private const val QDINFO_PASS = "0821CAAD409B84020821CAAD"
        private const val QDINFO_IV = "00000000"

        /** SDKSign 的 DES-EDE3-CBC 密钥与 IV（固定协议常量）。 */
        private const val SDKSIGN_PASS = "8YV#U2Butm,VutR2B_W[*}6t"
        private const val SDKSIGN_IV = "01234567"

        /** 签名证书串的 MD5，SDKSign 第 9 段固定放它。 */
        private const val SIGNATURES_HASH = "f189adc92b816b3e9da29ea304d4a7e4"

        /** QDInfo 解密后的分段下标（0 起）。 */
        private const val QDINFO_APP_VERSION = 1
        private const val QDINFO_ANDROID = 5
        private const val QDINFO_DEVICE = 7
        private const val QDINFO_VERSION_CODE = 8
        private const val QDINFO_SOURCE = 9
        private const val QDINFO_TIMESTAMP = 12

        /** SDKSign 解密后的分段下标（0 起）。 */
        private const val SDKSIGN_TIMESTAMP = 1
        private const val SDKSIGN_HASH_URL = 7

        private val SESSION_WORDS = listOf(
            "未登录", "请先登录", "登录已过期", "登录过期", "登录失效", "重新登录", "token失效",
        )
    }

    /** 从粘贴的凭据里解析出的签名上下文。 */
    data class LoginInfo(
        val qdInfo: String,
        val sdkSign: String,
        val ywkey: String,
        val ywguid: String,
    )

    /** 登录态对应的账号信息。 */
    data class Profile(
        val uid: String,
        val name: String?,
    )

    /**
     * 校验并解析四项凭据。
     *
     * 先把 QDInfo / SDKSign 各解密一次：粘贴少了、粘错了、复制时截断了都会在这里
     * 直接判无效，不会等到签到请求才报「签名错误」。
     */
    fun loginInfo(cookies: Map<String, String>): LoginInfo? {
        val qdInfo = cookies["QDInfo"]?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val sdkSign = cookies["SDKSign"]?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val ywkey = cookies["ywkey"]?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val ywguid = cookies["ywguid"]?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val info = LoginInfo(qdInfo, sdkSign, ywkey, ywguid)
        return info.takeIf { runCatching { SignContext(it) }.isSuccess }
    }

    /** 读取账号信息：主页面拿昵称，getlogininfo 拿稳定的账号 id。 */
    fun profile(cookies: Map<String, String>): Profile? {
        val info = loginInfo(cookies) ?: return null
        val main = runCatching { fetchMainPage(info) }.getOrNull()
        val login = runCatching { fetchLoginInfo(info) }.getOrNull()
        val uid = sequenceOf(login?.userId, main?.guid)
            .firstOrNull { !it.isNullOrBlank() && it != "0" }
            ?: return null
        return Profile(uid, main?.nickname ?: login?.nickname)
    }

    /** 只读探测：拉一次福利中心主页面，签名有效且登录态在时 Result == 0。 */
    fun probeSession(cookies: Map<String, String>): SessionProbeResult {
        val info = loginInfo(cookies) ?: return SessionProbeResult.Expired("起点凭据不完整")
        return try {
            val page = fetchMainPage(info)
            when {
                page.result == 0 -> SessionProbeResult.Ok()
                page.sessionMessage -> SessionProbeResult.Expired("起点登录已过期")
                else -> SessionProbeResult.Unavailable(
                    FailureKind.OTHER,
                    page.message.ifBlank { "读取福利中心失败（Result ${page.result ?: "?"}）" },
                )
            }
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: Exception) {
            when (e) {
                is HeyboxHttpException -> when {
                    e.status == 401 || e.status == 403 -> SessionProbeResult.Expired("起点登录已过期")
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

    /**
     * 每日签到 + 签到详情。
     *
     * 先读一次 `checkin/detail`：今日已签就跳过签到请求；没签再 POST `checkin/checkin`，
     * 最后再读一次详情，把连签、本周进度和点币余额写进结果。
     */
    fun runDaily(
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit,
    ): PlatformRunResult {
        val info = loginInfo(cookies) ?: return sessionExpired()

        onStage("正在读取签到状态…")
        val before = try {
            checkinDetail(info)
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: HeyboxHttpException) {
            return httpFailure(e, "读取签到状态失败")
        } catch (e: IOException) {
            return PlatformRunResult.failure("读取签到状态失败：${e.message}", FailureKind.NETWORK)
        } catch (e: Exception) {
            return PlatformRunResult.failure(e.message ?: "读取签到状态失败")
        }
        if (before.sessionMessage) return sessionExpired()
        if (before.result != 0) {
            return PlatformRunResult.failure(
                before.message.ifBlank { "读取签到状态失败（Result ${before.result ?: "?"}）" },
                FailureKind.OTHER,
            )
        }

        val already = (before.todayStatus ?: 0) != 0
        var sign: CheckinResponse? = null
        if (!already) {
            onStage("正在签到…")
            sign = try {
                checkIn(info)
            } catch (e: RunTimeoutException) {
                throw e
            } catch (e: HeyboxHttpException) {
                return httpFailure(e, "签到失败")
            } catch (e: IOException) {
                return PlatformRunResult.failure("签到失败：${e.message}", FailureKind.NETWORK)
            } catch (e: Exception) {
                return PlatformRunResult.failure(e.message ?: "签到失败")
            }
            if (sign.sessionMessage) return sessionExpired()
            if (sign.risk) {
                return PlatformRunResult.failure(
                    "起点读书 签到被风控拦截：需要在起点 App 里手动过一次验证码",
                    FailureKind.CAPTCHA,
                )
            }
            if (sign.result != 0) {
                return PlatformRunResult.failure(
                    sign.message.ifBlank { "签到失败（Result ${sign.result ?: "?"}）" },
                    FailureKind.OTHER,
                )
            }
        }

        onStage("正在读取签到详情…")
        var after: CheckinDetail? = null
        var detailNetworkIncomplete = false
        try {
            after = checkinDetail(info)
            if (after.sessionMessage) return sessionExpired()
            if (after.result != 0) detailNetworkIncomplete = true
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: IOException) {
            // 签到已经成功；详情只是补充信息，别把整次记成失败
            detailNetworkIncomplete = true
        } catch (e: Exception) {
            detailNetworkIncomplete = true
        }

        val days = sign?.days
        val week = after?.weekSigned ?: before.weekSigned
        val balance = after?.balance ?: before.balance
        val fragments = after?.chapterFragmentBalance ?: before.chapterFragmentBalance
        val rewardText = sign?.rewardNames?.take(2)?.joinToString(" · ")

        val summary = buildString {
            append("起点读书 ")
            append(if (already) "今日已签到" else "签到成功")
            days?.takeIf { it > 0 }?.let { append(" · 连签 ").append(it).append(" 天") }
            if (!already && !rewardText.isNullOrBlank()) append(" · ").append(rewardText)
            week?.let { append(" · 本周 ").append(it).append("/7 天") }
            if (detailNetworkIncomplete) append("（签到详情暂未读到）")
        }

        return PlatformRunResult(
            success = true,
            summary = summary,
            tasks = mapOf("checkin" to "finish"),
            rewards = buildMap {
                put("signed", 1L)
                days?.let { put("days", it) }
                week?.let { put("week", it.toLong()) }
                fragments?.let { put("fragments", it) }
            },
            balance = balance,
            networkIncomplete = detailNetworkIncomplete,
        )
    }

    /* ------------------------------------------------------------------ 请求 */

    private data class MainPage(
        val result: Int?,
        val message: String,
        val sessionMessage: Boolean,
        val guid: String?,
        val nickname: String?,
    )

    private data class LoginInfoPage(
        val userId: String?,
        val nickname: String?,
    )

    private data class CheckinDetail(
        val result: Int?,
        val message: String,
        val sessionMessage: Boolean,
        val todayStatus: Int?,
        val weekSigned: Int?,
        val balance: Long?,
        val chapterFragmentBalance: Long?,
    )

    private data class CheckinResponse(
        val result: Int?,
        val message: String,
        val sessionMessage: Boolean,
        val days: Long?,
        val rewardNames: List<String>,
        val risk: Boolean,
    )

    private fun fetchMainPage(info: LoginInfo): MainPage {
        val json = JSONObject(signedGet(info, "$API/v2/video/adv/mainPage"))
        val data = json.optJSONObject("Data") ?: json.optJSONObject("data")
        return MainPage(
            result = json.resultOrNull(),
            message = json.messageOrNull(),
            sessionMessage = isSessionMessage(json),
            guid = data?.stringOrNull("Guid") ?: data?.stringOrNull("guid"),
            nickname = data?.stringOrNull("NickName") ?: data?.stringOrNull("nickName"),
        )
    }

    private fun fetchLoginInfo(info: LoginInfo): LoginInfoPage? {
        val json = JSONObject(signedGet(info, "$API/v1/user/getlogininfo"))
        if (json.resultOrNull() != 0) return null
        val data = json.optJSONObject("Data") ?: json.optJSONObject("data") ?: return null
        return LoginInfoPage(
            userId = data.stringOrNull("UserId") ?: data.stringOrNull("userId"),
            nickname = data.stringOrNull("NickName") ?: data.stringOrNull("nickName"),
        )
    }

    private fun checkinDetail(info: LoginInfo): CheckinDetail {
        val json = JSONObject(signedGet(info, "$API/v2/checkin/detail"))
        val data = json.optJSONObject("Data") ?: json.optJSONObject("data")
        val week = data?.optJSONArray("CheckInInfoOfCurrentWeek") ?: data?.optJSONArray("checkInInfoOfCurrentWeek")
        return CheckinDetail(
            result = json.resultOrNull(),
            message = json.messageOrNull(),
            sessionMessage = isSessionMessage(json),
            todayStatus = data?.intOrNull("TodayCheckInStatus") ?: data?.intOrNull("todayCheckInStatus"),
            weekSigned = week?.signedCount(),
            balance = data?.longOrNull("Balance") ?: data?.longOrNull("balance"),
            chapterFragmentBalance = data?.longOrNull("ChapterFragmentBalance")
                ?: data?.longOrNull("chapterFragmentBalance"),
        )
    }

    private fun checkIn(info: LoginInfo): CheckinResponse {
        val json = JSONObject(signedPost(info, "$API/v2/checkin/checkin"))
        val data = json.optJSONObject("Data") ?: json.optJSONObject("data")
        val risk = data?.optJSONObject("RiskConf") ?: data?.optJSONObject("riskConf")
        val riskTriggered = risk != null && (
            (risk.intOrNull("BanId") ?: 0) != 0 ||
                (risk.intOrNull("CaptchaType") ?: 0) != 0 ||
                !risk.stringOrNull("Gt").isNullOrBlank()
            )
        val rewards = mutableListOf<String>()
        data?.optJSONArray("Rewards")?.forEachObject { item ->
            item.stringOrNull("RewardName")?.let { rewards += it }
                ?: item.stringOrNull("RewardSimpleName")?.let { rewards += it }
        }
        return CheckinResponse(
            result = json.resultOrNull(),
            message = json.messageOrNull(),
            sessionMessage = isSessionMessage(json),
            days = data?.longOrNull("NoBrokenTime") ?: data?.longOrNull("noBrokenTime"),
            rewardNames = rewards,
            risk = riskTriggered,
        )
    }

    private fun signedGet(info: LoginInfo, url: String): String {
        val context = SignContext(info)
        val (qdInfo, sdkSign) = context.sign(url)
        return http.get(url, headers = headers(info, context.userAgent(), qdInfo, sdkSign))
    }

    private fun signedPost(info: LoginInfo, url: String): String {
        val context = SignContext(info)
        val (qdInfo, sdkSign) = context.sign(url)
        return http.postText(url, "", headers = headers(info, context.userAgent(), qdInfo, sdkSign))
    }

    private fun headers(
        info: LoginInfo,
        userAgent: String,
        qdInfo: String,
        sdkSign: String,
    ): Map<String, String> = mapOf(
        "SDKSign" to sdkSign,
        "User-Agent" to userAgent,
        "Accept" to "application/json, text/plain, */*",
        "Accept-Language" to "zh-CN,zh;q=0.9",
        "Cookie" to "ywkey=${info.ywkey};ywguid=${info.ywguid};QDInfo=$qdInfo",
    )

    private fun isSessionMessage(json: JSONObject): Boolean {
        val message = json.messageOrNull()
        return SESSION_WORDS.any { message.contains(it) }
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
        "起点读书登录已过期，请重新粘贴四项凭据",
        FailureKind.SESSION,
        sessionExpired = true,
    )

    /* ------------------------------------------------------------------ 签名 */

    /**
     * 一次签名的上下文。
     *
     * QDInfo / SDKSign 解密出来都是 `|` 分段。每次请求只改两处：
     * - 两段里的「时间戳」都换成当前毫秒；
     * - SDKSign 的「Hash(URL)」换成请求 query 的 MD5。
     * 然后按 3DES-CBC 重新加密：QDInfo 直接 Base64，SDKSign 每 60 个字符插一个空格。
     */
    private inner class SignContext(info: LoginInfo) {
        private val qdInfo: MutableList<String>
        private val sdkSign: MutableList<String>

        init {
            qdInfo = decrypt(info.qdInfo, QDINFO_PASS, QDINFO_IV).split('|').toMutableList()
            sdkSign = info.sdkSign.replace(" ", "")
                .let { decrypt(it, SDKSIGN_PASS, SDKSIGN_IV) }
                .split('|')
                .toMutableList()
            require(qdInfo.size > QDINFO_TIMESTAMP) { "QDInfo 分段不足" }
            require(sdkSign.size > SDKSIGN_HASH_URL) { "SDKSign 分段不足" }
        }

        fun sign(url: String): Pair<String, String> {
            val timestamp = System.currentTimeMillis().toString()
            qdInfo[QDINFO_TIMESTAMP] = timestamp
            sdkSign[SDKSIGN_TIMESTAMP] = timestamp
            sdkSign[SDKSIGN_HASH_URL] = md5(normParams(url))
            val qd = encrypt(qdInfo.joinToString("|"), QDINFO_PASS, QDINFO_IV)
            val sdk = encrypt(sdkSign.joinToString("|"), SDKSIGN_PASS, SDKSIGN_IV)
                .chunked(60)
                .joinToString(" ")
            return qd to sdk
        }

        fun userAgent(): String {
            val version = qdInfo.getOrNull(QDINFO_APP_VERSION)?.takeIf { it.isNotBlank() } ?: "7.9.486"
            val android = qdInfo.getOrNull(QDINFO_ANDROID)?.takeIf { it.isNotBlank() } ?: "13"
            val device = qdInfo.getOrNull(QDINFO_DEVICE)?.takeIf { it.isNotBlank() } ?: "2106118C"
            val code = qdInfo.getOrNull(QDINFO_VERSION_CODE)?.takeIf { it.isNotBlank() } ?: "1656"
            val source = qdInfo.getOrNull(QDINFO_SOURCE)?.takeIf { it.isNotBlank() } ?: "1002140"
            return "Mozilla/5.0 (Linux; Android $android; $device Build/UKQ1.231207.002; wv) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/129.0.6668.100 " +
                "Mobile Safari/537.36 QDJSSDK/1.0  QDNightStyle_1  " +
                "QDReaderAndroid/$version/$code/$source/Xiaomi/QDShowNativeLoading"
        }
    }

    private fun encrypt(plain: String, key: String, iv: String): String {
        val cipher = Cipher.getInstance("DESede/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key.toByteArray(Charsets.UTF_8), "DESede"),
            IvParameterSpec(iv.toByteArray(Charsets.UTF_8)),
        )
        return Base64.getEncoder().encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    private fun decrypt(encoded: String, key: String, iv: String): String {
        val cipher = Cipher.getInstance("DESede/CBC/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key.toByteArray(Charsets.UTF_8), "DESede"),
            IvParameterSpec(iv.toByteArray(Charsets.UTF_8)),
        )
        val cleaned = encoded.filterNot { it.isWhitespace() }
        return String(cipher.doFinal(Base64.getDecoder().decode(cleaned)), Charsets.UTF_8)
    }

    /** 与 qdapi 的 normParams 一致：只取 query，key 小写、value 再编码，排序后拼回去。 */
    private fun normParams(url: String): String {
        val index = url.indexOf('?')
        if (index < 0) return ""
        val query = url.substring(index + 1)
        if (query.isEmpty()) return ""
        return query.split('&').map { part ->
            val pos = part.indexOf('=')
            if (pos < 0) {
                part.lowercase() + "="
            } else {
                val key = part.substring(0, pos).lowercase()
                val value = runCatching {
                    URLEncoder.encode(part.substring(pos + 1), "UTF-8")
                }.getOrDefault(part.substring(pos + 1))
                "$key=$value"
            }
        }.sorted().joinToString("&")
    }

    private fun md5(value: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /* ------------------------------------------------------------------ 解析 */

    private fun JSONObject.resultOrNull(): Int? {
        val raw = opt("Result") ?: opt("result") ?: return null
        if (raw == JSONObject.NULL) return null
        return when (raw) {
            is Number -> raw.toInt()
            is String -> raw.trim().toIntOrNull()
            else -> null
        }
    }

    private fun JSONObject.messageOrNull(): String {
        val raw = opt("Message") ?: opt("message") ?: return ""
        if (raw == JSONObject.NULL) return ""
        return raw.toString().trim()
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

    private fun JSONArray.forEachObject(action: (JSONObject) -> Unit) {
        for (index in 0 until length()) {
            optJSONObject(index)?.let(action)
        }
    }

    /** 本周签到数组里 CheckInStatus 非 0 的天数。 */
    private fun JSONArray.signedCount(): Int {
        var count = 0
        for (index in 0 until length()) {
            val item = optJSONObject(index) ?: continue
            if ((item.intOrNull("CheckInStatus") ?: item.intOrNull("checkInStatus") ?: 0) != 0) count++
        }
        return count
    }
}
