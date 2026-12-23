package com.heybox.checkin.core.platform.tieba

import com.heybox.checkin.core.platform.PlatformAuth
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.json.JSONObject
import java.security.MessageDigest

/**
 * 百度贴吧协议层。
 *
 * 登录用网页版，抓 `BDUSS`（等价于账号密码，务必加密保存）。
 * 签到走老版移动端接口 `c.tieba.baidu.com`：参数按 key 排序后拼 `tiebaclient!!!` 做 MD5。
 *
 * 关注列表从 `c/f/forum/like` 拿，贴吧 id 与名字都在里面。
 */
internal class TiebaClient(private val http: PlatformHttp) {

    companion object {
        // 走 c.tieba 的 https 入口：主域的 /dc/common/tbs 会 301 到 http，Android 上明文会被拦
        const val TBS_URL = "https://c.tieba.baidu.com/dc/common/tbs"
        const val USER_INFO_URL = "https://tieba.baidu.com/f/user/json_userinfo"
        const val LOGIN_INFO_URL = "https://zhidao.baidu.com/api/loginInfo"
        const val LIKE_URL = "https://c.tieba.baidu.com/c/f/forum/like"
        const val SIGN_URL = "https://c.tieba.baidu.com/c/c/forum/sign"
        const val SIGN_KEY = "tiebaclient!!!"

        private const val UA_MOBILE =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

        /** 签到间隔：连着打太快容易被限流。 */
        const val SIGN_INTERVAL_MS = 1_200L
    }

    /** 一次签到的结果分类。 */
    data class Forum(
        val id: String,
        val name: String,
        /** 禁止签到的吧（is_forbidden=1），直接跳过，别浪费请求。 */
        val forbidden: Boolean = false,
    )

    /** 登录态：tbs 是签到必需的临时票据。 */
    data class Session(
        val tbs: String,
        val userName: String?,
    )

    /**
     * 校验 Cookie 并取 tbs。
     *
     * 用 `dc/common/tbs`：成熟签到脚本一直用它判定登录态，只认 BDUSS；
     * `mo/q/newmoindex` 对会话的要求更多（缺 STOKEN 之类的键就报未登录），
     * 明明网页里已经登上了也会判失败。
     */
    fun session(cookies: Map<String, String>): Session {
        val text = http.get(
            TBS_URL,
            cookies,
            http.mobileHeaders("https://tieba.baidu.com/"),
        )
        val json = runCatching { JSONObject(text) }.getOrNull()
            ?: throw IllegalStateException("贴吧返回的不是 JSON")
        val login = when (val flag = json.opt("is_login")) {
            is Boolean -> flag
            is Number -> flag.toInt() == 1
            else -> false
        }
        if (!login) throw TiebaLoginExpired()
        val tbs = json.optString("tbs")
        if (tbs.isEmpty()) throw IllegalStateException("贴吧没有返回 tbs")
        return Session(tbs = tbs, userName = null)
    }

    /** 只读登录态探测：tbs 接口本身就是贴吧的登录校验。 */
    internal fun probeSession(cookies: Map<String, String>): SessionProbeResult =
        try {
            session(cookies)
            SessionProbeResult.Ok()
        } catch (e: TiebaLoginExpired) {
            SessionProbeResult.Expired(e.message ?: "贴吧登录已过期")
        }

    /** 从 Cookie 判断能不能登录；用于界面上的「检查凭据」。 */
    fun authFromCookies(cookies: Map<String, String>): PlatformAuth? {
        val bduss = cookies["BDUSS"]?.takeIf { it.isNotBlank() } ?: return null
        return PlatformAuth(
            cookies = cookies.filterValues { it.isNotBlank() },
            accountId = hashAccount(bduss),
            displayName = null,
        )
    }

    /**
     * 贴吧昵称，账号列表里显示用。
     *
     * 取不到就当没有，不影响登录与签到。
     */
    fun userName(cookies: Map<String, String>): String? {
        val viaTieba = runCatching {
            val text = http.get(USER_INFO_URL, cookies, http.mobileHeaders("https://tieba.baidu.com/"))
            JSONObject(text).optJSONObject("data")?.optString("user_name")
        }.getOrNull()
        if (!viaTieba.isNullOrBlank()) return viaTieba
        return runCatching {
            val text = http.get(LOGIN_INFO_URL, cookies, http.mobileHeaders("https://zhidao.baidu.com/"))
            JSONObject(text).optString("userName").takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /**
     * 关注的贴吧列表。
     *
     * 接口分页，每页 200 个；带 `has_more` 判断还有没有下一页。
     */
    fun forums(cookies: Map<String, String>): List<Forum> {
        val out = linkedMapOf<String, Forum>()
        var page = 1
        while (page <= 20) {
            val form = linkedMapOf(
                "BDUSS" to cookies["BDUSS"].orEmpty(),
                "_client_type" to "2",
                "_client_id" to "wappc_1534235498291_488",
                "_client_version" to "9.7.8.0",
                "_phone_imei" to "000000000000000",
                "from" to "1008621y",
                "page_no" to page.toString(),
                "page_size" to "200",
                "model" to "MI+5",
                "net_type" to "1",
                "timestamp" to (System.currentTimeMillis() / 1000).toString(),
                "vcode_tag" to "11",
            )
            val signed = encodeData(form)
            val body = http.postForm(LIKE_URL, signed, cookies, http.mobileHeaders())
            val json = runCatching { JSONObject(body) }.getOrNull() ?: break
            val forumList = json.optJSONObject("forum_list")
            if (forumList != null) {
                // 接口里是带连字符的 non-gconforum，写成下划线会漏掉绝大多数吧
                listOf("non-gconforum", "gconforum").forEach { group ->
                    val items = forumList.optJSONArray(group) ?: return@forEach
                    for (i in 0 until items.length()) {
                        val item = items.optJSONObject(i) ?: continue
                        val id = item.optString("id")
                        val name = item.optString("name")
                        val forbidden = item.optString("is_forbidden") == "1"
                        if (id.isNotEmpty() && name.isNotEmpty() && !forbidden) {
                            out[id] = Forum(id, name, forbidden)
                        }
                    }
                }
            }
            if (json.optString("has_more") != "1") break
            page++
        }
        return out.values.toList()
    }

    /**
     * 给一批贴吧签到。
     *
     * 单个吧失败不影响其它吧：结果按吧逐个统计，界面上能看出哪几个没签上。
     */
    fun signForums(
        cookies: Map<String, String>,
        tbs: String,
        forums: List<Forum>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        sleep: (Long) -> Unit = { Thread.sleep(it) },
    ): SignSummary {
        var success = 0
        var already = 0
        var failed = 0
        var shielded = 0
        val failedNames = mutableListOf<String>()
        forums.forEachIndexed { index, forum ->
            if (index > 0) sleep(SIGN_INTERVAL_MS)
            val form = linkedMapOf(
                "BDUSS" to cookies["BDUSS"].orEmpty(),
                "_client_type" to "2",
                "_client_version" to "9.7.8.0",
                "_phone_imei" to "000000000000000",
                "model" to "MI+5",
                "net_type" to "1",
                "fid" to forum.id,
                "kw" to forum.name,
                "tbs" to tbs,
                "timestamp" to (System.currentTimeMillis() / 1000).toString(),
            )
            val signed = encodeData(form)
            val body = http.postForm(SIGN_URL, signed, cookies, http.mobileHeaders())
            val json = runCatching { JSONObject(body) }.getOrNull()
            when (json?.optString("error_code")) {
                "0" -> success++
                "160002" -> already++
                "340006" -> shielded++
                else -> {
                    failed++
                    failedNames += forum.name
                }
            }
            onProgress(index + 1, forums.size)
        }
        return SignSummary(success, already, failed, shielded, failedNames)
    }

    data class SignSummary(
        val success: Int,
        val already: Int,
        val failed: Int,
        val shielded: Int,
        val failedNames: List<String>,
    )

    /** 跑一次日常：取关注列表、逐个签到。 */
    fun runDaily(
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit = {},
        sleep: (Long) -> Unit = { Thread.sleep(it) },
    ): PlatformRunResult {
        val session = try {
            session(cookies)
        } catch (e: TiebaLoginExpired) {
            return PlatformRunResult.failure("登录已过期，请重新登录", FailureKind.SESSION, sessionExpired = true)
        }
        onStage("正在读取关注列表…")
        val all = forums(cookies)
        if (all.isEmpty()) {
            return PlatformRunResult.failure("没有读到关注的贴吧", FailureKind.OTHER)
        }
        val targets = all.take(options.maxForums)
        onStage("正在签到 ${targets.size} 个吧…")
        val summary = signForums(cookies, session.tbs, targets, sleep = sleep)
        val done = summary.success + summary.already
        val text = buildString {
            append("$done 个吧已签到")
            if (summary.failed > 0) append(" · ${summary.failed} 个失败")
            if (summary.shielded > 0) append(" · ${summary.shielded} 个被屏蔽")
            if (all.size > targets.size) append("\n关注 ${all.size} 个吧，本次签到前 ${targets.size} 个")
        }
        // 部分吧失败不算整次失败：只要签上了就算今天完成，失败数量写进摘要。
        // 全部失败才算失败，避免卡片因为个别吧被限制而整天显示「失败」并反复重试。
        val anyDone = done > 0
        return PlatformRunResult(
            success = anyDone,
            summary = text,
            tasks = mapOf(
                "sign" to if (summary.failed == 0) "finish" else "executed",
            ),
            rewards = mapOf("forums" to done.toLong()),
            error = if (!anyDone && summary.failed > 0) "有 ${summary.failed} 个吧签到失败" else null,
            errorKind = if (!anyDone && summary.failed > 0) FailureKind.OTHER else null,
        )
    }

    /**
     * 参数签名：key 升序拼成 `k=v&k=v`，后面接 `tiebaclient!!!` 再做 MD5，大写。
     */
    internal fun encodeData(data: Map<String, String>): Map<String, String> {
        val sorted = data.toSortedMap()
        val raw = sorted.entries.joinToString("") { "${it.key}=${it.value}" }
        val sign = MessageDigest.getInstance("MD5")
            .digest((raw + SIGN_KEY).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02X".format(it) }
        return sorted + ("sign" to sign)
    }

    /** 用 BDUSS 的哈希做账号标识：明文 BDUSS 不能落进账号列表。 */
    private fun hashAccount(bduss: String): String {
        val sha = MessageDigest.getInstance("SHA-256")
            .digest(bduss.toByteArray(Charsets.UTF_8))
        return sha.joinToString("") { "%02x".format(it) }.take(16)
    }
}

/** Cookie 失效：界面要显示「重登」而不是「重试」。 */
internal class TiebaLoginExpired : Exception("贴吧登录已过期")
