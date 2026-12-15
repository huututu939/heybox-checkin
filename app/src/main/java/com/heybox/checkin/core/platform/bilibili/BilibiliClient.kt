package com.heybox.checkin.core.platform.bilibili

import com.heybox.checkin.core.platform.PlatformAuth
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
 * 任务默认保守：观看、漫画签到、大会员权益开；分享关；投币 0。
 * 分享会发动态、投币花真硬币，都由用户自己开。
 */
/** 一次观看任务的目标视频：心跳上报要 aid + cid + bvid + 时长。 */
internal data class WatchTarget(
    val aid: Long,
    val cid: Long,
    val bvid: String,
    val duration: Long,
)

internal class BilibiliClient(private val http: PlatformHttp) {

    companion object {
        const val QR_GENERATE = "https://passport.bilibili.com/x/passport-login/web/qrcode/generate"
        const val QR_POLL = "https://passport.bilibili.com/x/passport-login/web/qrcode/poll"
        const val NAV = "https://api.bilibili.com/x/web-interface/nav"
        const val EXP_LOG = "https://api.bilibili.com/x/member/web/exp/log?jsonp=jsonp"
        const val COIN_ADD = "https://api.bilibili.com/x/web-interface/coin/add"
        const val SHARE_ADD = "https://api.bilibili.com/x/web-interface/share/add"
        const val HISTORY_REPORT = "https://api.bilibili.com/x/v2/history/report"
        const val HEARTBEAT = "https://api.bilibili.com/x/click-interface/web/heartbeat"
        const val MANGA_CLOCK_IN = "https://manga.bilibili.com/twirp/activity.v1.Activity/ClockIn"
        const val VIP_RECEIVE = "https://api.bilibili.com/x/vip/privilege/receive"

        /** 每日经验任务领取。 */
        const val TASK_FINISH = "https://api.bilibili.com/x/v2/task/later"
        const val STAT = "https://api.bilibili.com/x/web-interface/stat"

        private const val UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        /** 轮询间隔与二维码有效期。 */
        const val POLL_INTERVAL_MS = 2_000L
        const val QR_TTL_MS = 180_000L
    }

    /** 扫码登录：返回二维码内容与 key。 */
    fun generateQr(): Pair<String, String> {
        val body = JSONObject(http.get(QR_GENERATE, headers = mapOf("User-Agent" to UA)))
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
     * 投币、分享这些写操作都要带它。
     */
    fun pollQr(key: String): QrState {
        val conn = (URL("$QR_POLL?qrcode_key=$key").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", UA)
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
    )

    fun nav(cookies: Map<String, String>): Nav {
        val json = JSONObject(http.get(NAV, cookies, mapOf("User-Agent" to UA)))
        val data = json.optJSONObject("data")
        return Nav(
            uname = data?.optString("uname").orEmpty(),
            mid = data?.optLong("mid") ?: 0L,
            money = data?.optLong("money") ?: 0L,
            level = data?.optJSONObject("level_info")?.optInt("current_level")?.toLong() ?: 0L,
            isLogin = data?.optBoolean("isLogin") == true,
        )
    }

    /** 今天的经验日志条数，用来算今日经验增量。 */
    fun todayExp(cookies: Map<String, String>): Long {
        val text = http.get(EXP_LOG, cookies, mapOf("User-Agent" to UA))
        val json = JSONObject(text)
        if (json.optInt("code") != 0) return 0L
        val today = todayStamp()
        val list = json.optJSONObject("data")?.optJSONArray("list") ?: return 0L
        var total = 0L
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val time = item.optString("time")
            if (time.startsWith(today)) total += item.optInt("delta")
        }
        return total
    }

    /**
     * 跑一次日常。
     *
     * @param watchTarget 要观看的视频；为空时用推荐接口取一个。
     */
    fun runDaily(
        cookies: Map<String, String>,
        options: PlatformOptions,
        watchTarget: WatchTarget? = null,
        onStage: (String) -> Unit = {},
    ): com.heybox.checkin.core.platform.PlatformRunResult {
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
        fun markNetwork(e: Throwable?) {
            if (e is IOException) networkFailed = true
        }

        // 每个任务单独兜底：某个任务被风控拦（B 站会直接回 403 HTML）时，
        // 不能让整次执行中断——后面还有任务，经验也还没核对。
        if (options.watch) {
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
            onStage("正在领取大会员权益…")
            val res = runCatching { vipPrivilege(cookies, csrf) }
            tasks["vip"] = if (res.getOrDefault(false)) "finish" else "executed"
            res.exceptionOrNull()?.let {
                markNetwork(it)
                notes += "大会员权益失败：${describeFailure(it)}"
            }
        } else {
            tasks["vip"] = "waiting"
        }

        if (options.share) {
            onStage("正在分享视频…")
            watchTarget?.let { target ->
                val res = runCatching { shareVideo(cookies, csrf, target.aid) }
                val outcome = res.getOrElse { false to describeFailure(it) }
                tasks["share"] = if (outcome.first) "finish" else "executed"
                if (!outcome.first) {
                    markNetwork(res.exceptionOrNull())
                    notes += "分享失败" + (outcome.second?.let { "：$it" } ?: "")
                }
            }
        } else {
            tasks["share"] = "waiting"
        }

        if (options.coin > 0) {
            onStage("正在投币…")
            val target = watchTarget
            if (target != null) {
                val res = runCatching { addCoin(cookies, csrf, target.aid, options.coin) }
                val outcome = res.getOrElse { false to describeFailure(it) }
                tasks["coin"] = if (outcome.first) "finish" else "executed"
                if (outcome.first) {
                    rewards["coin"] = options.coin.toLong()
                } else {
                    markNetwork(res.exceptionOrNull())
                    notes += "投币失败" + (outcome.second?.let { "：$it" } ?: "")
                }
            } else {
                tasks["coin"] = "executed"
            }
        } else {
            tasks["coin"] = "waiting"
        }

        if (watchTarget == null && (options.watch || options.share || options.coin > 0)) {
            notes += "没取到视频，观看 / 分享 / 投币已跳过"
        }

        onStage("正在核对今日经验…")
        // 观看经验是服务端异步结算的：任务做完立刻读常常还是 0，等一会儿再读
        val expTaskRan = tasks["watch"] == "finish" || tasks["share"] == "finish" || tasks["coin"] == "finish"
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
        // 只在「任务确实跑过」时判定：观看/分享/投币全关掉的用户本来就该是 0。
        val signUnpaid = expTaskRan && exp <= 0L
        val summary = buildString {
            append("经验 +$exp")
            if (rewards["coin"] != null) append(" · 投币 ${rewards["coin"]}")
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
                mapOf("User-Agent" to UA),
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
                "User-Agent" to UA,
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

    private fun shareVideo(cookies: Map<String, String>, csrf: String, aid: Long): Pair<Boolean, String?> {
        val text = http.postForm(
            SHARE_ADD,
            mapOf("aid" to aid.toString(), "csrf" to csrf),
            cookies,
            mapOf("User-Agent" to UA),
        )
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return false to "返回异常"
        return if (json.optInt("code") == 0) {
            true to null
        } else {
            false to json.optString("message").take(24).ifBlank { "code ${json.optInt("code")}" }
        }
    }

    private fun addCoin(
        cookies: Map<String, String>,
        csrf: String,
        aid: Long,
        count: Int,
    ): Pair<Boolean, String?> {
        var ok = true
        var message: String? = null
        repeat(count) {
            val text = runCatching {
                http.postForm(
                    COIN_ADD,
                    mapOf(
                        "aid" to aid.toString(),
                        "multiply" to "1",
                        "select_like" to "0",
                        "cross_domain" to "true",
                        "csrf" to csrf,
                    ),
                    cookies,
                    mapOf("User-Agent" to UA),
                )
            }.getOrElse {
                ok = false
                message = describeFailure(it)
                return ok to message
            }
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (json == null || json.optInt("code") != 0) {
                ok = false
                message = json?.optString("message")?.take(24)?.ifBlank { null }
                    ?: "code ${json?.optInt("code") ?: -1}"
            }
        }
        return ok to message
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
            mapOf("User-Agent" to UA),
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
            mapOf("User-Agent" to UA),
        )
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return false
        return json.optInt("code") == 0
    }

    /** 推荐流里的第一个视频：拿它来观看 / 分享 / 投币。 */
    /** 推荐接口失败不该让整次执行挂掉：拿不到视频就跳过观看/分享/投币，经验照常核对。 */
    fun pickVideo(cookies: Map<String, String>): WatchTarget? = runCatching {
        val text = http.get(
            "https://api.bilibili.com/x/web-interface/index/top/rcmd?ps=1&fresh_type=3",
            cookies,
            mapOf("User-Agent" to UA),
        )
        val json = JSONObject(text)
        val item = json.optJSONObject("data")?.optJSONArray("item")?.optJSONObject(0) ?: return@runCatching null
        val aid = item.optLong("id")
        val cid = item.optLong("cid")
        if (aid > 0 && cid > 0) {
            WatchTarget(aid, cid, item.optString("bvid"), item.optLong("duration"))
        } else {
            null
        }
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

    private fun todayStamp(): String {
        // 经验日志的时间是 B 站服务器时区（东八区），别用手机本地时区，出国会错一天
        val calendar = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Shanghai"))
        return "%04d-%02d-%02d".format(
            calendar.get(java.util.Calendar.YEAR),
            calendar.get(java.util.Calendar.MONTH) + 1,
            calendar.get(java.util.Calendar.DAY_OF_MONTH),
        )
    }
}
