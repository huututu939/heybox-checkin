package com.heybox.checkin.core.platform.oppo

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

/**
 * OPPO 商城（欢太商城）协议层。
 *
 * 网页登录后拿到商城 Cookie；每日签到走 `cumulativeSignIn/signIn`，
 * 累计签到详情与领奖走 `getSignInDetail` / `drawCumulativeAward`，
 * 积分余额走 `msec.opposhop.cn/users/web/member/infoDetail`。
 * 无签名、无设备指纹、无验证码（验证码只可能出现在网页登录页，由页面自己处理）。
 *
 * 活动 id 每月轮换，不能写死：先由 `advert/300003` 找当前「积分商城」入口，
 * 再解析活动页 HTML 里的 `window.__DSL__`，取出 SignIn 组件的 activityId。
 * `window.__APP__` 里的 business / scoreId.creditsAddActionId 只在部分活动需要，
 * 有就随签到 body 一起带上。
 *
 * 只做每日签到与累计签到奖励，不碰任务中心、抽奖、浏览商品。
 *
 * 2026-12-28 按公开协议整理，**尚未用真实账号验证**；首次真机执行时以日志里的
 * `code` / `message` 为准，未验证前不要宣称已支持。
 */
internal class OppoClient(private val http: PlatformHttp) {

    companion object {
        const val WEB = "https://hd.opposhop.cn"
        const val MSEC = "https://msec.opposhop.cn"

        /** 商城首页的福利专区配置，用来动态发现「积分商城」入口。 */
        const val ADVERT = "$MSEC/configs/web/advert/300003"

        /** 活动页兜底地址：配置拉不到时直接开这个。 */
        const val ACTIVITY_FALLBACK = "$WEB/bp/b371ce270f7509f0"

        const val IS_LOGIN = "$WEB/api/cn/oapi/marketing/task/isLogin"
        const val MEMBER_CHECK = "$WEB/api/cn/oapi/users/web/member/check?unpaid=0"
        const val MEMBER_INFO = "$MSEC/users/web/member/infoDetail"
        const val SIGN_IN = "$WEB/api/cn/oapi/marketing/cumulativeSignIn/signIn"
        const val SIGN_IN_DETAIL = "$WEB/api/cn/oapi/marketing/cumulativeSignIn/getSignInDetail"
        const val DRAW_AWARD = "$WEB/api/cn/oapi/marketing/cumulativeSignIn/drawCumulativeAward"

        private const val ACCEPT_API = "application/json, text/plain, */*"
        private const val ACCEPT_HTML =
            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"

        private val SESSION_WORDS = listOf(
            "未登录", "请先登录", "登录已过期", "登录失效", "登录已失效", "重新登录",
        )
        private val ALREADY_WORDS = listOf(
            "已签到", "今日已签到", "今天已签到", "已经签到", "请勿重复", "重复签到",
        )
        private val CLAIMED_WORDS = listOf("已领取", "已经领取", "重复领取", "已领过")

        /** `cmps` 里三个签到组件按会员等级的固定顺序：普卡 / 银卡 / 金钻。 */
        private const val LEVELS = 3
    }

    /** 登录态对应的账号信息。 */
    data class Profile(
        val uid: String,
        val name: String?,
    )

    /**
     * 读账号信息：`member/check` 给会员名，账号 id 从返回里挑常见字段，取不到用会员名兜底。
     *
     * 登录页只关心「是不是已经登上了」，网络异常一律返回 null，由调用方提示重试。
     */
    fun profile(cookies: Map<String, String>): Profile? {
        if (cookies.isEmpty()) return null
        val result = runCatching { getCommon(MEMBER_CHECK, withChannel(cookies)) }.getOrNull() ?: return null
        if (result.code != 200) return null
        val data = result.json?.optJSONObject("data") ?: return null
        val name = sequenceOf(
            data.stringOrNull("name"),
            data.stringOrNull("nickName"),
            data.stringOrNull("nickname"),
            data.stringOrNull("userName"),
        ).firstOrNull { it != null }
        val uid = sequenceOf(
            data.stringOrNull("userId"),
            data.stringOrNull("userid"),
            data.stringOrNull("id"),
            data.stringOrNull("memberId"),
            data.stringOrNull("uid"),
            data.stringOrNull("openId"),
            name,
        ).firstOrNull { !it.isNullOrBlank() } ?: return null
        return Profile(uid, name)
    }

    /** 只读登录态探测：`isLogin` 回 403 才算掉登录，断网/5xx 不判失效。 */
    fun probeSession(cookies: Map<String, String>): SessionProbeResult {
        if (cookies.isEmpty()) return SessionProbeResult.Expired("OPPO商城登录已过期")
        return try {
            val result = getCommon(IS_LOGIN, withChannel(cookies))
            when {
                result.code == 200 -> SessionProbeResult.Ok()
                result.code == 403 || isSessionMessage(result.message) ->
                    SessionProbeResult.Expired("OPPO商城登录已过期")
                else -> SessionProbeResult.Unavailable(
                    FailureKind.OTHER,
                    result.message.ifBlank { "读取登录状态失败（code ${result.code ?: "?"}）" },
                )
            }
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: Exception) {
            when (e) {
                is HeyboxHttpException -> when {
                    e.status == 401 || e.status == 403 ->
                        SessionProbeResult.Expired("OPPO商城登录已过期")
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
        if (cookies.isEmpty()) return sessionExpired()
        val base = withChannel(cookies)

        onStage("正在检查登录状态…")
        val login = try {
            getCommon(IS_LOGIN, base)
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: HeyboxHttpException) {
            if (e.status == 401 || e.status == 403) return sessionExpired()
            return PlatformRunResult.failure(
                "读取登录状态失败：HTTP ${e.status}",
                if (e.status >= 500) FailureKind.SERVER else FailureKind.OTHER,
            )
        } catch (e: IOException) {
            return PlatformRunResult.failure("读取登录状态失败：${e.message}", FailureKind.NETWORK)
        } catch (e: Exception) {
            return PlatformRunResult.failure(e.message ?: "读取登录状态失败")
        }
        if (login.code == 403 || isSessionMessage(login.message)) return sessionExpired()
        if (login.code != 200) {
            return PlatformRunResult.failure(
                login.message.ifBlank { "读取登录状态失败（code ${login.code ?: "?"}）" },
                FailureKind.OTHER,
            )
        }

        onStage("正在查找签到活动…")
        val activityUrl = runCatching { discoverActivityUrl(base) }.getOrNull() ?: ACTIVITY_FALLBACK
        val html = try {
            http.get(
                activityUrl,
                base,
                http.mobileHeaders(referer = "$WEB/") + mapOf(
                    "Accept" to ACCEPT_HTML,
                    "Origin" to WEB,
                ),
            )
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: HeyboxHttpException) {
            return PlatformRunResult.failure(
                "打开签到活动页失败：HTTP ${e.status}",
                if (e.status >= 500) FailureKind.SERVER else FailureKind.OTHER,
            )
        } catch (e: IOException) {
            return PlatformRunResult.failure("打开签到活动页失败：${e.message}", FailureKind.NETWORK)
        }

        val dsl = extractAssignedJson(html, "window.__DSL__")
            ?: return PlatformRunResult.failure("活动页里没找到签到配置，活动可能已结束", FailureKind.OTHER)
        val app = extractAssignedJson(html, "window.__APP__")
        val business = app?.stringOrNull("business")
        val creditsAddActionId = app?.optJSONObject("scoreId")?.stringOrNull("creditsAddActionId")
        val candidates = signInCandidates(dsl)
        if (candidates.isEmpty()) {
            return PlatformRunResult.failure("活动页里没找到签到入口，活动可能已结束", FailureKind.OTHER)
        }

        onStage("正在签到…")
        var signedId: String? = null
        var already = false
        var points: Long? = null
        var lastMessage = ""
        for (id in candidates) {
            val result = try {
                postCommon(
                    SIGN_IN,
                    buildSignBody(id, business, creditsAddActionId),
                    base,
                )
            } catch (e: RunTimeoutException) {
                throw e
            } catch (e: HeyboxHttpException) {
                if (e.status == 401 || e.status == 403) return sessionExpired()
                lastMessage = "HTTP ${e.status}"
                continue
            } catch (e: IOException) {
                return PlatformRunResult.failure("签到失败：${e.message}", FailureKind.NETWORK)
            }
            if (result.code == 200) {
                signedId = id
                // 有些活动「今天已经签过」也回 200，只在 message 里说明；
                // 不能当成新签到，否则奖励分会重复记
                if (ALREADY_WORDS.any { result.message.contains(it) }) {
                    already = true
                } else {
                    points = result.json?.optJSONObject("data")?.longOrNull("awardValue")
                }
                break
            }
            if (isSessionMessage(result.message)) return sessionExpired()
            if (ALREADY_WORDS.any { result.message.contains(it) }) {
                signedId = id
                already = true
                break
            }
            lastMessage = result.message.ifBlank { "code ${result.code ?: "?"}" }
        }
        if (signedId == null) {
            return PlatformRunResult.failure(
                "签到失败：${lastMessage.ifBlank { "没有可用的签到活动" }}",
                FailureKind.OTHER,
            )
        }

        onStage("正在领取累计签到奖励…")
        var days: Long? = null
        var award: String? = null
        try {
            val detail = getCommon("$SIGN_IN_DETAIL?activityId=$signedId", base)
            val data = detail.json?.optJSONObject("data")
            days = data?.longOrNull("signInDayNum")
            val awards = data?.optJSONArray("cumulativeAwards")
            val awardId = matchAward(awards, days)
            if (detail.code == 200 && awardId != null) {
                val draw = postCommon(
                    DRAW_AWARD,
                    JSONObject().put("activityId", signedId).put("awardId", awardId).toString(),
                    base,
                )
                award = when {
                    draw.code == 200 -> draw.json?.optJSONObject("data")?.stringOrNull("awardValue")
                    CLAIMED_WORDS.any { draw.message.contains(it) } -> null
                    else -> null
                }
            }
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: Exception) {
            // 签到已经成功，累计奖只是锦上添花；读不到不把整次记成失败
        }

        var balance: Long? = null
        try {
            val info = getCommon(MEMBER_INFO, base)
            if (info.code == 200) {
                balance = info.json?.optJSONObject("data")?.longOrNull("userCredit")
            }
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: Exception) {
            // 余额读不到不影响签到
        }

        val summary = buildString {
            append("OPPO商城 ")
            append(if (already) "今日已签到" else "签到成功")
            if (points != null && points > 0L) append(" · +").append(points).append(" 积分")
            if (days != null && days > 0L) append(" · 累计 ").append(days).append(" 天")
            if (!award.isNullOrBlank()) append(" · 领取 ").append(award)
            if (balance != null) append(" · 积分余额 ").append(balance)
        }
        return PlatformRunResult(
            success = true,
            summary = summary,
            tasks = mapOf("checkin" to "finish"),
            rewards = buildMap {
                put("signed", 1L)
                if (points != null && points > 0L) put("points", points)
                if (days != null && days > 0L) put("days", days)
            },
            balance = balance,
        )
    }

    /* ------------------------------------------------------------------ 活动解析 */

    /**
     * 从福利专区配置里找「积分商城」入口。
     *
     * 返回结构是嵌套的模块/条目列表，不固定层级；直接遍历所有 JSON 节点，
     * 优先取标题含「积分商城」的 link，其次取任意 `hd.opposhop.cn/bp/` 链接。
     */
    private fun discoverActivityUrl(cookies: Map<String, String>): String? {
        val raw = http.get(
            ADVERT,
            cookies,
            http.mobileHeaders(referer = "$MSEC/") + mapOf("Origin" to MSEC),
        )
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val candidates = mutableListOf<Pair<String, String>>()
        collectLinks(json, null, candidates)
        val preferred = candidates.firstOrNull { it.second.contains("积分商城") }
            ?: candidates.firstOrNull { it.first.contains("积分商城") || it.first.contains("签到") }
            ?: candidates.firstOrNull()
        val link = preferred?.second ?: return null
        return when {
            link.startsWith("http") -> link
            link.startsWith("/") -> WEB + link
            else -> "$WEB/$link"
        }
    }

    private fun collectLinks(node: Any?, title: String?, out: MutableList<Pair<String, String>>) {
        when (node) {
            is JSONObject -> {
                val ownTitle = sequenceOf(
                    node.stringOrNull("title"),
                    node.stringOrNull("name"),
                    node.stringOrNull("activityName"),
                ).firstOrNull { it != null } ?: title
                val link = sequenceOf(
                    node.stringOrNull("link"),
                    node.stringOrNull("url"),
                    node.stringOrNull("jumpUrl"),
                ).firstOrNull { it != null }
                if (link != null && link.contains("/bp/")) {
                    out += (ownTitle ?: "") to link
                }
                for (key in node.keys()) collectLinks(node.opt(key), ownTitle, out)
            }
            is JSONArray -> for (index in 0 until node.length()) {
                collectLinks(node.opt(index), title, out)
            }
        }
    }

    /** 从活动页 HTML 里取出 `window.__XXX__ = {...};` 的 JSON 对象（按大括号配平，能处理字符串里的括号）。 */
    private fun extractAssignedJson(html: String, marker: String): JSONObject? {
        val start = html.indexOf(marker)
        if (start < 0) return null
        val open = html.indexOf('{', start)
        if (open < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        var index = open
        while (index < html.length) {
            val ch = html[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return runCatching { JSONObject(html.substring(open, index + 1)) }.getOrNull()
                        }
                    }
                }
            }
            index++
        }
        return null
    }

    /**
     * 找出签到组件对应的 activityId。
     *
     * `cmps` 是组件名列表，`byId[名称]["attr"]["activityInfo"]["activityId"]` 才是活动 id。
     * 三个签到组件分别对应普卡 / 银卡 / 金钻，顺序固定，所以候选按原顺序返回；
     * 调用方逐个试，第一个成功的就是当前账号等级对应的活动。
     */
    private fun signInCandidates(dsl: JSONObject): List<String> {
        val cmps = dsl.optJSONArray("cmps") ?: return emptyList()
        val byId = dsl.optJSONObject("byId") ?: return emptyList()
        val names = mutableListOf<String>()
        for (index in 0 until cmps.length()) {
            // 字符串数组直接是组件名；对象数组不能拿整段 JSON 当 key，留给下面扫 byId
            val name = cmps.opt(index) as? String ?: continue
            if (name.contains("SignIn")) names += name
        }
        fun resolve(keys: List<String>): List<String> = keys.take(LEVELS).mapNotNull { name ->
            byId.optJSONObject(name)
                ?.optJSONObject("attr")
                ?.optJSONObject("activityInfo")
                ?.stringOrNull("activityId")
        }
        val fromNames = resolve(names)
        if (fromNames.isNotEmpty()) return fromNames
        // 兜底：cmps 可能是对象数组（不同版本的活动页结构），这个名字解析不出来时
        // 直接扫 byId 的键，别让一个都找不到
        return resolve(byId.keys().asSequence().filter { it.contains("SignIn") }.toList())
    }

    /** 累计签到奖：只有当天的累计天数正好命中某一档奖励时才领。 */
    private fun matchAward(awards: JSONArray?, days: Long?): String? {
        if (awards == null || days == null) return null
        for (index in 0 until awards.length()) {
            val award = awards.optJSONObject(index) ?: continue
            val awardId = award.stringOrNull("awardId") ?: continue
            if (award.longOrNull("signDayNum") == days) return awardId
        }
        return null
    }

    private fun buildSignBody(activityId: String, business: String?, creditsAddActionId: String?): String =
        JSONObject().apply {
            put("activityId", activityId)
            if (!business.isNullOrBlank()) put("business", business)
            if (!creditsAddActionId.isNullOrBlank()) put("creditsAddActionId", creditsAddActionId)
        }.toString()

    /* ------------------------------------------------------------------ 请求 */

    private data class Common(
        val code: Int?,
        val message: String,
        val json: JSONObject?,
    )

    private fun getCommon(url: String, cookies: Map<String, String>): Common {
        val raw = http.get(
            url,
            cookies,
            http.mobileHeaders(referer = "$WEB/") + mapOf(
                "Accept" to ACCEPT_API,
                "Origin" to WEB,
            ),
        )
        return parseCommon(raw)
    }

    private fun postCommon(url: String, body: String, cookies: Map<String, String>): Common {
        val raw = http.postJson(
            url,
            body,
            cookies,
            http.mobileHeaders(referer = "$WEB/") + mapOf(
                "Accept" to ACCEPT_API,
                "Origin" to WEB,
            ),
        )
        return parseCommon(raw)
    }

    /**
     * 商城接口偶尔回 XML 形状的 CommonResult（`<code>` / `<message>`），
     * 正常时是 JSON；两种都认，避免把「未登录」误判成解析失败。
     */
    private fun parseCommon(raw: String): Common {
        val json = runCatching { JSONObject(raw.trim()) }.getOrNull()
        if (json != null) {
            return Common(
                code = json.intOrNull("code"),
                message = sequenceOf(
                    json.stringOrNull("message"),
                    json.stringOrNull("msg"),
                    json.stringOrNull("errMsg"),
                    json.stringOrNull("errorMessage"),
                ).firstOrNull { it != null }.orEmpty(),
                json = json,
            )
        }
        val code = Regex("<code>(.*?)</code>").find(raw)?.groupValues?.get(1)?.trim()?.toIntOrNull()
        val message = Regex("<message>(.*?)</message>").find(raw)?.groupValues?.get(1)?.trim()
            ?: Regex("<errMsg>(.*?)</errMsg>").find(raw)?.groupValues?.get(1)?.trim()
            ?: ""
        return Common(code, message, null)
    }

    /** 商城接口认渠道 Cookie：缺了就补上 H5 渠道标识。 */
    private fun withChannel(cookies: Map<String, String>): Map<String, String> {
        val out = linkedMapOf<String, String>()
        out.putAll(cookies)
        if (out["source_type"].isNullOrBlank()) out["source_type"] = "504"
        if (out["s_channel"].isNullOrBlank()) out["s_channel"] = "h5_m"
        return out
    }

    /* ------------------------------------------------------------------ 解析 */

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

    private fun sessionExpired(): PlatformRunResult = PlatformRunResult.failure(
        "OPPO商城登录已过期，请重新登录",
        FailureKind.SESSION,
        sessionExpired = true,
    )
}
