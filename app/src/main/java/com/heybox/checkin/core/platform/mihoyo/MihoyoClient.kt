package com.heybox.checkin.core.platform.mihoyo

import android.content.Context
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
import java.security.MessageDigest
import java.util.UUID
import kotlin.random.Random

/** 米游社的稳定设备 id：扫码和签到必须用同一个，换一个容易被风控。 */
internal object MihoyoDevice {
    fun id(context: Context): String {
        val prefs = context.getSharedPreferences("mihoyo_device", Context.MODE_PRIVATE)
        return prefs.getString("device_id", null)
            ?: UUID.randomUUID().toString().also {
                prefs.edit().putString("device_id", it).apply()
            }
    }

    /** 迁移导出用：只读，不顺手生成。 */
    fun stored(context: Context): String? =
        context.getSharedPreferences("mihoyo_device", Context.MODE_PRIVATE)
            .getString("device_id", null)
            ?.takeIf { it.isNotBlank() }

    /** 迁移导入：沿用旧机的设备 id，和带过来的登录态保持一致。 */
    fun restore(context: Context, id: String) {
        if (id.isBlank()) return
        context.getSharedPreferences("mihoyo_device", Context.MODE_PRIVATE)
            .edit()
            .putString("device_id", id.take(128))
            .apply()
    }
}

/** 一个绑定角色：游戏、UID、区服。 */
internal data class MihoyoRole(
    val game: MihoyoGame,
    val uid: String,
    val region: String,
    val nickname: String,
)

internal enum class MihoyoGame(
    val id: String,
    val label: String,
    /** 绑定接口的 game_biz。 */
    val biz: String,
    /** x-rpc-signgame。 */
    val signGame: String,
    val host: String,
    val path: String,
    val actId: String,
    /**
     * 签到请求的参数是放在 body 还是 query。
     *
     * 老接口（`/event/luna/{游戏}/sign?act_id=…&region=…&uid=…`）参数全在 query，body 是空对象；
     * 新接口（绝区零、星布谷地）改成 JSON body `{act_id, region, uid}`，URL 上不带 query。
     * 两种形态的 DS 签名取的字段不一样（`b=` 与 `q=`），不能混用。
     */
    val signInBody: Boolean = false,
) {
    GENSHIN(
        id = "genshin",
        label = "原神",
        biz = "hk4e_cn",
        signGame = "hk4e",
        host = "https://api-takumi.mihoyo.com",
        path = "hk4e",
        actId = "e202311201442471",
    ),
    HKRPG(
        id = "hkrpg",
        label = "崩铁",
        biz = "hkrpg_cn",
        signGame = "hkrpg",
        host = "https://api-takumi.mihoyo.com",
        path = "hkrpg",
        actId = "e202304121516551",
    ),
    ZZZ(
        id = "zzz",
        label = "绝区零",
        biz = "nap_cn",
        signGame = "zzz",
        host = "https://act-nap-api.mihoyo.com",
        path = "zzz",
        actId = "e202406242138391",
        signInBody = true,
    ),
    BH3(
        id = "bh3",
        label = "崩坏3",
        biz = "bh3_cn",
        signGame = "bh3",
        host = "https://api-takumi.mihoyo.com",
        path = "bh3",
        actId = "e202306201626331",
    ),
    /**
     * 星布谷地（Petit Planet，2026-12 公测）。
     *
     * 参数与绝区零同形：签到走 JSON body，但域名跟原神一样在 takumi 集群。
     */
    HYG(
        id = "hyg",
        label = "星布谷地",
        biz = "hyg_cn",
        signGame = "hyg",
        host = "https://api-takumi.mihoyo.com",
        path = "hyg",
        actId = "e202611241658231",
        signInBody = true,
    ),
}

/**
 * 界面上的米游社游戏清单。
 *
 * 统一从枚举生成：以后加一款游戏只改 [MihoyoGame] 一处，
 * 详情页的开关行、添加平台页的副标题、FAQ 与预览文案都会自动跟上。
 */
internal fun mihoyoGameNames(separator: String = "/"): String =
    MihoyoGame.entries.joinToString(separator) { it.label }

/**
 * 米游社协议层。
 *
 * 登录走网页通行证拿 ltoken；社区打卡另需要 stoken，靠网页登录留下的
 * login_ticket 自动换，或让用户用米游社 App 扫码补一次。
 * 每天按绑定角色分别签原神、崩铁、绝区零、崩坏3、星布谷地，可再选社区打卡（酒馆）。
 *
 * 签到接口用 DS 签名（MD5），不含任何官方 native 签名。
 */
internal class MihoyoClient(
    private val http: PlatformHttp,
    private val deviceId: String,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {

    companion object {
        const val PASSPORT = "https://passport-api.mihoyo.com"
        const val API = "https://api-takumi.mihoyo.com"
        const val QR_APP_ID = "bll8iq97cem8"

        /** 米游社 BBS 社区接口：酒馆打卡（每天领米游币）走这套。 */
        const val BBS_API = "https://bbs-api.miyoushe.com"
        private const val BBS_SIGN_PATH = "/apihub/app/api/signIn"

        /** 原神频道的社区 id；酒馆就在这个频道。 */
        private const val BBS_GID = "2"

        /**
         * BBS 的 X6 salt。
         *
         * 来源：MihoyoBBSTools（MIT）与 MiyoQian（MIT，2026-12）一致；
         * 米游社改版时先核对这两个项目的最新常量。
         */
        private const val BBS_X6_SALT = "t0qEgfub6cvueAPgR5m9aQWWVciEer7v"
        private const val BBS_APP_VERSION = "2.106.2"
        private const val BBS_UA = "okhttp/4.9.3"

        private const val APP_VERSION = "2.70.1"
        private const val ROLE_SALT = "xV8v4Qu54lUKrEYFZkJhB8cuOh9Asafs"
        private const val QR_UA = "HYPContainer/1.3.3.182"
        private const val UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Version/4.0 Chrome/120.0.6099.230 Mobile Safari/537.36 " +
                "miHoYoBBS/2.36.1"

        /** 二维码已过期的 retcode。 */
        private val QR_EXPIRED = setOf(-106, -3501, -3505)

        private const val AUTH_EXPIRED = -100
        private const val AUTH_EXPIRED_2 = 10001
        private const val ALREADY_SIGNED = -5003

        /** BBS 打卡「今天已经签过」的另一个返回码。 */
        private const val BBS_ALREADY = 1008
        private const val BBS_CAPTCHA = 1034
    }

    /** 米游社会话失效：交给上层标记重登。 */
    private class SessionExpired : Exception()

    /** 生成二维码：返回二维码内容与 ticket。 */
    fun generateQr(): Pair<String, String> {
        val json = postQr("/account/ma-cn-passport/app/createQRLogin", "{}")
        val data = json.optJSONObject("data") ?: throw IllegalStateException("二维码接口返回不完整")
        val url = data.optString("url")
        val ticket = data.optString("ticket")
        if (url.isBlank() || ticket.isBlank()) throw IllegalStateException("二维码接口返回不完整")
        return url to ticket
    }

    /** 轮询扫码状态；确认后把 stoken 换成 ltoken 并拼出完整 Cookie。 */
    fun pollQr(ticket: String): QrState {
        val json = runCatching {
            postQr(
                "/account/ma-cn-passport/app/queryQRLoginStatus",
                JSONObject().put("ticket", ticket).toString(),
            )
        }.getOrElse {
            return QrState.Failed(it.message?.takeIf(String::isNotBlank) ?: "二维码状态查询失败")
        }
        val retcode = json.optInt("retcode", Int.MIN_VALUE)
        if (retcode in QR_EXPIRED) return QrState.Expired
        if (retcode != 0) {
            return QrState.Failed(json.optString("message").ifBlank { "扫码失败（$retcode）" })
        }
        val data = json.optJSONObject("data") ?: return QrState.Failed("二维码状态不完整")
        return when (data.optString("status").ifBlank { data.optString("stat") }) {
            "Init", "Created" -> QrState.Waiting
            "Scanned" -> QrState.Scanned
            "Confirmed" -> {
                var stoken = ""
                var ltoken = ""
                var cookieToken = ""
                val tokens = data.optJSONArray("tokens")
                if (tokens != null) {
                    for (index in 0 until tokens.length()) {
                        val item = tokens.optJSONObject(index) ?: continue
                        val token = item.optString("token")
                        if (token.isBlank()) continue
                        when (item.optInt("token_type")) {
                            1 -> stoken = token
                            2 -> ltoken = token
                            4 -> cookieToken = token
                        }
                    }
                }
                val user = data.optJSONObject("user_info")
                val mid = user?.optString("mid").orEmpty()
                val aid = user?.optString("aid").orEmpty()
                if (stoken.isBlank() || mid.isBlank() || aid.isBlank()) {
                    QrState.Failed("扫码已确认，但没有拿到完整凭据")
                } else {
                    val cookies = if (ltoken.isNotBlank()) {
                        cookieOf(stoken, ltoken, cookieToken, mid, aid)
                    } else {
                        enrich(stoken, mid, aid)
                    }
                    if (cookies == null) {
                        QrState.Failed("扫码已确认，但读取 ltoken 失败，请再扫一次")
                    } else {
                        QrState.Success(
                            PlatformAuth(
                                cookies = cookies,
                                accountId = aid,
                                displayName = user?.optString("nickname")?.takeIf { it.isNotBlank() },
                            ),
                        )
                    }
                }
            }
            else -> QrState.Failed("米游社返回了未知的扫码状态")
        }
    }

    /**
     * 轮询扫码状态，只取社区打卡需要的 stoken。
     *
     * 米游社的 App 扫码现在只发 token_type=1 的 stoken；换 ltoken 的接口已经下线，
     * 所以这里不再要求 ltoken——游戏签到继续用网页登录那一套。
     */
    fun pollQrForStoken(ticket: String): QrState {
        val json = runCatching {
            postQr(
                "/account/ma-cn-passport/app/queryQRLoginStatus",
                JSONObject().put("ticket", ticket).toString(),
            )
        }.getOrElse {
            return QrState.Failed(it.message?.takeIf(String::isNotBlank) ?: "二维码状态查询失败")
        }
        val retcode = json.optInt("retcode", Int.MIN_VALUE)
        if (retcode in QR_EXPIRED) return QrState.Expired
        if (retcode != 0) {
            return QrState.Failed(json.optString("message").ifBlank { "扫码失败（$retcode）" })
        }
        val data = json.optJSONObject("data") ?: return QrState.Failed("二维码状态不完整")
        return when (data.optString("status").ifBlank { data.optString("stat") }) {
            "Init", "Created" -> QrState.Waiting
            "Scanned" -> QrState.Scanned
            "Confirmed" -> {
                var stoken = ""
                val tokens = data.optJSONArray("tokens")
                if (tokens != null) {
                    for (index in 0 until tokens.length()) {
                        val item = tokens.optJSONObject(index) ?: continue
                        val token = item.optString("token")
                        if (token.isBlank()) continue
                        if (item.optInt("token_type") == 1) stoken = token
                    }
                }
                val user = data.optJSONObject("user_info")
                val mid = user?.optString("mid").orEmpty()
                val aid = user?.optString("aid").orEmpty()
                if (stoken.isBlank() || mid.isBlank() || aid.isBlank()) {
                    QrState.Failed("扫码已确认，但没有拿到社区凭据")
                } else {
                    QrState.Success(
                        PlatformAuth(
                            cookies = linkedMapOf(
                                "stoken" to stoken,
                                "stoken_v2" to stoken,
                                "mid" to mid,
                                "stuid" to aid,
                                "account_id" to aid,
                                "account_id_v2" to aid,
                            ),
                            accountId = aid,
                            displayName = user?.optString("nickname")?.takeIf { it.isNotBlank() },
                        ),
                    )
                }
            }
            else -> QrState.Failed("米游社返回了未知的扫码状态")
        }
    }

    /** 用 stoken 换 cookie_token 和 ltoken，凑齐签到需要的字段。 */
    private fun enrich(stoken: String, mid: String, aid: String): Map<String, String>? {
        val headers = mapOf(
            // 官方新版 Hyperion 客户端头；缺这些会返回 -464/1002，换不出 ltoken
            "User-Agent" to "Hyperion/275 CFNetwork/1402.0.8 Darwin/22.2.0",
            "Accept" to "application/json",
            "x-rpc-client_type" to "1",
            "x-rpc-device_id" to deviceId,
            "x-rpc-game_biz" to "bbs_cn",
            "x-rpc-app_version" to "2.63.1",
        )
        val cookieToken = runCatching {
            http.get(
                "$PASSPORT/account/auth/api/getCookieAccountInfoBySToken",
                cookies = mapOf("mid" to mid, "stoken" to stoken, "stuid" to aid),
                headers = headers,
            )
        }.getOrNull()?.let { JSONObject(it) }
            ?.takeIf { it.optInt("retcode", -1) == 0 }
            ?.optJSONObject("data")
            ?.optString("cookie_token")
            ?.takeIf { it.isNotBlank() }
        val ltoken = runCatching {
            http.get(
                "$PASSPORT/account/auth/api/getLTokenBySToken",
                cookies = mapOf("mid" to mid, "stoken" to stoken, "stuid" to aid),
                headers = headers,
            )
        }.getOrNull()?.let { JSONObject(it) }
            ?.takeIf { it.optInt("retcode", -1) == 0 }
            ?.optJSONObject("data")
            ?.optString("ltoken")
            ?.takeIf { it.isNotBlank() }
        if (ltoken.isNullOrBlank()) return null
        return cookieOf(stoken, ltoken, cookieToken.orEmpty(), mid, aid)
    }

    private fun cookieOf(
        stoken: String,
        ltoken: String,
        cookieToken: String,
        mid: String,
        aid: String,
    ): Map<String, String> = linkedMapOf(
        "stoken" to stoken,
        "stoken_v2" to stoken,
        "mid" to mid,
        "stuid" to aid,
        "account_id" to aid,
        "account_id_v2" to aid,
        "ltoken" to ltoken,
        "ltoken_v2" to ltoken,
        "ltuid" to aid,
        "ltmid_v2" to mid,
    ).apply {
        if (cookieToken.isNotBlank()) {
            put("cookie_token", cookieToken)
            put("cookie_token_v2", cookieToken)
        }
    }

    /* ------------------------------------------------------------ 社区打卡 */

    /** 社区打卡结果：只影响 bbs 任务，不会把整个米游社账号标成过期。 */
    sealed interface BbsOutcome {
        data class Success(val already: Boolean, val points: Long = 0L) : BbsOutcome
        data object NeedCredentials : BbsOutcome
        data class Failed(
            val message: String,
            val kind: FailureKind = FailureKind.OTHER,
        ) : BbsOutcome
    }

    /** 原神·酒馆打卡，每天一次，奖励米游币。 */
    fun communitySignIn(cookies: Map<String, String>): BbsOutcome {
        val stoken = (cookies["stoken"] ?: cookies["stoken_v2"]).orEmpty()
        if (stoken.isBlank()) return BbsOutcome.NeedCredentials
        val stuid = listOf("stuid", "account_id", "account_id_v2", "ltuid", "ltuid_v2")
            .firstNotNullOfOrNull { key -> cookies[key]?.takeIf { it.isNotBlank() } }
            ?: return BbsOutcome.NeedCredentials
        val mid = listOf("mid", "ltmid_v2", "account_mid_v2")
            .firstNotNullOfOrNull { key -> cookies[key]?.takeIf { it.isNotBlank() } }
        // v2 stoken 必须和 mid 一起用
        if (stoken.startsWith("v2_") && mid.isNullOrBlank()) return BbsOutcome.NeedCredentials

        val body = JSONObject().put("gids", BBS_GID).toString()
        val cookieHeader = buildString {
            append("stuid=").append(stuid).append("; stoken=").append(stoken)
            if (!mid.isNullOrBlank()) append("; mid=").append(mid)
        }
        val text = try {
            http.postJson(
                "$BBS_API$BBS_SIGN_PATH",
                body,
                headers = bbsHeaders(cookieHeader, body),
            )
        } catch (e: HeyboxHttpException) {
            return when (e.status) {
                401, 403 -> BbsOutcome.Failed("社区凭据失效，请重新扫码", FailureKind.SESSION)
                in 500..599 -> BbsOutcome.Failed("社区服务异常（HTTP ${e.status}）", FailureKind.SERVER)
                else -> BbsOutcome.Failed("社区打卡失败（HTTP ${e.status}）")
            }
        } catch (e: IOException) {
            return BbsOutcome.Failed("社区打卡网络异常：${e.message}", FailureKind.NETWORK)
        } catch (e: Exception) {
            return BbsOutcome.Failed(e.message?.takeIf(String::isNotBlank) ?: "社区打卡失败")
        }

        val json = runCatching { JSONObject(text) }.getOrNull()
            ?: return BbsOutcome.Failed("社区接口返回了无法解析的内容")
        return when (val code = json.optInt("retcode", Int.MIN_VALUE)) {
            0 -> BbsOutcome.Success(
                already = false,
                points = json.optJSONObject("data")?.optLong("points", 0L) ?: 0L,
            )
            ALREADY_SIGNED, BBS_ALREADY -> BbsOutcome.Success(already = true)
            // 1034 是米游社对社区打卡的风控人机验证，不是掉登录：重新扫码和连续重试都没用，
            // 去官方 App 手动完成一次社区打卡并过掉弹窗验证，原凭据才会恢复。
            BBS_CAPTCHA -> BbsOutcome.Failed("需要人机验证，去米游社 App 手动打卡一次", FailureKind.CAPTCHA)
            AUTH_EXPIRED, AUTH_EXPIRED_2 ->
                BbsOutcome.Failed("社区凭据失效，请重新扫码", FailureKind.SESSION)
            else -> BbsOutcome.Failed(
                json.optString("message").takeIf { it.isNotBlank() } ?: "社区打卡失败（$code）",
            )
        }
    }

    /**
     * 用网页登录留下的 login_ticket 换 stoken。
     *
     * 换不到（没有票据、接口下线、返回里没有 stoken）就返回 null，界面会落到扫码。
     */
    fun exchangeStokenByLoginTicket(cookies: Map<String, String>): Map<String, String>? {
        val ticket = (cookies["login_ticket"] ?: cookies["login_ticket_v2"])
            ?.takeIf { it.isNotBlank() } ?: return null
        val uid = listOf("ltuid", "ltuid_v2", "account_id", "account_id_v2", "stuid")
            .firstNotNullOfOrNull { key -> cookies[key]?.takeIf { it.isNotBlank() } } ?: return null
        val query = PlatformHttp.encodeForm(
            linkedMapOf(
                "login_ticket" to ticket,
                "token_types" to "3",
                "uid" to uid,
            ),
        )
        val text = try {
            http.get(
                "$API/auth/api/getMultiTokenByLoginTicket?$query",
                headers = mapOf(
                    "User-Agent" to UA,
                    "Accept" to "application/json",
                    "x-rpc-app_version" to APP_VERSION,
                    "x-rpc-client_type" to "5",
                    "x-rpc-device_id" to deviceId,
                ),
            )
        } catch (e: Exception) {
            return null
        }
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (json.optInt("retcode", -1) != 0) return null
        val list = json.optJSONObject("data")?.optJSONArray("list") ?: return null
        var stoken = ""
        for (index in 0 until list.length()) {
            val item = list.optJSONObject(index) ?: continue
            if (item.optString("name").equals("stoken", ignoreCase = true)) {
                stoken = item.optString("token")
                if (stoken.isNotBlank()) break
            }
        }
        if (stoken.isBlank()) return null
        val mid = listOf("mid", "ltmid_v2", "account_mid_v2")
            .firstNotNullOfOrNull { key -> cookies[key]?.takeIf { it.isNotBlank() } }
        if (stoken.startsWith("v2_") && mid.isNullOrBlank()) return null
        return buildMap {
            put("stoken", stoken)
            put("stoken_v2", stoken)
            if (!mid.isNullOrBlank()) put("mid", mid)
        }
    }

    /** BBS 客户端头；不要带 x-rpc-signgame，那是游戏 luna 接口的。 */
    private fun bbsHeaders(cookie: String, body: String): Map<String, String> = mapOf(
        "Cookie" to cookie,
        "DS" to dsWithSalt(BBS_X6_SALT, body, ""),
        "User-Agent" to BBS_UA,
        "Content-Type" to "application/json; charset=UTF-8",
        "Referer" to "https://app.mihoyo.com",
        "Origin" to "https://app.mihoyo.com",
        "x-rpc-app_version" to BBS_APP_VERSION,
        "x-rpc-client_type" to "2",
        "x-rpc-device_id" to deviceId,
        "x-rpc-verify_key" to QR_APP_ID,
        "x-rpc-device_model" to "Mi 6",
        "x-rpc-device_name" to "Xiaomi MI 6",
        "x-rpc-channel" to "miyousheluodi",
        "x-rpc-sys_version" to "12",
        "x-rpc-csm_source" to "home",
        "x-rpc-h265_supported" to "1",
    )

    /* ------------------------------------------------------------ 日常 */

    /** 跑一次日常：按开关逐个游戏签所有绑定角色。 */
    fun runDaily(
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit,
    ): PlatformRunResult {
        val cookie = normalizeCookies(cookies)
        val games = MihoyoGame.entries.filter { it.id in options.games }
        if (games.isEmpty() && !options.bbsSign) {
            return PlatformRunResult.failure("没有选择要签到的游戏")
        }
        var roles = 0
        var done = 0
        var anySuccess = false
        var networkError: IOException? = null
        var bbsErrorKind: FailureKind? = null
        val states = linkedMapOf<String, String>()
        val parts = mutableListOf<String>()
        val rewards = linkedMapOf<String, Long>()

        for (game in games) {
            onStage("正在读取${game.label}角色…")
            val bound = try {
                fetchRoles(game, cookie)
            } catch (e: SessionExpired) {
                return sessionExpired()
            } catch (e: IOException) {
                networkError = e
                states[game.id] = "failed"
                parts += "${game.label} 失败"
                continue
            } catch (e: Exception) {
                states[game.id] = "failed"
                parts += "${game.label} 失败"
                continue
            }
            if (bound.isEmpty()) {
                states[game.id] = "none"
                parts += "${game.label} 无角色"
                continue
            }
            roles += bound.size
            var gameDone = 0
            var gameFailed = 0
            for (role in bound) {
                try {
                    when (signRole(role, cookie)) {
                        SignState.SIGNED, SignState.ALREADY -> {
                            gameDone++
                            done++
                        }
                        SignState.FAILED -> gameFailed++
                    }
                } catch (e: SessionExpired) {
                    return sessionExpired()
                } catch (e: IOException) {
                    networkError = e
                    gameFailed++
                } catch (e: Exception) {
                    gameFailed++
                }
                // 角色之间隔一下，别把米游社接口打成高频
                sleep(800L)
            }
            states[game.id] = when {
                gameDone > 0 && gameFailed == 0 -> "finish"
                gameDone > 0 -> "finish"
                else -> "failed"
            }
            if (gameDone > 0) {
                anySuccess = true
                parts += "${game.label} $gameDone/${bound.size}"
            } else {
                parts += "${game.label} 失败"
            }
        }

        // 社区打卡是账号级任务，和游戏角色无关；失败也只算这一项失败，
        // 不把整个米游社账号标成登录过期。
        if (options.bbsSign) {
            onStage("正在社区打卡…")
            when (val outcome = communitySignIn(cookie)) {
                is BbsOutcome.Success -> {
                    anySuccess = true
                    states["bbs"] = "finish"
                    rewards["bbs"] = 1L
                    if (outcome.points > 0) rewards["bbs_points"] = outcome.points
                    parts += when {
                        outcome.already -> "社区打卡 今日已打卡"
                        outcome.points > 0 -> "社区打卡 成功（米游币 +${outcome.points}）"
                        else -> "社区打卡 成功"
                    }
                }
                is BbsOutcome.NeedCredentials -> {
                    states["bbs"] = "waiting"
                    parts += "社区打卡 需扫码补全"
                    bbsErrorKind = FailureKind.SESSION
                }
                is BbsOutcome.Failed -> {
                    states["bbs"] = "executed"
                    parts += "社区打卡 失败：${outcome.message}"
                    bbsErrorKind = outcome.kind
                }
            }
        }

        if (anySuccess) {
            if (games.isNotEmpty()) {
                rewards["signed"] = done.toLong()
                rewards["roles"] = roles.toLong()
            }
            return PlatformRunResult(
                success = true,
                summary = parts.joinToString(" · ").take(200),
                tasks = states,
                rewards = rewards,
                // 有的游戏签上了、有的被断网打断：整次算成功，但要补跑一次把剩下的补上
                networkIncomplete = networkError != null,
            )
        }

        val kind = when {
            networkError != null -> FailureKind.NETWORK
            bbsErrorKind != null -> bbsErrorKind
            else -> FailureKind.OTHER
        }
        val message = if (games.isNotEmpty() && roles == 0 && !options.bbsSign) {
            "没有找到绑定角色，先在米游社绑定游戏角色"
        } else {
            "签到失败：" + parts.joinToString(" · ")
        }
        return PlatformRunResult.failure(message, kind)
    }

    private fun sessionExpired() = PlatformRunResult.failure(
        "登录已过期，请重新扫码",
        FailureKind.SESSION,
        sessionExpired = true,
    )

    /** 网页登录给的是 v2 字段，签到接口仍认老字段名，这里统一补齐。 */
    private fun normalizeCookies(cookies: Map<String, String>): Map<String, String> {
        val out = linkedMapOf<String, String>()
        cookies.forEach { (key, value) -> if (value.isNotBlank()) out[key] = value }
        val ltoken = cookies["ltoken"] ?: cookies["ltoken_v2"]
        if (!ltoken.isNullOrBlank()) {
            out["ltoken"] = ltoken
            out["ltoken_v2"] = ltoken
        }
        // 社区打卡用的 stoken 是另一套凭据；网页登录通常没有，扫码补全后才有
        val stoken = cookies["stoken"] ?: cookies["stoken_v2"]
        if (!stoken.isNullOrBlank()) {
            out["stoken"] = stoken
            out["stoken_v2"] = stoken
        }
        val ltuid = listOf("ltuid", "ltuid_v2", "account_id", "account_id_v2", "stuid")
            .firstNotNullOfOrNull { key -> cookies[key]?.takeIf { it.isNotBlank() } }
        if (ltuid != null) {
            out["ltuid"] = ltuid
            out["ltuid_v2"] = ltuid
            if (out["account_id"].isNullOrBlank()) out["account_id"] = ltuid
            if (out["account_id_v2"].isNullOrBlank()) out["account_id_v2"] = ltuid
            if (out["stuid"].isNullOrBlank()) out["stuid"] = ltuid
        }
        val mid = listOf("mid", "ltmid_v2", "account_mid_v2")
            .firstNotNullOfOrNull { key -> cookies[key]?.takeIf { it.isNotBlank() } }
        if (mid != null) {
            out["mid"] = mid
            out["ltmid_v2"] = mid
        }
        return out
    }

    /** 读某个游戏下所有绑定角色。 */
    private fun fetchRoles(game: MihoyoGame, cookies: Map<String, String>): List<MihoyoRole> {
        val query = "game_biz=${game.biz}"
        val text = http.get(
            "$API/binding/api/getUserGameRolesByCookie?$query",
            cookies = cookies,
            headers = gameHeaders(game, cookies, "", query),
        )
        val json = JSONObject(text)
        checkAuth(json)
        if (json.optInt("retcode", -1) != 0) {
            throw IllegalStateException(json.optString("message").ifBlank { "读取角色失败" })
        }
        val list = json.optJSONObject("data")?.optJSONArray("list") ?: return emptyList()
        return buildList {
            for (index in 0 until list.length()) {
                val role = list.optJSONObject(index) ?: continue
                if (role.optString("game_biz") != game.biz) continue
                val uid = role.optString("game_uid").takeIf { it.isNotBlank() } ?: continue
                val region = role.optString("region").takeIf { it.isNotBlank() } ?: continue
                add(
                    MihoyoRole(
                        game = game,
                        uid = uid,
                        region = region,
                        nickname = role.optString("nickname"),
                    ),
                )
            }
        }
    }

    /** 只读登录态探测：原神的绑定角色接口会先过 checkAuth。 */
    internal fun probeSession(cookies: Map<String, String>): SessionProbeResult =
        try {
            fetchRoles(MihoyoGame.GENSHIN, cookies)
            SessionProbeResult.Ok()
        } catch (e: SessionExpired) {
            SessionProbeResult.Expired(e.message ?: "米游社登录已过期")
        }

    private enum class SignState { SIGNED, ALREADY, FAILED }

    /** 签一个角色：先看 info 的 is_sign，没签再提交。 */
    private fun signRole(role: MihoyoRole, cookies: Map<String, String>): SignState {
        val game = role.game
        val query = "act_id=${game.actId}&lang=zh-cn&region=${role.region}&uid=${role.uid}"
        val info = JSONObject(
            http.get(
                "${game.host}/event/luna/${game.path}/info?$query",
                cookies = cookies,
                headers = gameHeaders(game, cookies, "", query),
            ),
        )
        checkAuth(info)
        if (info.optInt("retcode", -1) != 0) {
            if (info.optInt("retcode", 0) == ALREADY_SIGNED) return SignState.ALREADY
            throw IllegalStateException(info.optString("message").ifBlank { "读取签到状态失败" })
        }
        if (info.optJSONObject("data")?.optBoolean("is_sign") == true) return SignState.ALREADY

        val body = if (game.signInBody) {
            JSONObject().apply {
                put("act_id", game.actId)
                put("region", role.region)
                put("uid", role.uid)
            }.toString()
        } else {
            "{}"
        }
        val url = if (game.signInBody) {
            "${game.host}/event/luna/${game.path}/sign"
        } else {
            "${game.host}/event/luna/${game.path}/sign?$query"
        }
        val signed = JSONObject(
            http.postJson(
                url,
                body,
                cookies = cookies,
                headers = gameHeaders(game, cookies, body, if (game.signInBody) "" else query),
            ),
        )
        checkAuth(signed)
        return when (val code = signed.optInt("retcode", -1)) {
            0 -> SignState.SIGNED
            ALREADY_SIGNED -> SignState.ALREADY
            else -> {
                if (isRisk(signed)) throw IllegalStateException("米游社要求人机验证")
                throw IllegalStateException(signed.optString("message").ifBlank { "签到失败（$code）" })
            }
        }
    }

    private fun checkAuth(json: JSONObject) {
        val code = json.optInt("retcode", Int.MIN_VALUE)
        if (code == AUTH_EXPIRED || code == AUTH_EXPIRED_2) throw SessionExpired()
    }

    private fun isRisk(json: JSONObject): Boolean {
        val risk = json.opt("risk_code") ?: json.optJSONObject("data")?.opt("risk_code")
        if (risk != null && risk.toString() != "0" && risk.toString().isNotBlank()) return true
        val message = json.optString("message").lowercase()
        return listOf("captcha", "geetest", "verification", "risk", "验证", "风控").any(message::contains)
    }

    private fun postQr(path: String, body: String): JSONObject {
        val text = http.postJson(
            "$PASSPORT$path",
            body,
            headers = mapOf(
                "Accept" to "application/json, text/plain, */*",
                "User-Agent" to QR_UA,
                "x-rpc-app_id" to QR_APP_ID,
                "x-rpc-client_type" to "3",
                "x-rpc-device_id" to deviceId,
            ),
        )
        return JSONObject(text)
    }

    /** 游戏接口统一头 + DS 签名。 */
    private fun gameHeaders(
        game: MihoyoGame,
        cookies: Map<String, String>,
        body: String,
        query: String,
    ): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Accept" to "application/json",
        "x-rpc-app_version" to APP_VERSION,
        "x-rpc-client_type" to "5",
        "x-rpc-sys_version" to "12",
        "x-rpc-platform" to "android",
        "x-rpc-channel" to "miyousheluodi",
        "x-rpc-signgame" to game.signGame,
        "x-rpc-device_id" to deviceId,
        "x-rpc-device_name" to "Android",
        "x-rpc-device_model" to "Android",
        "Origin" to "https://app.mihoyo.com",
        "Referer" to "https://app.mihoyo.com/",
        "X-Requested-With" to "com.mihoyo.hyperion",
        "DS" to ds(body, query),
    )

    /** miHoYo 的 DS：md5(salt=..&t=..&r=..&b=body&q=排序后的 query)。 */
    private fun ds(body: String, query: String): String = dsWithSalt(ROLE_SALT, body, query)

    /** 游戏 luna 和 BBS 社区用的 salt 不同，签名骨架一样。 */
    private fun dsWithSalt(salt: String, body: String, query: String): String {
        val t = System.currentTimeMillis() / 1000
        val r = Random.nextInt(100000, 200001)
        val q = query.split('&')
            .filter { it.isNotBlank() }
            .sorted()
            .joinToString("&")
        val digest = MessageDigest.getInstance("MD5")
            .digest("salt=$salt&t=$t&r=$r&b=$body&q=$q".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return "$t,$r,$digest"
    }
}
