package com.heybox.checkin.core.platform.netease

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.platform.PlatformAuth
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.core.platform.QrState
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/** 网易云账号：userId 拿来当本机账号标识，昵称只用来显示。 */
internal data class NeteaseUser(val id: String, val nickname: String?)

/**
 * 网易云音乐协议层。
 *
 * 登录走扫码或官方网页手机号；扫码被风控拦（8821）时只能换手机号。
 *
 * 每日签到有两笔：
 * 1. 网页端 `GET /api/point/dailyTask?type=1` → +2 成长值（安卓端 type=0 已被停用）；
 * 2. 云贝中心 `POST /api/pointmall/user/sign` → 当天云贝（`data.yunbeiNum`）。
 * 两个入口互不影响，云贝失败也不让成长值的成功作废。
 */
internal class NeteaseClient(private val http: PlatformHttp) {

    companion object {
        const val QR_UNIKEY = "https://music.163.com/api/login/qrcode/unikey?type=1"
        const val QR_POLL = "https://music.163.com/api/login/qrcode/client/login"
        const val ACCOUNT = "https://music.163.com/api/nuser/account/get"
        const val DAILY_TASK = "https://music.163.com/api/point/dailyTask"

        /** 云贝中心签到：和成长值不是同一个入口，返回 data.sign + data.yunbeiNum。 */
        const val YUNBEI_SIGN = "https://music.163.com/api/pointmall/user/sign"

        /** 续期登录态：拿现有会话换一张新的 `MUSIC_U`。 */
        const val RENEW = "https://music.163.com/weapi/login/token/refresh"

        /** 黑胶成长值：先问是不是会员，再签乐签，最后回查状态确认。 */
        const val VIP_BASIC = "https://music.163.com/weapi/vipnewcenter/app/level/growhpoint/basic"
        const val VIP_SIGN = "https://music.163.com/weapi/vip-center-bff/task/sign"
        const val VIP_SIGN_STATE =
            "https://music.163.com/weapi/vipnewcenter/app/minidesk/music/sign/pc"

        /** 黑胶乐签每天给的成长值。 */
        private const val VIP_SIGN_POINTS = 3L

        /** 二维码内容是网页登录页，接口也按浏览器身份返回。 */
        private const val UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        private val HEADERS = mapOf(
            "User-Agent" to UA,
            "Referer" to "https://music.163.com/",
            "Accept" to "application/json, text/plain, */*",
        )

        /** 扫码后的轮询状态码。 */
        private const val QR_EXPIRED = 800
        private const val QR_WAITING = 801
        private const val QR_SCANNED = 802
        private const val QR_SUCCESS = 803

        /** 账号或环境被判成安全风险、或需要行为验证：纯接口过不去。 */
        private val QR_RISK = setOf(702, 8810, 8820, 8821, 8830, 8860, 10001, 10002, 10003, 10004)
    }

    /** 生成二维码：返回二维码内容与轮询用的 key。 */
    fun generateQr(): Pair<String, String> {
        val text = http.postForm(QR_UNIKEY, emptyMap(), headers = HEADERS)
        val json = runCatching { JSONObject(text) }.getOrNull()
            ?: throw IllegalStateException("二维码接口返回异常")
        val key = json.optString("unikey")
        if (key.isBlank()) throw IllegalStateException("二维码接口返回不完整")
        return "https://music.163.com/login?codekey=$key" to key
    }

    /**
     * 轮询扫码状态。
     *
     * 成功时凭据在响应的 Set-Cookie 里，没有像 B 站那样塞进 body 的链接。
     */
    fun pollQr(key: String): QrState {
        val response = http.getWithHeaders(
            "$QR_POLL?key=${encode(key)}&type=1",
            headers = HEADERS,
        )
        val json = runCatching { JSONObject(response.body) }.getOrNull()
            ?: return QrState.Failed("二维码响应不是 JSON")
        return when (json.optInt("code")) {
            QR_WAITING -> QrState.Waiting
            QR_SCANNED -> QrState.Scanned
            QR_EXPIRED -> QrState.Expired
            QR_SUCCESS -> {
                val cookies = parseCookies(response.setCookies())
                if (cookies["MUSIC_U"].isNullOrBlank()) {
                    QrState.Failed("登录成功但没拿到凭据")
                } else {
                    // 刚授权完立刻查账号，偶发网络抖动就多试两次，别让用户白扫
                    var user: NeteaseUser? = null
                    repeat(3) { attempt ->
                        user = account(cookies)
                        if (user == null && attempt < 2) {
                            runCatching { Thread.sleep(800L) }
                        }
                    }
                    if (user == null) {
                        QrState.Failed("登录成功但读取账号失败，请再扫一次")
                    } else {
                        QrState.Success(
                            PlatformAuth(
                                cookies = cookies,
                                accountId = user!!.id,
                                displayName = user!!.nickname,
                            ),
                        )
                    }
                }
            }
            // 8821：号或环境被网易云判成安全风险（已扫到、已确认，但拒绝发凭据）。
            // 702/8810 等是官方客户端要求的二次验证。换二维码没用，只能换登录方式。
            in QR_RISK -> QrState.Blocked(
                json.optString("message").takeIf { it.isNotBlank() }
                    ?.let { "网易云拦截了扫码登录：$it" }
                    ?: "网易云拦截了这次扫码登录，请改用手机号登录",
            )
            else -> QrState.Waiting
        }
    }

    /** 用 Cookie 查账号；未登录时接口返回 `account: null`。 */
    fun account(cookies: Map<String, String>): NeteaseUser? {
        val text = runCatching {
            http.postForm(accountUrl(cookies), emptyMap(), cookies, HEADERS)
        }.getOrNull() ?: return null
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val account = json.optJSONObject("account") ?: return null
        val id = account.opt("id")?.toString()?.takeIf { it.isNotBlank() && it != "0" } ?: return null
        val nickname = json.optJSONObject("profile")
            ?.optString("nickname")
            ?.takeIf { it.isNotBlank() }
        return NeteaseUser(id, nickname)
    }

    /**
     * 每日签到：网页端 +2 成长值；再单独领一次云贝。
     *
     * 登录态会掉：网易云的 `MUSIC_U` 是会话 cookie，服务端会轮换它，
     * 而普通的接口响应里就带着新的那份。这里每次请求都把回来的新 cookie 收下，
     * 过期了再用长期凭据换一张新的。
     */
    fun runDaily(
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit,
    ): PlatformRunResult {
        val first = runOnce(cookies, options, onStage)
        // 只有「凭据失效」才值得续期：网络不通、限流、没角色这些续了也没用
        if (!first.sessionExpired || !options.autoRenew) return first

        onStage("正在续期网易云登录态…")
        var renewedExpiry: Long? = null
        val renewed = when (val r = renew(cookies)) {
            is Renew.Ok -> {
                renewedExpiry = r.expiresAt
                r.cookies
            }
            is Renew.Rejected -> return first
            is Renew.Unreachable -> return PlatformRunResult.failure(
                "续期网易云登录态失败：${r.message}",
                r.kind,
            )
        }
        val second = runOnce(renewed, options, onStage)
        // 成功也带、失败也带：下次至少不会拿同一张过期凭据再卡一次
        // （Map 的 plus 右边赢：重跑时拿到的新值优先于续期拿到的那张）
        return second.copy(
            refreshedCookies = renewed + (second.refreshedCookies ?: emptyMap()),
            expiresAt = second.expiresAt ?: renewedExpiry,
        )
    }

    /** 一次日常执行。 */
    private fun runOnce(
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit,
    ): PlatformRunResult {
        onStage("正在签到…")
        // 网络异常不在这里吞掉：交给 Platforms 统一分类，才能走当晚补签预算
        val response = http.getWithHeaders(dailyTaskUrl(), cookies, HEADERS)
        // 服务端会在这类接口上轮换 MUSIC_U：收下来，不然一直用旧值、次日必 301
        val fresh = mergeCookies(cookies, parseCookies(response.setCookies()))
        val json = runCatching { JSONObject(response.body) }.getOrNull()
            ?: return PlatformRunResult.failure("网易云返回异常，稍后再试")
        val code = json.optInt("code")
        val growthOk = code == 200 && json.has("point")
        val growthAlready = code == -2
        if (!growthOk && !growthAlready) {
            return when {
                code == 301 -> PlatformRunResult.failure(
                    "登录已过期，请重新登录",
                    FailureKind.SESSION,
                    sessionExpired = true,
                )
                // 服务端关掉某个入口时也给 200，只拿 msg 说「功能暂不支持」；
                // 必须看到 point 才算真的签上了，否则就是假成功
                code == 200 -> {
                    val note = json.optString("msg").ifBlank { "没有返回成长值" }
                    PlatformRunResult.failure("签到失败：$note")
                }
                else -> PlatformRunResult.failure("签到失败（code $code）")
            }
        }
        val point = json.optLong("point", 0L)

        onStage("正在领云贝…")
        val yunbei = signYunbei(fresh)

        // 黑胶乐签：另一套成长值体系，只有开了开关且确实是会员才做
        val vip = if (options.vipSign) signVipDaily(fresh) else VipResult()

        val growthPart = if (growthAlready) "今天已签" else "成长值 +$point"
        val yunbeiPart = when {
            yunbei.failed != null -> "云贝签到失败"
            yunbei.amount > 0 -> "云贝 +${yunbei.amount}"
            else -> "云贝已领"
        }
        val vipPart = when {
            vip.amount > 0 -> "黑胶 +${vip.amount}"
            vip.failed != null -> "黑胶签到失败"
            else -> ""
        }
        return PlatformRunResult(
            success = true,
            summary = listOf(growthPart, yunbeiPart, vipPart).filter { it.isNotEmpty() }
                .joinToString(" · "),
            tasks = buildMap {
                put("sign", "finish")
                put("yunbei", if (yunbei.failed != null) "failed" else "finish")
                put("vip", vip.taskState)
            },
            rewards = buildMap {
                if (point > 0) put("point", point)
                if (yunbei.amount > 0) put("yunbei", yunbei.amount)
                if (vip.amount > 0) put("vip_points", vip.amount)
            },
            // 服务端换了新的会话凭据就带回去：下次不用再拿旧值
            refreshedCookies = fresh.takeIf { it != cookies },
            // 会话什么时候到期：提前几天提醒用户重新登录
            expiresAt = parseExpiry(response.setCookies()),
        )
    }

    /**
     * 续期登录态。
     *
     * 网易云把 `MUSIC_U` 当会话 cookie，服务端会轮换它：
     * 普通接口的响应头里就带着新的那份，我们不收下就会一直用旧值，次日必然 301。
     * 真的要过期时，用这个接口换一张新的。
     */
    private fun renew(cookies: Map<String, String>): Renew {
        val csrf = cookies["__csrf"].orEmpty()
        if (csrf.isBlank()) return Renew.Rejected
        return try {
            val response = http.postFormWithHeaders(
                "$RENEW?csrf_token=${encode(csrf)}",
                WeApi.encrypt("""{"csrf_token":"${escape(csrf)}"}"""),
                cookies,
                HEADERS,
            )
            val fresh = mergeCookies(cookies, parseCookies(response.setCookies()))
            // 值没变就等于没换到：服务端这次没轮换
            if (fresh["MUSIC_U"] == cookies["MUSIC_U"]) {
                Renew.Rejected
            } else {
                Renew.Ok(fresh, parseExpiry(response.setCookies()))
            }
        } catch (e: IOException) {
            // 网络不通不是账号死了：这一趟按网络失败重试，别把账号标成过期
            Renew.Unreachable("网络异常", FailureKind.NETWORK)
        } catch (e: HeyboxHttpException) {
            if (e.status in 500..599 || e.status == 429) {
                Renew.Unreachable("HTTP ${e.status}", FailureKind.RATE_LIMIT)
            } else {
                Renew.Rejected
            }
        } catch (e: Exception) {
            Renew.Unreachable(e.message ?: "请求失败", FailureKind.SERVER)
        }
    }

    /** 续期结果的三态：换到了 / 换不了 / 暂时问不到。 */
    private sealed interface Renew {
        data class Ok(val cookies: Map<String, String>, val expiresAt: Long? = null) : Renew

        /** 服务端明确换不了：只能重新登录。 */
        data object Rejected : Renew

        /** 暂时问不到（网络或服务端故障），过一会儿还能再试。 */
        data class Unreachable(val message: String, val kind: FailureKind) : Renew
    }

    /**
     * 黑胶乐签：VIP 的每日签到，单独一套成长值体系。
     *
     * 只做这一项：听歌、红心、分享那些要伪造行为，风控代价大，
     * 而每月成长值上限也就 300。
     */
    private fun signVipDaily(cookies: Map<String, String>): VipResult {
        val csrf = cookies["__csrf"].orEmpty()
        if (csrf.isBlank()) return VipResult(failed = "缺少 csrf")

        // 不是会员就跳过：连签都不用签
        val basic = weapiPost(VIP_BASIC, """{"csrf_token":"${escape(csrf)}"}""", cookies)
            ?: return VipResult(failed = "接口异常")
        val data = basic.optJSONObject("data")
        val isVip = (data?.optInt("vipType", 0) ?: 0) > 0 && (data?.optInt("latestVipStatus", 0) ?: 0) == 1
        if (!isVip) return VipResult(taskState = "waiting")

        // 今天是不是已经签过了：签过的不要再领
        val before = vipSignedToday(cookies, csrf)
        if (before == true) return VipResult(taskState = "finish")

        weapiPost(VIP_SIGN, """{"csrf_token":"${escape(csrf)}"}""", cookies)
            ?: return VipResult(failed = "签到失败")

        // 单看 code=200 不算数（匿名也返 200），得回查状态
        val after = vipSignedToday(cookies, csrf)
        return if (after == true) {
            VipResult(amount = VIP_SIGN_POINTS, taskState = "finish")
        } else {
            VipResult(failed = "签到未确认", taskState = "executed")
        }
    }

    /** 今天是否已经签过；查不到返回 null。 */
    private fun vipSignedToday(cookies: Map<String, String>, csrf: String): Boolean? {
        val detail = weapiPost(
            VIP_SIGN_STATE,
            """{"type":1,"csrf_token":"${escape(csrf)}"}""",
            cookies,
        ) ?: return null
        val list = detail.optJSONObject("data")?.optJSONArray("signInfoList") ?: return null
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            if (item.optBoolean("today") && item.optBoolean("sign")) return true
        }
        return false
    }

    /** 走 weapi 加密发一个请求；返回解析好的 JSON，失败返回 null。 */
    private fun weapiPost(
        url: String,
        payload: String,
        cookies: Map<String, String>,
    ): JSONObject? = runCatching {
        val text = http.postForm(url, WeApi.encrypt(payload), cookies, HEADERS)
        JSONObject(text)
    }.getOrNull()

    /** 黑胶乐签的结果。 */
    private data class VipResult(
        val amount: Long = 0L,
        val failed: String? = null,
        val taskState: String = "waiting",
    )

    /**
     * 云贝中心签到。
     *
     * 成长值已经签上了，云贝失败只记一笔、不让整天变成失败——
     * 云贝接口是另一套服务，挂了不该影响主签到。
     */
    private fun signYunbei(cookies: Map<String, String>): YunbeiResult {
        val text = runCatching {
            http.postForm(YUNBEI_SIGN, emptyMap(), cookies, HEADERS)
        }.getOrElse { return YunbeiResult(failed = "网络异常") }
        val json = runCatching { JSONObject(text) }.getOrNull()
            ?: return YunbeiResult(failed = "返回异常")
        val code = json.optInt("code")
        if (code != 200 && code != -2) {
            return YunbeiResult(
                failed = json.optString("message").ifBlank { "code $code" },
            )
        }
        val data = json.optJSONObject("data")
        // sign=false 或 -2 都表示今天已经领过
        val signed = data?.optBoolean("sign") == true
        return YunbeiResult(
            amount = if (signed) data?.optLong("yunbeiNum", 0L) ?: 0L else 0L,
        )
    }

    /** 云贝签到结果：拿到多少，或者为什么没拿到。 */
    private data class YunbeiResult(
        val amount: Long = 0L,
        val failed: String? = null,
    )

    private fun accountUrl(cookies: Map<String, String>): String =
        "$ACCOUNT?csrf_token=${encode(cookies["__csrf"].orEmpty())}"

    /** 网页端签到；type=0 的安卓入口已经停用。 */
    private fun dailyTaskUrl(): String = "$DAILY_TASK?type=1"

    /**
     * Set-Cookie 一行一条，Android 有时把多条合并成一行。
     *
     * 折行规则见 [COOKIE_SEPARATOR]——`Expires` 里也有逗号，不能按逗号硬切。
     */
    private fun parseCookies(lines: List<String>): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (line in lines) {
            for (part in line.split(COOKIE_SEPARATOR)) {
                val pair = part.substringBefore(';').trim()
                val name = pair.substringBefore('=').trim()
                val value = pair.substringAfter('=', "").trim()
                if (name.isNotEmpty() && value.isNotEmpty()) out[name] = value
            }
        }
        return out
    }

    /**
     * 会话 cookie 的到期时间（毫秒时间戳）。
     *
     * 网易云给的 `MUSIC_U` 带 `Max-Age` 或 `Expires`——平时没人看这个头，
     * 掉了登录才发现就晚了。记下来就能在到期前提醒用户重新登录。
     *
     * 只有会话类的 cookie 才算数：设备号、统计那些的过期时间跟登录态无关。
     */
    private fun parseExpiry(lines: List<String>): Long? {
        val now = System.currentTimeMillis()
        for (line in lines) {
            for (part in line.split(COOKIE_SEPARATOR)) {
                val pieces = part.split(';').map { it.trim() }
                val name = pieces.firstOrNull()?.substringBefore('=')?.trim().orEmpty()
                if (name !in SESSION_COOKIE_KEYS) continue
                for (attr in pieces.drop(1)) {
                    val key = attr.substringBefore('=').trim().lowercase()
                    val value = attr.substringAfter('=', "").trim()
                    when (key) {
                        "max-age" -> value.toLongOrNull()?.let { return now + it * 1000L }
                        "expires" -> parseExpiresDate(value)?.let { return it }
                    }
                }
            }
        }
        return null
    }

    /** `Expires` 的几种常见写法。 */
    private fun parseExpiresDate(value: String): Long? {
        if (value.isBlank()) return null
        for (pattern in EXPIRES_FORMATS) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).parse(value)
            }.getOrNull()
            if (parsed != null) return parsed.time
        }
        return null
    }

    /**
     * 把服务端回传的新 cookie 合并进来。
     *
     * 网易云会轮换 `MUSIC_U`：普通接口的响应头里就带着新的那份，
     * 不收下就会一直用旧值，次日必然 301。
     *
     * 只认这几个键（其余是设备/统计类的，收了也没用）；
     * **新值优先**——`PlatformStore.saveCookies` 是整体覆盖，不能让旧的盖掉新的。
     */
    private fun mergeCookies(
        current: Map<String, String>,
        fresh: Map<String, String>,
    ): Map<String, String> {
        val usable = fresh.filterKeys { it in SESSION_COOKIE_KEYS }
        if (usable.isEmpty()) return current
        // Map 的 plus 是「右边赢」，所以新的要放在后面
        return (current + usable).filterValues { it.isNotBlank() }
    }

    /** 会话相关的 cookie：只有这几个值得跟着更新。 */
    private val SESSION_COOKIE_KEYS = setOf("MUSIC_U", "__csrf", "MUSIC_A_T", "MUSIC_R_T")

    /**
     * Set-Cookie 里的折行点。
     *
     * 不能直接按逗号切：`Expires=Wed, 21 Oct 2015 …` 里也有逗号，切碎了 cookie 就废了。
     * 所以只在「逗号后面紧跟着一个 `名字=`」的地方折行。
     */
    private val COOKIE_SEPARATOR = Regex(",(?=\\s*[^\\s;,=]+\\s*=)")

    /** `Expires` 的几种常见写法。 */
    private val EXPIRES_FORMATS = listOf(
        "EEE, dd MMM yyyy HH:mm:ss zzz",
        "EEE, dd-MMM-yyyy HH:mm:ss zzz",
        "EEE MMM dd HH:mm:ss yyyy",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
    )

    /** JSON 字符串里的转义：只处理引号和反斜杠。 */
    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8")
}
