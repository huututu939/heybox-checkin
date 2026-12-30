package com.heybox.checkin.core.platform.weibo

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.json.JSONObject
import java.io.IOException

/**
 * 微博（WEIBO）协议层：网页登录后 Cookie 里的 `SUB` 就是登录态。
 *
 * 每天的任务是签到自己关注的超话：
 * 1. `ajax/profile/topicContent` 拿关注列表（`1022:` 前缀的是超话）；
 * 2. 逐个调 `ajax_proxy/chaohua/page/checkin` 签到。
 *
 * 接口都是网页端内部 AJAX，没有公开文档；返回 `100003` / `ok:-100` 表示登录失效。
 */
internal class WeiboClient(
    private val http: PlatformHttp,
    /** 测试里跳过真实停顿。 */
    private val sleep: (Long) -> Unit = { ms ->
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    },
) {

    companion object {
        const val WEB = "https://weibo.com"

        private const val TOPIC_TAB = "231093_-_chaohua"

        // 微博的网页接口按桌面浏览器写的：手机 UA 请求 weibo.com/ 会被 302 到 m.weibo.cn，
        // 拿不到带 $CONFIG 的桌面 HTML；参考脚本也统一用桌面 UA
        private const val UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        private const val ACCEPT = "application/json, text/plain, */*"

        /** 单页超话最多翻这么多页，防止接口异常时无限翻。 */
        private const val MAX_PAGES = 20

        /** 两个超话之间停一下：连续打接口容易被 432。 */
        private const val TOPIC_GAP_MS = 1_200L

        private const val PAGE_GAP_MS = 800L

        /** `page_id` 前缀：超话的 container id 形如 100808…。 */
        private const val TOPIC_PREFIX = "1022:"

        private const val CODE_LOGIN = 100003
        private const val CODE_ALREADY = 382004
        private val SUCCESS_CODES = setOf(100000, CODE_ALREADY, 382010)
    }

    /** 账号资料。uid 拿不到时交给调用方用 Cookie 哈希兜底。 */
    data class Profile(val uid: String, val name: String?)

    private data class Topic(val id: String, val name: String)

    private class SessionExpired : Exception()

    private class ApiError(message: String, val kind: FailureKind = FailureKind.OTHER) : Exception(message)

    fun runDaily(
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit,
    ): PlatformRunResult {
        if (cookies["SUB"].isNullOrBlank()) return sessionExpired()

        onStage("正在读取关注的超话…")
        val topics = try {
            followedTopics(cookies)
        } catch (e: SessionExpired) {
            return sessionExpired()
        } catch (e: IOException) {
            return PlatformRunResult.failure("读取超话列表失败：${e.message}", FailureKind.NETWORK)
        } catch (e: Exception) {
            return PlatformRunResult.failure(e.message ?: "读取超话列表失败")
        }

        if (topics.isEmpty()) {
            // 空列表可能是真没关注，也可能是游客态：问一次登录态再下结论
            try {
                verifyLogin(cookies)
            } catch (e: SessionExpired) {
                return sessionExpired()
            }
            return PlatformRunResult(
                success = true,
                summary = "微博 没有关注的超话",
                tasks = mapOf("topics" to "none"),
                rewards = mapOf("topics" to 0L),
            )
        }

        var signed = 0
        var already = 0
        var networkError: IOException? = null
        var lastKind = FailureKind.OTHER
        val failed = mutableListOf<String>()
        topics.forEachIndexed { index, topic ->
            onStage("正在签到超话 ${index + 1}/${topics.size}…")
            try {
                when (checkin(cookies, topic.id)) {
                    true -> signed++
                    false -> already++
                }
            } catch (e: SessionExpired) {
                return sessionExpired()
            } catch (e: IOException) {
                networkError = e
                failed += topic.name
            } catch (e: ApiError) {
                lastKind = e.kind
                failed += "${topic.name}：${e.message ?: "签到失败"}"
            } catch (e: Exception) {
                failed += "${topic.name}：${e.message ?: "签到失败"}"
            }
            if (index < topics.lastIndex) sleep(TOPIC_GAP_MS)
        }

        val done = signed + already
        if (done == 0) {
            return if (networkError != null) {
                PlatformRunResult.failure("签到失败：${networkError.message}", FailureKind.NETWORK)
            } else {
                PlatformRunResult.failure(failed.firstOrNull() ?: "超话签到失败", lastKind)
            }
        }

        val summary = when {
            failed.isEmpty() && signed == 0 -> "微博 超话已全部签过"
            failed.isEmpty() -> "微博 超话签到 $done 个"
            else -> "微博 超话 $done/${topics.size}，${failed.size} 个失败"
        }
        return PlatformRunResult(
            success = true,
            summary = summary,
            tasks = mapOf("topics" to if (failed.isEmpty()) "finish" else "partial"),
            rewards = mapOf(
                "topics" to topics.size.toLong(),
                "signed" to done.toLong(),
            ),
            // 有的超话签上了、有的被断网打断：整次算成功，但要补跑一次把剩下的补上
            networkIncomplete = networkError != null,
        )
    }

    /**
     * 当前登录账号的 uid 与昵称。
     *
     * uid 藏在首页内嵌的 `$CONFIG['uid']` 里；拿不到就返回 null，由调用方用 Cookie 哈希兜底，
     * 绝不把 SUB 原文当账号 id 存下来。
     */
    fun profile(cookies: Map<String, String>): Profile? {
        if (cookies["SUB"].isNullOrBlank()) return null
        val html = runCatching { http.get("$WEB/", cookies = cookies, headers = pageHeaders()) }
            .getOrNull().orEmpty()
        // 未登录时 CONFIG 里可能是 uid=0；这种不能当账号
        val uid = uidOf(html)?.takeIf { it != "0" && it.length >= 5 }
            ?: uidFromProfileApi(cookies)
            ?: return null
        // 必须真读到昵称才算登录：游客态也带 SUB，只看 Cookie 会把它当成有效账号
        val name = runCatching { displayName(cookies, uid) }.getOrNull() ?: return null
        return Profile(uid, name)
    }

    /** 兜底：不传 uid 时部分接口会返回当前登录用户，能拿到就省掉解析 HTML。 */
    private fun uidFromProfileApi(cookies: Map<String, String>): String? {
        val json = runCatching {
            JSONObject(http.get("$WEB/ajax/profile/info", cookies = cookies, headers = ajaxHeaders(cookies)))
        }.getOrNull() ?: return null
        return json.optJSONObject("data")
            ?.optJSONObject("user")
            ?.opt("id")
            ?.toString()
            ?.takeIf { it.length >= 5 }
    }

    private fun uidOf(html: String): String? {
        Regex("""\${'$'}CONFIG\['uid'\]\s*=\s*['"]?(\d+)""")
            .find(html)
            ?.groupValues
            ?.getOrNull(1)
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
        // 新版页面可能把 CONFIG 写成对象；只在这个位置找当前账号的 uid
        Regex("""\${'$'}CONFIG\s*=\s*\{[\s\S]{0,200000}?"uid"\s*:\s*"?(\d+)""")
            .find(html)
            ?.groupValues
            ?.getOrNull(1)
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
        return null
    }

    /** 昵称拿不到说明没有登录态；必须返回非空才允许落账号。 */
    private fun displayName(cookies: Map<String, String>, uid: String): String? {
        val json = JSONObject(
            http.get("$WEB/ajax/profile/info?uid=$uid", cookies = cookies, headers = ajaxHeaders(cookies)),
        )
        if (json.optInt("ok", 0) != 1) return null
        return json.optJSONObject("data")
            ?.optJSONObject("user")
            ?.optString("screen_name")
            ?.takeIf { it.isNotBlank() }
    }

    /** 真实调一个需登录的私有接口验证登录态；不认识的响应当作有效，避免误报过期。 */
    private fun verifyLogin(cookies: Map<String, String>) {
        val text = try {
            http.get("$WEB/ajax/setting/getPrivacy", cookies = cookies, headers = ajaxHeaders(cookies))
        } catch (e: HeyboxHttpException) {
            if (e.status in 300..399 || e.status == 401 || e.status == 403) throw SessionExpired()
            // 5xx/429 是服务端故障/限流，不能当作「登录有效」；其它不认识的 4xx 仍保守忽略
            if (e.status == 429 || e.status >= 500) throw e
            return
        }
        val json = try {
            parseJson(text)
        } catch (e: ApiError) {
            return
        }
        if (json.optInt("ok", 0) == -100) throw SessionExpired()
    }

    /** 只读登录态探测：真实调一个需登录的私有接口。 */
    internal fun probeSession(cookies: Map<String, String>): SessionProbeResult =
        try {
            verifyLogin(cookies)
            SessionProbeResult.Ok()
        } catch (e: SessionExpired) {
            SessionProbeResult.Expired(e.message ?: "微博登录已过期")
        }

    /** 关注列表：`data.list[].oid` 形如 `1022:<超话 id>`，按 `max_page` 翻页。 */
    private fun followedTopics(cookies: Map<String, String>): List<Topic> {
        val topics = LinkedHashMap<String, String>()
        var page = 1
        while (page <= MAX_PAGES) {
            val text = try {
                http.get(
                    "$WEB/ajax/profile/topicContent?tabid=$TOPIC_TAB&page=$page",
                    cookies = cookies,
                    headers = ajaxHeaders(cookies),
                )
            } catch (e: HeyboxHttpException) {
                // 未登录时微博会 302 到 passport 访客页
                if (e.status in 300..399 || e.status == 401 || e.status == 403) throw SessionExpired()
                throw e
            }
            val json = parseJson(text)
            if (json.optInt("ok", 0) == -100) throw SessionExpired()
            val data = json.optJSONObject("data") ?: break
            val list = data.optJSONArray("list") ?: break
            for (index in 0 until list.length()) {
                val item = list.optJSONObject(index) ?: continue
                val oid = item.optString("oid").trim()
                val name = item.optString("topic_name").trim()
                if (oid.startsWith(TOPIC_PREFIX) && name.isNotEmpty()) {
                    topics[oid.removePrefix(TOPIC_PREFIX)] = name
                }
            }
            val maxPage = data.optInt("max_page", page)
            if (page >= maxPage) break
            page++
            sleep(PAGE_GAP_MS)
        }
        return topics.map { (id, name) -> Topic(id, name) }
    }

    /** 返回 true 表示这次新签上，false 表示今天已经签过。 */
    private fun checkin(cookies: Map<String, String>, pageId: String): Boolean {
        val text = try {
            http.postForm(
                "$WEB/ajax_proxy/chaohua/page/checkin",
                form = mapOf(
                    "scene_id" to "pc_checkin",
                    "page_id" to pageId,
                    "timezone" to "Asia/Shanghai",
                    "lang" to "zh-cn",
                    "plat" to "",
                    "ua" to UA,
                ),
                cookies = cookies,
                headers = ajaxHeaders(cookies, "$WEB/p/$pageId/super_index"),
            )
        } catch (e: HeyboxHttpException) {
            if (e.status in 300..399 || e.status == 401 || e.status == 403) throw SessionExpired()
            if (e.status == 432) throw ApiError("请求太频繁，稍后自动重试", FailureKind.RATE_LIMIT)
            val body = runCatching { JSONObject(e.body) }.getOrNull()
            if (body?.optInt("code") == CODE_LOGIN) throw SessionExpired()
            throw ApiError(
                body?.optString("msg")?.takeIf { it.isNotBlank() } ?: "HTTP ${e.status}",
                if (e.status in 500..599) FailureKind.SERVER else FailureKind.OTHER,
            )
        }
        val json = parseJson(text)
        if (json.optInt("code", -1) == CODE_LOGIN || json.optInt("ok", 0) == -100) throw SessionExpired()
        return when {
            json.optInt("code", -1) in SUCCESS_CODES -> json.optInt("code") != CODE_ALREADY
            json.optInt("ok", 0) == 1 -> true
            else -> throw ApiError(
                json.optString("msg").takeIf { it.isNotBlank() }
                    ?: "签到失败（code ${json.optInt("code", -1)}）",
            )
        }
    }

    /**
     * 解析 JSON；拿到登录页 HTML 说明会话已经失效。
     * 微博有时 200 直接回访客页，不一定给 302。
     */
    private fun parseJson(text: String): JSONObject {
        runCatching { JSONObject(text) }.getOrNull()?.let { return it }
        if (text.contains("passport.weibo.com") ||
            text.contains("visitor/visitor") ||
            text.trimStart().startsWith("<")
        ) {
            throw SessionExpired()
        }
        throw ApiError("微博返回了无法解析的内容", FailureKind.SERVER)
    }

    private fun sessionExpired() = PlatformRunResult.failure(
        "登录已过期，请在微博网页重新登录",
        FailureKind.SESSION,
        sessionExpired = true,
    )

    private fun pageHeaders(): Map<String, String> = mapOf(
        "Accept" to "text/html,application/xhtml+xml",
        "User-Agent" to UA,
        "Referer" to "$WEB/",
    )

    private fun ajaxHeaders(
        cookies: Map<String, String>,
        referer: String = "$WEB/",
    ): Map<String, String> = buildMap {
        put("Accept", ACCEPT)
        put("User-Agent", UA)
        put("Referer", referer)
        put("X-Requested-With", "XMLHttpRequest")
        // 网页端会带这张令牌；不同版本写法不一样（XSRF-TOKEN / X-CSRF-TOKEN），有就带上
        (cookies["XSRF-TOKEN"] ?: cookies["X-CSRF-TOKEN"])
            ?.takeIf { it.isNotBlank() }
            ?.let { put("X-Xsrf-Token", it) }
    }
}
