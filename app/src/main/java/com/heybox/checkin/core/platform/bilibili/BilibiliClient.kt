package com.heybox.checkin.core.platform.bilibili

import com.heybox.checkin.core.platform.PlatformAuth
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.core.HttpStatusException
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.QrState
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * B 站协议层。
 *
 * 登录走扫码：`passport.bilibili.com` 生成二维码、轮询取 Cookie，
 * 拿到 SESSDATA / bili_jct / DedeUserID 就够跑日常任务了。
 *
 * 任务默认保守：观看、漫画签到、大会员权益开；分享关。
 * 分享会发动态，由用户自己开。
 *
 * 不做投币：B 站对网页端投币一律要求人机验证（code -401 +
 * verify_captcha_level2），不是请求格式能解决的，也不该去对抗。
 */
/** 一次观看任务的目标视频：心跳上报要 aid + cid + bvid + 时长。 */
internal data class WatchTarget(
    val aid: Long,
    val cid: Long,
    val bvid: String,
    val duration: Long,
)

internal class BilibiliClient(
    private val http: PlatformHttp,
    private val device: BilibiliDeviceInfo = BilibiliDeviceInfo(),
) {

    companion object {
        const val QR_GENERATE = "https://passport.bilibili.com/x/passport-login/web/qrcode/generate"
        const val QR_POLL = "https://passport.bilibili.com/x/passport-login/web/qrcode/poll"
        const val NAV = "https://api.bilibili.com/x/web-interface/nav"
        const val EXP_LOG = "https://api.bilibili.com/x/member/web/exp/log?jsonp=jsonp"
        const val SHARE_ADD = "https://api.bilibili.com/x/web-interface/share/add"
        const val HISTORY_REPORT = "https://api.bilibili.com/x/v2/history/report"
        const val HEARTBEAT = "https://api.bilibili.com/x/click-interface/web/heartbeat"
        const val MANGA_CLOCK_IN = "https://manga.bilibili.com/twirp/activity.v1.Activity/ClockIn"
        const val VIP_RECEIVE = "https://api.bilibili.com/x/vip/privilege/receive"

        /** 设备指纹：直接下发 buvid3（b_3）与 buvid4（b_4）。 */
        const val FINGER_SPI = "https://api.bilibili.com/x/frontend/finger/spi"

        /** 设备档案上报：给 buvid3 在 B 站服务端建一份档案，扫码登录的 buvid 没这份档案。 */
        const val GAIA_REPORT = "https://api.bilibili.com/x/internal/gaia-gateway/ExClimbWuzhi"

        /** 分享被 -403 之后暂停多少天再自动试。 */
        const val SHARE_BLOCK_DAYS = 7

        /** 71000：这次分享是重复的，按今天已经分享过处理。 */
        private const val CODE_ALREADY_SHARED = 71000

        /** 只存在 Cookie 表里的本地记账键，发请求前要剔掉。 */
        private const val KEY_GAIA_FOR = "bili_gaia_for"

        /** 分享已被风控拦过，自动执行先跳过。 */
        private const val SHARE_PAUSED_NOTE = "分享暂停中（B站风控），过几天再试"

        /** 刚刚被拦：说明白发生了什么，别让用户反复点。 */
        private const val SHARE_BLOCKED_NOTE =
            "B站把分享拦了（提示账号异常），已暂停 7 天，过几天再试；别反复重试"

        /** Web 端票据：3 天有效，能明显降低写操作的风控概率。 */
        const val TICKET_GENERATE =
            "https://api.bilibili.com/bapis/bilibili.api.ticket.v1.Ticket/GenWebTicket"
        private const val TICKET_HMAC_KEY = "XgwSnGZ1p"

        /** 票据离过期不足一小时就重新要一张。 */
        private const val TICKET_RENEW_SECONDS = 3_600L

        /** 每日经验任务领取。 */
        const val TASK_FINISH = "https://api.bilibili.com/x/v2/task/later"
        const val STAT = "https://api.bilibili.com/x/web-interface/stat"

        /**
         * 兜底 UA：只有拿不到登录页的 UA 时才用（兜底是移动 UA，不是桌面 Chrome）。
         *
         * 正常情况下所有请求都用**登录页 WebView 的那个 UA**：登录时的身份（Cookie、buvid）
         * 都跟着这个 UA 认，换成桌面 Chrome 会被 B 站判成「冒用身份」，
         * 要么回 WAF 挑战页，要么回 `code -401 非法访问` + 要求人机验证。
         */
        private const val UA_FALLBACK =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

        /** 轮询间隔与二维码有效期。 */
        const val POLL_INTERVAL_MS = 2_000L
        const val QR_TTL_MS = 180_000L
    }

    /** 登录页 WebView 的 UA；没有时用兜底的移动 UA。**绝不能**用桌面 UA 冒充网页端。 */
    private val ua: String
        get() = http.defaultUserAgent ?: UA_FALLBACK

    /** 扫码登录：返回二维码内容与 key。 */
    fun generateQr(): Pair<String, String> {
        val body = JSONObject(http.get(QR_GENERATE, headers = mapOf("User-Agent" to ua)))
        val data = body.optJSONObject("data") ?: throw IllegalStateException("二维码接口没有返回 data")
        val url = data.optString("url")
        val key = data.optString("qrcode_key")
        if (url.isEmpty() || key.isEmpty()) throw IllegalStateException("二维码接口返回不完整")
        return url to key
    }

    /**
     * 轮询扫码状态。
     *
     * 成功时 Cookie 从响应的 Set-Cookie 里取；`bili_jct` 是 CSRF token，
     * 分享这些写操作都要带它。
     */
    fun pollQr(key: String): QrState {
        val conn = (URL("$QR_POLL?qrcode_key=$key").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", ua)
            setRequestProperty("Referer", "https://passport.bilibili.com/login")
        }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        if (code !in 200..299) return QrState.Failed("二维码接口返回 $code")
        val cookies = parseSetCookies(conn.headerFields)
        conn.disconnect()
        val json = runCatching { JSONObject(text) }.getOrNull()
            ?: return QrState.Failed("二维码响应不是 JSON")
        // 外层 code 表示请求本身是否成功，扫码进度在 data.code 里
        val data = json.optJSONObject("data")
        return when (data?.optInt("code")) {
            0 -> {
                // 优先用 Set-Cookie；某些网络下拿不到时，从 data.url 的 query 里补
                val merged = cookies + cookiesFromUrl(data.optString("url"))
                val auth = authFromCookies(merged)
                if (auth == null) QrState.Failed("登录成功但没拿到 Cookie")
                else QrState.Success(auth)
            }
            86101 -> QrState.Waiting
            86090 -> QrState.Scanned
            86038 -> QrState.Expired
            else -> QrState.Failed(data?.optString("message").orEmpty().ifEmpty { "扫码失败" })
        }
    }
    /** 登录成功时 data.url 的 query 里也带着同一批 Cookie，可用来补 Set-Cookie。 */
    private fun cookiesFromUrl(url: String): Map<String, String> {
        if (url.isBlank()) return emptyMap()
        val query = url.substringAfter('?', "")
        if (query.isEmpty()) return emptyMap()
        return query.split("&").mapNotNull { part ->
            val name = part.substringBefore('=').trim()
            val value = part.substringAfter('=', "").trim()
            if (name.isEmpty() || value.isEmpty()) null
            else name to java.net.URLDecoder.decode(value, "UTF-8")
        }.toMap()
    }

    /** 从 Cookie 里取出账号 id；昵称要再请求一次，失败不阻塞登录。 */
    fun authFromCookies(cookies: Map<String, String>): PlatformAuth? {
        val mid = cookies["DedeUserID"] ?: return null
        if (cookies["SESSDATA"].isNullOrBlank()) return null
        val name = runCatching { nav(cookies).uname }.getOrNull()
            ?.takeIf { it.isNotBlank() }
        return PlatformAuth(
            cookies = cookies.filterValues { it.isNotBlank() },
            accountId = mid,
            displayName = name,
        )
    }

    /** 当前账号状态：昵称、UID、硬币、等级。 */
    data class Nav(
        val uname: String,
        val mid: Long,
        val money: Long,
        val level: Long,
        val isLogin: Boolean,
        /** 大会员是否有效。没会员就别去领权益——B 站会回 `6034010 会员状态异常`，白打一次。 */
        val isVip: Boolean,
    )

    fun nav(cookies: Map<String, String>): Nav {
        val json = JSONObject(http.get(NAV, cookies, mapOf("User-Agent" to ua)))
        val data = json.optJSONObject("data")
        return Nav(
            uname = data?.optString("uname").orEmpty(),
            mid = data?.optLong("mid") ?: 0L,
            money = data?.optLong("money") ?: 0L,
            level = data?.optJSONObject("level_info")?.optInt("current_level")?.toLong() ?: 0L,
            isLogin = data?.optBoolean("isLogin") == true,
            isVip = data?.optJSONObject("vip")?.optInt("status") == 1,
        )
    }

    /** 只读登录态探测：nav 是 B 站自己的当前账号接口。 */
    internal fun probeSession(cookies: Map<String, String>): SessionProbeResult =
        if (nav(cookies).isLogin) {
            SessionProbeResult.Ok()
        } else {
            SessionProbeResult.Expired("B站返回未登录")
        }

    /**
     * 今天已经拿到的东西。
     *
     * B 站的经验流水（`exp/log`）是账号自己的账本：每一条都写着
     * 「什么时候、因为什么、加了多少经验」。所以它能回答「今天哪几件事已经做过了」——
     * 同一件事当天做第二次，B 站要么回「不能重复签到」，要么直接风控拦掉。
     */
    data class TodayProgress(
        /** 今天一共拿到多少经验。 */
        val exp: Long,
        /** 观看视频奖励今天有没有到账。 */
        val watched: Boolean,
        /** 分享视频奖励今天有没有到账。 */
        val shared: Boolean,
    )

    /**
     * 今天的经验流水；读不到就返回 null（**读不到不等于没做过**，这时一律照常做）。
     */
    fun todayProgress(
        cookies: Map<String, String>,
        now: Long = System.currentTimeMillis(),
    ): TodayProgress? = runCatching {
        val text = http.get(EXP_LOG, cookies, mapOf("User-Agent" to ua))
        val json = JSONObject(text)
        if (json.optInt("code") != 0) return null
        val today = todayStamp(now)
        val list = json.optJSONObject("data")?.optJSONArray("list") ?: return null
        var exp = 0L
        var watched = false
        var shared = false
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            if (!item.optString("time").startsWith(today)) continue
            exp += item.optInt("delta")
            when {
                item.optString("reason").contains("观看") -> watched = true
                item.optString("reason").contains("分享") -> shared = true
            }
        }
        TodayProgress(exp = exp, watched = watched, shared = shared)
    }.getOrNull()

    /** 今天已经拿到的经验。 */
    fun todayExp(cookies: Map<String, String>, now: Long = System.currentTimeMillis()): Long =
        todayProgress(cookies, now)?.exp ?: 0L

    /**
     * 补齐浏览器指纹 Cookie。
     *
     * 扫码登录只拿得到 passport 下发的那几样（SESSDATA / bili_jct / DedeUserID …），
     * 没有设备指纹。B 站认设备靠这几样：
     *
     * - `buvid3` / `buvid4`：设备 ID，`x/frontend/finger/spi` 直接下发，
     *   比自己拼一个靠谱得多；
     * - `buvid_fp`：浏览器指纹摘要，B 站前端就是把 `buvid3` 的值填进来；
     * - `_uuid`：浏览器 UUID，前端自己生成（大写 UUID + 时间戳 + `infoc`）；
     * - `b_nut`：首次访问时间戳。
     *
     * 缺了它们，写接口（分享）会被 B 站的风控当成机器人：
     * 真机日志里见过 `-401 非法访问` + `verify_captcha_level2`，
     * 判定上下文里 `buvid` 是有的，但 `buvid4` / `_uuid` / `buvid_fp` 全缺。
     *
     * 只补缺的，已有的不动；补不到时宁可留空也不塞假值——
     * 空 Cookie 只是没有，假值是「对不上」，更容易被判异常。
     */
    fun ensureBrowserCookies(
        cookies: Map<String, String>,
        forceNew: Boolean = false,
    ): Map<String, String> {
        val missing = BROWSER_COOKIE_KEYS - cookies.keys
        if (!forceNew && missing.isEmpty()) return cookies
        var out = cookies
        val oldBuvid3 = out["buvid3"]
        if (forceNew || "buvid3" in missing || "buvid4" in missing) {
            val data = runCatching {
                JSONObject(http.get(FINGER_SPI, emptyMap(), mapOf("User-Agent" to ua)))
                    .optJSONObject("data")
            }.getOrNull()
            val b3 = data?.optString("b_3").orEmpty()
            val b4 = data?.optString("b_4").orEmpty()
            // buvid4 缺失 = 重新登录后的「裸」Cookie（登录 WebView 只给了 buvid3）。
            // 这台设备可能已经被风控盯上：真机日志里 decision_ctx.buvid 从头到尾
            // 都是登录时那个旧值。
            // 所以连同 buvid3 一起换成 finger/spi 下发的一对新设备 ID，重新开始。
            // 已经补过（buvid4 在）就不动，避免设备指纹频繁变化；forceNew 时强制换。
            val fresh = forceNew || "buvid4" in missing
            if ((fresh || "buvid3" in missing) && b3.isNotEmpty()) out = out + ("buvid3" to b3)
            if (fresh && b4.isNotEmpty()) out = out + ("buvid4" to b4)
        }
        // 下面几样本来就是浏览器本地生成的，不用请求
        if (forceNew || "b_nut" in missing) {
            out = out + ("b_nut" to (System.currentTimeMillis() / 1000).toString())
        }
        if (forceNew || "_uuid" in missing) out = out + ("_uuid" to newBrowserUuid())
        if (forceNew || "buvid_fp" in missing || out["buvid3"] != oldBuvid3) {
            // 前端生成指纹失败时会退回 buvid3，社区实现也这么做。
            // buvid3 换了也要跟着换，旧指纹配新设备 ID 比留空更容易被判异常。
            out["buvid3"]?.let { out = out + ("buvid_fp" to it) }
        }
        return out.filterValues { it.isNotBlank() }
    }

    /**
     * 生成 Web 端票据 `bili_ticket`。
     *
     * 它不是登录态，而是「我是一个正常网页」的证明：B 站用
     * HMAC-SHA256(key=`XgwSnGZ1p`, msg=`ts`+时间戳) 校验，3 天有效。
     * 有它不保证一定不被风控，但没有它，写操作被拦的概率明显更高。
     */
    fun ensureBiliTicket(cookies: Map<String, String>): Map<String, String> {
        val now = System.currentTimeMillis() / 1000
        val expires = cookies["bili_ticket_expires"]?.toLongOrNull() ?: 0L
        if (!cookies["bili_ticket"].isNullOrBlank() && expires > now + TICKET_RENEW_SECONDS) {
            return cookies
        }
        val ts = now
        val sign = hmacSha256(TICKET_HMAC_KEY, "ts$ts")
        // csrf 必须和 Cookie 里的 bili_jct 一致：留空会回 -111（csrf 校验失败）
        val csrf = cookies["bili_jct"].orEmpty()
        val url = "$TICKET_GENERATE?key_id=ec02&hexsign=$sign&context%5Bts%5D=$ts" +
            "&csrf=" + java.net.URLEncoder.encode(csrf, "UTF-8")
        val json = runCatching {
            JSONObject(
                http.postForm(
                    url,
                    emptyMap(),
                    cookies,
                    mapOf("User-Agent" to ua, "Referer" to "https://www.bilibili.com/"),
                ),
            )
        }.getOrNull() ?: return cookies
        val data = json.optJSONObject("data") ?: return cookies
        val ticket = data.optString("ticket").orEmpty()
        if (ticket.isEmpty()) return cookies
        val ttl = data.optLong("ttl").takeIf { it > 0 } ?: 259_200L
        return cookies + mapOf(
            "bili_ticket" to ticket,
            "bili_ticket_expires" to (ts + ttl).toString(),
        )
    }

    /** 浏览器 `_uuid` 的形状：大写 UUID + 秒级时间戳 + `infoc`。 */
    private fun newBrowserUuid(): String =
        java.util.UUID.randomUUID().toString().uppercase() +
            (System.currentTimeMillis() / 1000) + "infoc"

    private fun hmacSha256(key: String, message: String): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(message.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    /** 浏览器指纹类的 Cookie：这几个决定了 B 站怎么认这台设备。 */
    private val BROWSER_COOKIE_KEYS = setOf("buvid3", "buvid4", "buvid_fp", "b_nut", "_uuid")

    /**
     * 跑一次日常。
     *
     * @param watchTarget 要观看的视频；为空时用推荐接口取一个。
     * @param skipShare 上次分享被风控拦过、还在暂停期：这次不发分享请求。
     */
    fun runDaily(
        rawCookies: Map<String, String>,
        options: PlatformOptions,
        watchTarget: WatchTarget? = null,
        onStage: (String) -> Unit = {},
        skipShare: Boolean = false,
    ): com.heybox.checkin.core.platform.PlatformRunResult {
        // 缺设备指纹（buvid）先补上：没有它，写接口会被 B 站风控当成机器人
        // 再要一张 Web 票据：写操作被拦的概率会低不少
        // KEY_GAIA_FOR 只是本地记账，不参与任何 B 站请求。
        val localBookkeeping = rawCookies.filterKeys { it == KEY_GAIA_FOR }
        var storedCookies = ensureBiliTicket(
            ensureBrowserCookies(rawCookies.filterKeys { it != KEY_GAIA_FOR }),
        ) + localBookkeeping
        val cookies = storedCookies.filterKeys { it != KEY_GAIA_FOR }
        val nav = nav(cookies)
        if (!nav.isLogin) {
            return com.heybox.checkin.core.platform.PlatformRunResult.failure(
                "登录已过期，请重新登录",
                FailureKind.SESSION,
                sessionExpired = true,
            )
        }
        val csrf = cookies["bili_jct"].orEmpty()
        if (csrf.isEmpty()) {
            return com.heybox.checkin.core.platform.PlatformRunResult.failure(
                "缺少 bili_jct，请重新扫码登录",
                FailureKind.SESSION,
                sessionExpired = true,
            )
        }
        val tasks = linkedMapOf<String, String>()
        val rewards = linkedMapOf<String, Long>()
        val notes = mutableListOf<String>()
        // 断网漏项：某个任务被断网打断，整次仍算成功，调用方会隔一会儿补跑一次。
        // 风控（403）、接口报错都不算——重试也没用，只会打成高频。
        var networkFailed = false
        var shareBlocked = false
        fun markNetwork(e: Throwable?) {
            if (e is IOException) networkFailed = true
        }

        /**
         * 今天已经做过的事，不再做第二遍。
         *
         * B 站的经验流水就是账号的账本：今天哪几件事做过了，它写得很清楚。
         * 同一件事当天做第二次，轻则回「不能重复签到」，重则被风控拦掉——
         * 分享就是这么被拦的（真机日志：同一账号一小时里被拦了四次）。
         *
         * 读不到流水时（progress 为 null）一律照常做：读不到不等于没做过，
         * 但也不能因为读不到就把该做的事都跳过。
         */
        val progress = todayProgress(cookies)

        // 每个任务单独兜底：某个任务被风控拦（B 站会直接回 403 HTML）时，
        // 不能让整次执行中断——后面还有任务，经验也还没核对。
        if (options.watch) {
            if (progress?.watched == true) {
                // 今天已经看过了，别再刷一遍心跳
                tasks["watch"] = "finish"
            } else {
                onStage("正在观看视频…")
                watchTarget?.let { target ->
                    val res = runCatching { reportWatch(cookies, csrf, target, nav.mid) }
                    val ok = res.getOrDefault(false)
                    tasks["watch"] = if (ok) "finish" else "executed"
                    if (!ok) {
                        markNetwork(res.exceptionOrNull())
                        val reason = res.exceptionOrNull()?.let { "：${describeFailure(it)}" } ?: ""
                        notes += "观看未结算$reason"
                    }
                }
            }
        } else {
            tasks["watch"] = "waiting"
        }

        if (options.manga) {
            onStage("正在漫画签到…")
            val res = runCatching { mangaClockIn(cookies, nav.mid) }
            val manga = res.getOrElse { MangaResult.FAILED }
            tasks["manga"] = when (manga) {
                MangaResult.DONE -> "finish"
                MangaResult.ALREADY -> "finish"
                MangaResult.FAILED -> "executed"
            }
            res.exceptionOrNull()?.let {
                markNetwork(it)
                notes += "漫画签到失败：${describeFailure(it)}"
            }
        } else {
            tasks["manga"] = "waiting"
        }

        if (options.vip) {
            if (!nav.isVip) {
                // 不是大会员：权益领不到，别白打一次请求（B 站会回 6034010）
                tasks["vip"] = "waiting"
                notes += "大会员权益未生效"
            } else {
                onStage("正在领取大会员权益…")
                val res = runCatching { vipPrivilege(cookies, csrf) }
                tasks["vip"] = if (res.getOrDefault(false)) "finish" else "executed"
                res.exceptionOrNull()?.let {
                    markNetwork(it)
                    notes += "大会员权益失败：${describeFailure(it)}"
                }
            }
        } else {
            tasks["vip"] = "waiting"
        }

        if (options.share) {
            when {
                // 今天已经分享过了：再分享一次 B 站会回「账号异常,操作失败」
                progress?.shared == true -> tasks["share"] = "finish"
                skipShare -> {
                    tasks["share"] = "blocked"
                    notes += SHARE_PAUSED_NOTE
                }
                watchTarget == null -> Unit
                else -> {
                    onStage("正在分享视频…")
                    // 扫码登录拿到的 buvid3 没有服务端设备档案：先补一次，
                    // 否则 B 站会拿「没有档案的设备」来调分享接口，直接 -403。
                    val buvid3 = cookies["buvid3"].orEmpty()
                    if (buvid3.isNotBlank() && localBookkeeping[KEY_GAIA_FOR] != buvid3) {
                        if (ensureDeviceProfile(cookies)) {
                            storedCookies = storedCookies + (KEY_GAIA_FOR to buvid3)
                        }
                    }
                    val res = runCatching { shareVideo(cookies, csrf, watchTarget) }
                    val outcome = res.getOrElse {
                        ShareOutcome(ok = false, message = describeFailure(it))
                    }
                    tasks["share"] = if (outcome.ok) "finish" else "executed"
                    when {
                        outcome.ok -> Unit
                        outcome.blocked -> {
                            // 「账号异常」有两种含义：账号真被风控，或今天已经分享过。
                            // 用 B 站自己的经验流水再判一次，能区分就不误伤。
                            val after = todayProgress(cookies)
                            if (after?.shared == true) {
                                tasks["share"] = "finish"
                            } else {
                                tasks["share"] = "blocked"
                                shareBlocked = true
                                notes += SHARE_BLOCKED_NOTE
                            }
                        }
                        else -> {
                            markNetwork(res.exceptionOrNull())
                            notes += "分享失败" + (outcome.message?.let { "：$it" } ?: "")
                        }
                    }
                }
            }
        } else {
            tasks["share"] = "waiting"
        }

        if (watchTarget == null && (options.watch || options.share)) {
            notes += "没取到视频，观看 / 分享已跳过"
        }

        onStage("正在核对今日经验…")
        // 观看经验是服务端异步结算的：任务做完立刻读常常还是 0，等一会儿再读
        val expTaskRan = tasks["watch"] == "finish" || tasks["share"] == "finish"
        val exp = todayExp(cookies).let { first ->
            if (first > 0 || !expTaskRan) {
                first
            } else {
                onStage("正在等待经验结算…")
                pollTodayExp(cookies, 30_000L)
            }
        }
        rewards["exp"] = exp
        // 任务都确认 finish、等完结算今日经验仍是 0：B 站自己的经验流水里没有这笔。
        // 这是 B 站独有的对账能力——其它平台只能读到签到接口自报的数字，
        // 没有第二份账本可以对照，所以不假装能判。
        // 只在「任务确实跑过」时判定：观看/分享全关掉的用户本来就该是 0。
        val signUnpaid = expTaskRan && exp <= 0L
        val summary = buildString {
            append("经验 +$exp")
            if (signUnpaid) append(" · 经验未入账")
            if (notes.isNotEmpty()) append("\n${notes.joinToString("；")}")
        }
        return com.heybox.checkin.core.platform.PlatformRunResult(
            success = true,
            summary = summary,
            tasks = tasks,
            rewards = rewards,
            signUnpaid = signUnpaid,
            // 有的任务被断网打断：整次算成功，但要补跑一次把漏的任务补上
            networkIncomplete = networkFailed,
            // 分享被风控拦了：调用方要记住，接下来几天自动执行先跳过
            shareBlocked = shareBlocked,
            // B 币余额：记录页照着小黑盒的 H 币那样画一条余额走势
            balance = nav.money.takeIf { it > 0 },
            // 补到的浏览器指纹与设备档案标记存回去，下次就不用再补
            refreshedCookies = if (storedCookies != rawCookies) storedCookies else null,
        )
    }

    /**
     * 观看视频。
     *
     * 只有播放心跳才会计入「观看视频奖励」；单纯的历史进度上报不算经验。
     * 先报一次开始，再报一次几秒的进度，和网页播放器的上报方式一致。
     */
    private fun reportWatch(cookies: Map<String, String>, csrf: String, target: WatchTarget, mid: Long): Boolean {
        val startTs = System.currentTimeMillis() / 1000
        heartbeat(cookies, csrf, target, mid, played = 0, startTs = startTs)
        val max = minOf(target.duration.takeIf { it > 0 } ?: 15L, 15L).toInt().coerceAtLeast(1)
        val played = java.util.Random().nextInt(max) + 1
        val ok = heartbeat(cookies, csrf, target, mid, played = played, startTs = startTs)
        // 顺手记一次观看历史；失败不影响观看结果
        runCatching {
            http.postForm(
                HISTORY_REPORT,
                mapOf(
                    "aid" to target.aid.toString(),
                    "cid" to target.cid.toString(),
                    "progres" to "300",
                    "csrf" to csrf,
                ),
                cookies,
                mapOf("User-Agent" to ua),
            )
        }
        return ok
    }

    private fun heartbeat(
        cookies: Map<String, String>,
        csrf: String,
        target: WatchTarget,
        mid: Long,
        played: Int,
        startTs: Long,
    ): Boolean {
        val text = http.postForm(
            "$HEARTBEAT?aid=${target.aid}&played_time=$played",
            mapOf(
                "aid" to target.aid.toString(),
                "bvid" to target.bvid,
                "cid" to target.cid.toString(),
                "mid" to mid.toString(),
                "csrf" to csrf,
                "played_time" to played.toString(),
                "real_played_time" to played.toString(),
                "realtime" to played.toString(),
                "start_ts" to startTs.toString(),
                "type" to "3",
                "dt" to "2",
                "play_type" to "3",
            ),
            cookies,
            mapOf(
                "User-Agent" to ua,
                "Referer" to "https://www.bilibili.com/",
                "Origin" to "https://www.bilibili.com",
            ),
        )
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return false
        return json.optInt("code") == 0
    }

    /** 今日经验为 0 时多读几次：服务端结算有延迟。 */
    private fun pollTodayExp(cookies: Map<String, String>, timeoutMs: Long): Long {
        var best = todayExp(cookies)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (best <= 0 && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(5_000L)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
            val next = todayExp(cookies)
            if (next > best) best = next
        }
        return best
    }

    /**
     * 给当前的 buvid3 补一份 B 站服务端的设备档案。
     *
     * 扫码登录只拿得到 passport 的凭据，buvid3 是后来从 finger/spi 拿的，
     * B 站没有它的档案；分享这类写接口会直接 -403。上报一次就长期复用，
     * 只在 `buvid3` 变了（重登/换指纹）后重新做。
     */
    private fun ensureDeviceProfile(cookies: Map<String, String>): Boolean {
        val buvid3 = cookies["buvid3"].orEmpty()
        if (buvid3.isBlank()) return false
        val deviceUuid = cookies["_uuid"].orEmpty().ifBlank { newBrowserUuid() }
        val payload = BilibiliGaia.payload(
            userAgent = ua,
            deviceUuid = deviceUuid,
            device = device,
        )
        val body = JSONObject().put("payload", payload).toString()
        val deviceCookies = buildMap {
            listOf("buvid3", "buvid4", "buvid_fp", "b_nut", "_uuid").forEach { key ->
                cookies[key]?.takeIf { it.isNotBlank() }?.let { put(key, it) }
            }
        }
        val response = runCatching {
            http.postJson(
                GAIA_REPORT,
                body,
                deviceCookies,
                mapOf(
                    "User-Agent" to ua,
                    "Referer" to "https://www.bilibili.com/",
                    "Origin" to "https://www.bilibili.com",
                    "Accept" to "application/json, text/plain, */*",
                ),
            )
        }.getOrNull() ?: return false
        return runCatching { JSONObject(response).optInt("code") == 0 }.getOrDefault(false)
    }

    /** 分享的结果：`blocked` 表示被 B 站风控拦了，不能马上重试。 */
    private data class ShareOutcome(
        val ok: Boolean,
        val blocked: Boolean = false,
        val message: String? = null,
    )

    private fun shareVideo(
        cookies: Map<String, String>,
        csrf: String,
        target: WatchTarget,
    ): ShareOutcome {
        val text = try {
            http.postForm(
                SHARE_ADD,
                mapOf(
                    "aid" to target.aid.toString(),
                    "bvid" to target.bvid,
                    "csrf" to csrf,
                    // 网页端同类交互会带这几个埋点/风控字段；缺了更容易被当成脚本
                    "eab_x" to "1",
                    "ramval" to "7",
                    "source" to "web_normal",
                    "ga" to "1",
                ),
                cookies,
                mapOf(
                    "User-Agent" to ua,
                    // Referer 必须是视频页，首页 Referer 和真实分享差得太远
                    "Referer" to "https://www.bilibili.com/video/${target.bvid}",
                    "Origin" to "https://www.bilibili.com",
                ),
            )
        } catch (e: Exception) {
            // 403/412 是 B 站的风控页（HTML 挑战页）；重试只会更糟
            if (e is HttpStatusException && (e.status == 403 || e.status == 412)) {
                return ShareOutcome(ok = false, blocked = true)
            }
            throw e
        }
        val json = runCatching { JSONObject(text) }.getOrNull()
            ?: return ShareOutcome(ok = false, message = "返回异常")
        val code = json.optInt("code", -1)
        val message = json.optString("message")
        return when {
            code == 0 -> ShareOutcome(ok = true)
            // 重复分享：按「今天已经分享过」处理，不算风控
            code == CODE_ALREADY_SHARED -> ShareOutcome(ok = true)
            code == -403 || code == -412 || message.contains("账号异常") ->
                ShareOutcome(ok = false, blocked = true)
            else -> ShareOutcome(
                ok = false,
                message = message.take(24).ifBlank { "code $code" },
            )
        }
    }

    /** 把底层异常翻成一句人话，别把 B 站的 403 HTML 塞进记录里。 */
    private fun describeFailure(e: Throwable): String = when {
        e is HttpStatusException && (e.status == 403 || e.status == 412) ->
            "被 B 站风控拦截（HTTP ${e.status}）"
        e is HttpStatusException -> "HTTP ${e.status}"
        else -> e.message?.lineSequence()?.firstOrNull()?.take(30) ?: "网络异常"
    }

    enum class MangaResult { DONE, ALREADY, FAILED }

    private fun mangaClockIn(cookies: Map<String, String>, uid: Long): MangaResult {
        val text = http.postForm(
            MANGA_CLOCK_IN,
            mapOf("platform" to "android", "uid" to uid.toString()),
            cookies,
            mapOf("User-Agent" to ua),
        )
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return MangaResult.FAILED
        val code = json.optString("code")
        val msg = json.optString("msg")
        return when {
            code == "0" -> MangaResult.DONE
            msg.contains("duplicate") -> MangaResult.ALREADY
            else -> MangaResult.FAILED
        }
    }

    private fun vipPrivilege(cookies: Map<String, String>, csrf: String): Boolean {
        val text = http.postForm(
            VIP_RECEIVE,
            mapOf("type" to "1", "csrf" to csrf),
            cookies,
            mapOf("User-Agent" to ua),
        )
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return false
        return json.optInt("code") == 0
    }

    /**
     * 推荐流里挑一个普通视频：拿它来观看 / 分享。
     *
     * 推荐流里会混进直播、番剧、广告，`goto` 不是 `av` 的一律跳过；
     * 多取几条做兜底，第一条不合规也不至于整天没得看。
     *
     * 推荐接口失败不该让整次执行挂掉：拿不到视频就跳过观看/分享，经验照常核对。
     */
    fun pickVideo(cookies: Map<String, String>): WatchTarget? = runCatching {
        val text = http.get(
            "https://api.bilibili.com/x/web-interface/index/top/rcmd?ps=5&fresh_type=3",
            cookies,
            mapOf("User-Agent" to ua),
        )
        val items = JSONObject(text)
            .optJSONObject("data")
            ?.optJSONArray("item")
            ?: return@runCatching null
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            if (item.optString("goto") != "av") continue
            val aid = item.optLong("id")
            val cid = item.optLong("cid")
            if (aid > 0 && cid > 0) {
                return@runCatching WatchTarget(
                    aid = aid,
                    cid = cid,
                    bvid = item.optString("bvid"),
                    duration = item.optLong("duration"),
                )
            }
        }
        null
    }.getOrNull()

    private fun parseSetCookies(headers: Map<String, List<String>>): Map<String, String> {
        val out = linkedMapOf<String, String>()
        headers.forEach { (name, values) ->
            if (!name.equals("Set-Cookie", ignoreCase = true)) return@forEach
            values.forEach { raw ->
                val first = raw.substringBefore(';')
                val key = first.substringBefore('=').trim()
                val value = first.substringAfter('=', "").trim()
                if (key.isNotEmpty() && value.isNotEmpty()) out[key] = value
            }
        }
        return out
    }

    private fun todayStamp(now: Long = System.currentTimeMillis()): String {
        // 经验日志的时间是 B 站服务器时区（东八区），别用手机本地时区，出国会错一天
        val calendar = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Shanghai")).apply {
            timeInMillis = now
        }
        return "%04d-%02d-%02d".format(
            calendar.get(java.util.Calendar.YEAR),
            calendar.get(java.util.Calendar.MONTH) + 1,
            calendar.get(java.util.Calendar.DAY_OF_MONTH),
        )
    }
}
