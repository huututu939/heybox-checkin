package com.heybox.checkin.core.platform.netease

import com.heybox.checkin.core.platform.PlatformAuth
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.core.platform.QrState
import com.heybox.checkin.data.FailureKind
import org.json.JSONObject
import java.net.URLEncoder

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

    /** 每日签到：网页端 +2 成长值；再单独领一次云贝。 */
    fun runDaily(cookies: Map<String, String>, onStage: (String) -> Unit): PlatformRunResult {
        onStage("正在签到…")
        // 网络异常不在这里吞掉：交给 Platforms 统一分类，才能走当晚补签预算
        val text = http.get(dailyTaskUrl(), cookies, HEADERS)
        val json = runCatching { JSONObject(text) }.getOrNull()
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
        val yunbei = signYunbei(cookies)

        val growthPart = if (growthAlready) "今天已签" else "成长值 +$point"
        val yunbeiPart = when {
            yunbei.failed != null -> "云贝签到失败"
            yunbei.amount > 0 -> "云贝 +${yunbei.amount}"
            else -> "云贝已领"
        }
        return PlatformRunResult(
            success = true,
            summary = "$growthPart · $yunbeiPart",
            tasks = mapOf(
                "sign" to "finish",
                "yunbei" to if (yunbei.failed != null) "failed" else "finish",
            ),
            rewards = buildMap {
                if (point > 0) put("point", point)
                if (yunbei.amount > 0) put("yunbei", yunbei.amount)
            },
        )
    }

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
     * Set-Cookie 一行一个；Android 有时会把多条合并成一行，按逗号再拆一层。
     * 只取第一个分号前的 name=value。
     */
    private fun parseCookies(lines: List<String>): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (line in lines) {
            for (part in line.split(',')) {
                val pair = part.substringBefore(';').trim()
                val name = pair.substringBefore('=').trim()
                val value = pair.substringAfter('=', "").trim()
                if (name.isNotEmpty() && value.isNotEmpty()) out[name] = value
            }
        }
        return out
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8")
}
