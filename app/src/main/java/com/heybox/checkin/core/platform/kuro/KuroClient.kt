package com.heybox.checkin.core.platform.kuro

import com.heybox.checkin.core.platform.PlatformAuth
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** 库街区发短信的结果。 */
internal sealed interface KuroSmsResult {
    data object Sent : KuroSmsResult
    data object NeedCaptcha : KuroSmsResult
    data class Failed(val message: String) : KuroSmsResult
}

internal sealed interface KuroLoginResult {
    data class Success(val auth: PlatformAuth) : KuroLoginResult
    data class Failed(val message: String) : KuroLoginResult
}

/**
 * 库街区（鸣潮）协议层。
 *
 * 登录态来自网页版 localStorage 的 auth_token，接口统一带 `source: h5`；
 * 签到是鸣潮的月度活动：先 init 看 isSigIn，再按月提交 signInV2。
 *
 * 参考 browser-checkin（MIT）的网页端流程，不做 App 端签名。
 */
internal class KuroClient(private val http: PlatformHttp) {

    companion object {
        const val API = "https://api.kurobbs.com"
        const val GAME_ID = "3"

        private const val UA =
            "Mozilla/5.0 (Linux; Android 13; 2211133C Build/TKQ1.220905.001; wv) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 " +
                "Chrome/114.0.5735.131 Mobile Safari/537.36 Kuro/1.0.9 KuroGameBox/1.0.9"

        private const val LOGIN_EXPIRED = 220
        private const val LOGIN_EXPIRED_2 = 230
        private const val ALREADY = 1511
        private const val ACTIVITY_EXPIRED = 1505
    }

    private class SessionExpired : Exception()

    /** H5 短信验证码登录：第一步发码。 */
    fun sendSms(phone: String): KuroSmsResult {
        val json = try {
            postForm(
                "/user/getSmsCodeForH5",
                mapOf("mobile" to phone, "geeTestData" to ""),
                authHeaders(),
            )
        } catch (e: Exception) {
            return KuroSmsResult.Failed(e.message?.takeIf(String::isNotBlank) ?: "发送验证码失败")
        }
        if (json.optInt("code", -1) != 200 || !json.optBoolean("success", true)) {
            return KuroSmsResult.Failed(json.optString("msg").ifBlank { "发送验证码失败" })
        }
        if (json.optJSONObject("data")?.optBoolean("geeTest") == true) {
            return KuroSmsResult.NeedCaptcha
        }
        return KuroSmsResult.Sent
    }

    /** H5 短信验证码登录：第二步换 token。 */
    fun login(phone: String, code: String): KuroLoginResult {
        val json = try {
            postForm(
                "/user/loginForH5",
                mapOf("mobile" to phone, "code" to code),
                authHeaders(),
            )
        } catch (e: Exception) {
            return KuroLoginResult.Failed(e.message?.takeIf(String::isNotBlank) ?: "登录失败")
        }
        if (json.optInt("code", -1) != 200 || !json.optBoolean("success", true)) {
            return KuroLoginResult.Failed(json.optString("msg").ifBlank { "验证码不正确或已过期" })
        }
        val data = json.optJSONObject("data") ?: return KuroLoginResult.Failed("登录返回不完整")
        val token = data.optString("token")
        if (token.isBlank()) return KuroLoginResult.Failed("库街区没有返回登录令牌")
        val userId = data.optString("userId")
        val cookies = buildMap {
            put("token", token)
            if (userId.isNotBlank()) put("user_id", userId)
            // 网页端会用这两个头；没有真实值时带上随机 distinct_id，不伪造 devcode
            put("distinct_id", UUID.randomUUID().toString())
        }
        return KuroLoginResult.Success(
            PlatformAuth(
                cookies = cookies,
                accountId = userId.ifBlank {
                    MessageDigest.getInstance("MD5")
                        .digest(token.toByteArray(Charsets.UTF_8))
                        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                        .take(16)
                },
                displayName = data.optString("userName").takeIf { it.isNotBlank() },
            ),
        )
    }

    fun runDaily(
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit,
    ): PlatformRunResult {
        val token = cookies["token"].orEmpty()
        if (token.isBlank()) {
            return sessionExpired()
        }
        val devCode = cookies["devcode"].orEmpty()
        val distinct = cookies["distinct_id"].orEmpty()

        onStage("正在读取鸣潮角色…")
        val rolesJson = try {
            post("/gamer/role/list", mapOf("gameId" to GAME_ID), token, devCode, distinct)
        } catch (e: SessionExpired) {
            return sessionExpired()
        } catch (e: IOException) {
            return PlatformRunResult.failure("读取鸣潮角色失败：${e.message}", FailureKind.NETWORK)
        } catch (e: Exception) {
            return PlatformRunResult.failure(e.message?.takeIf(String::isNotBlank) ?: "读取鸣潮角色失败")
        }
        try {
            checkCode(rolesJson)
        } catch (e: SessionExpired) {
            return sessionExpired()
        }
        val roles = rolesJson.optJSONArray("data") ?: rolesJson.optJSONObject("data")?.optJSONArray("data")
        val role = buildList {
            if (roles != null) {
                for (index in 0 until roles.length()) {
                    val item = roles.optJSONObject(index) ?: continue
                    if (item.optString("gameId").let { it.isNotBlank() && it != GAME_ID }) continue
                    add(item)
                }
            }
        }.let { list -> list.firstOrNull { it.optBoolean("isDefault") } ?: list.firstOrNull() }
        val serverId = role?.optString("serverId").orEmpty()
        val roleId = role?.optString("roleId").orEmpty()
        val userId = role?.optString("userId").takeIf { !it.isNullOrBlank() }
            ?: cookies["user_id"].orEmpty()
        if (serverId.isBlank() || roleId.isBlank() || userId.isBlank()) {
            return PlatformRunResult.failure("没有找到已绑定的鸣潮角色，先在库街区绑定角色")
        }

        val base = mapOf(
            "gameId" to GAME_ID,
            "serverId" to serverId,
            "roleId" to roleId,
            "userId" to userId,
        )
        onStage("正在检查签到状态…")
        val before = try {
            post("/encourage/signIn/initSignInV2", base, token, devCode, distinct)
        } catch (e: SessionExpired) {
            return sessionExpired()
        } catch (e: IOException) {
            return PlatformRunResult.failure("检查签到状态失败：${e.message}", FailureKind.NETWORK)
        } catch (e: Exception) {
            return PlatformRunResult.failure(e.message?.takeIf(String::isNotBlank) ?: "检查签到状态失败")
        }
        try {
            checkCode(before)
        } catch (e: SessionExpired) {
            return sessionExpired()
        }
        val info = before.optJSONObject("data")
        if (info?.optBoolean("isSigIn") == true) {
            return PlatformRunResult(
                success = true,
                summary = "鸣潮 今日已签到",
                tasks = mapOf("wuthering" to "finish"),
                rewards = mapOf("signed" to 1L),
            )
        }
        if (info == null || !info.has("isSigIn")) {
            return PlatformRunResult.failure("库街区没有返回签到状态，稍后再试")
        }

        val month = monthOf(info)
        onStage("正在签到…")
        val signed = try {
            post(
                "/encourage/signIn/v2",
                base + ("reqMonth" to month),
                token,
                devCode,
                distinct,
            )
        } catch (e: SessionExpired) {
            return sessionExpired()
        } catch (e: IOException) {
            return PlatformRunResult.failure("签到失败：${e.message}", FailureKind.NETWORK)
        } catch (e: Exception) {
            return PlatformRunResult.failure(e.message?.takeIf(String::isNotBlank) ?: "签到失败")
        }
        val code = signed.optInt("code", -1)
        if (code == ALREADY) {
            return PlatformRunResult(
                success = true,
                summary = "鸣潮 今日已签到",
                tasks = mapOf("wuthering" to "finish"),
                rewards = mapOf("signed" to 1L),
            )
        }
        try {
            checkCode(signed)
        } catch (e: SessionExpired) {
            return sessionExpired()
        }
        val today = signed.optJSONObject("data")?.optJSONObject("todayList")
        val goods = today?.optLong("goodsNum", 0L) ?: 0L
        return PlatformRunResult(
            success = true,
            summary = if (goods > 0) "鸣潮 星声 ×$goods" else "鸣潮 签到成功",
            tasks = mapOf("wuthering" to "finish"),
            rewards = buildMap {
                put("signed", 1L)
                if (goods > 0) put("goods", goods)
            },
        )
    }

    /** 统一错误码：登录失效、活动过期、风控分别给出可读结果。 */
    private fun checkCode(json: JSONObject) {
        val code = json.optInt("code", -1)
        if (code == LOGIN_EXPIRED || code == LOGIN_EXPIRED_2) throw SessionExpired()
        if (code == 200 || code == 0) return
        val message = json.optString("msg").ifBlank { json.optString("message") }
        if (code == ACTIVITY_EXPIRED) throw IllegalStateException("本月签到活动已结束")
        if (listOf("验证码", "人机验证", "安全验证", "频繁", "风控").any(message::contains)) {
            throw IllegalStateException("库街区要求人工验证：$message")
        }
        throw IllegalStateException(message.ifBlank { "库街区返回 code $code" })
    }

    private fun post(
        path: String,
        form: Map<String, String>,
        token: String,
        devCode: String,
        distinct: String,
    ): JSONObject {
        val headers = buildMap {
            put("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
            put("token", token)
            put("source", "h5")
            put("User-Agent", UA)
            if (devCode.isNotBlank()) put("devCode", devCode)
            if (distinct.isNotBlank()) put("distinct_id", distinct)
        }
        return postForm(path, form, headers)
    }

    private fun postForm(path: String, form: Map<String, String>, headers: Map<String, String>): JSONObject =
        JSONObject(http.postForm("$API$path", form, headers = headers))

    private fun authHeaders(): Map<String, String> = mapOf(
        "Content-Type" to "application/x-www-form-urlencoded;charset=UTF-8",
        "source" to "h5",
        "User-Agent" to UA,
        "Referer" to "https://www.kurobbs.com/",
    )

    /** reqMonth 取活动开始/服务器时间的月份，格式 MM；取不到就用本机月份。 */
    private fun monthOf(info: JSONObject): String {
        for (key in listOf("eventStartTimes", "nowServerTimes")) {
            val raw = info.optString(key)
            val month = raw.drop(5).take(2)
            if (Regex("^(0[1-9]|1[0-2])$").matches(month)) return month
        }
        return LocalDate.now(ZoneId.of("Asia/Shanghai")).monthValue.toString().padStart(2, '0')
    }

    private fun sessionExpired() = PlatformRunResult.failure(
        "登录已过期，请在库街区网页重新登录",
        FailureKind.SESSION,
        sessionExpired = true,
    )
}
