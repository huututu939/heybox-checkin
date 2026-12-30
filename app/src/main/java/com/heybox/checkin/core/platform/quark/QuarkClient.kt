package com.heybox.checkin.core.platform.quark

import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.PlatformOptions
import org.json.JSONObject
import java.io.IOException

/**
 * 夸克网盘的每日签到。
 *
 * 凭据不是抓包来的，而是本地现算：拿票据、uid、昵称算出一组 wg 三元组，
 * 服务端认这套算法。算法见 [QuarkCrypto]，验证过程见 THIRD_PARTY_NOTICES.md。
 *
 * 只有一件事要做：每天签到领空间。奖励是容量（字节），界面上换算成 MB。
 */
internal class QuarkClient(private val http: PlatformHttp) {

    /** 签到状态与容量快照。 */
    private data class Info(
        val signedToday: Boolean,
        /** 今天签到能拿到的容量（字节）；已签过时是「今天这一档」的标称值。 */
        val dailyRewardBytes: Long,
        /** 账户总容量（字节），签到后会涨。 */
        val totalCapacityBytes: Long,
        /** 已用容量（字节）。 */
        val usedBytes: Long,
        /** 累计连签天数。 */
        val signDays: Int,
        /** 连签目标（天）。 */
        val signTarget: Int,
        val memberType: String,
    )

    private data class Credentials(
        val ticket: String,
        val uid: String,
        val nickname: String,
        val utdid: String,
    )

    fun runDaily(
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit = {},
    ): PlatformRunResult {
        val ticket = cookies[QuarkAuth.KEY_TICKET]?.takeIf { it.isNotBlank() }
        val uid = cookies[QuarkAuth.KEY_UID]?.takeIf { it.isNotBlank() }
        if (ticket == null || uid == null) {
            return PlatformRunResult.failure(
                "登录已过期，请重新登录",
                FailureKind.SESSION,
                sessionExpired = true,
            )
        }
        var creds = Credentials(
            ticket = ticket,
            uid = uid,
            nickname = cookies[QuarkAuth.KEY_NICKNAME].orEmpty(),
            utdid = cookies[QuarkAuth.KEY_UTDID]?.takeIf { it.isNotBlank() } ?: QuarkAuth.newUtdId(),
        )

        onStage("正在查今日签到状态…")
        return when (val first = fetchInfo(creds)) {
            is InfoResult.Ok -> finish(first.info, creds, onStage)
            is InfoResult.Failed -> {
                // 票据过期：先用 UOP 通道换一张新的，换不到才让用户重扫
                val renewed = renew(creds) ?: return first.result
                creds = renewed
                // 续期换到的新票据必须写回存储：旧票据可能已被作废，下次再用会直接掉登录
                val fresh = refreshedCookies(cookies, renewed)
                when (val second = fetchInfo(creds)) {
                    is InfoResult.Ok -> finish(second.info, creds, onStage, fresh)
                    is InfoResult.Failed -> second.result.copy(refreshedCookies = fresh)
                }
            }
        }
    }

    /** 续期后的完整 Cookie 表（写回时整份替换，别把其它字段丢了）。 */
    private fun refreshedCookies(base: Map<String, String>, creds: Credentials): Map<String, String> =
        base.toMutableMap().apply {
            put(QuarkAuth.KEY_TICKET, creds.ticket)
            put(QuarkAuth.KEY_UID, creds.uid)
            if (creds.nickname.isNotBlank()) put(QuarkAuth.KEY_NICKNAME, creds.nickname)
            put(QuarkAuth.KEY_UTDID, creds.utdid)
        }

    /** 查完状态之后：已签就收工，没签就签。 */
    private fun finish(
        info: Info,
        creds: Credentials,
        onStage: (String) -> Unit,
        refreshed: Map<String, String>? = null,
    ): PlatformRunResult {
        val rewards = linkedMapOf<String, Long>()
        rewards["signed"] = 1L
        val totalMb = toMb(info.totalCapacityBytes)
        if (totalMb > 0) rewards["capacity"] = totalMb

        if (info.signedToday) {
            if (info.signDays > 0) rewards["days"] = info.signDays.toLong()
            return PlatformRunResult(
                success = true,
                summary = buildString {
                    append("夸克网盘 今日已签到")
                    if (info.signDays > 0) append(" · 连续签到 ${info.signDays} 天")
                },
                tasks = mapOf("sign" to "finish"),
                rewards = rewards,
                balance = toMb(info.usedBytes).takeIf { it > 0 },
                refreshedCookies = refreshed,
            )
        }

        onStage("正在签到…")
        val signed = when (val outcome = sign(creds)) {
            is SignResult.Ok -> outcome
            is SignResult.Failed -> return outcome.result.copy(refreshedCookies = refreshed)
        }
        val rewardBytes = signed.rewardBytes

        val bonusMb = toMb(rewardBytes)
        if (bonusMb > 0) rewards["bonus"] = bonusMb

        // 签到后再查一次：总容量这时才涨，对账要的是签到后的快照
        val after = (fetchInfo(creds) as? InfoResult.Ok)?.info
        val capacityMb = toMb(after?.totalCapacityBytes ?: 0)
        if (capacityMb > 0) rewards["capacity"] = capacityMb

        val days = after?.signDays ?: info.signDays + 1
        if (days > 0) rewards["days"] = days.toLong()
        return PlatformRunResult(
            success = true,
            summary = buildString {
                append(
                    when {
                        bonusMb > 0 -> "夸克网盘签到成功 +$bonusMb MB"
                        // 服务端说今天已经签过：别把「本来就有」说成「刚签到的」
                        signed.alreadySigned -> "夸克网盘 今日已签到"
                        else -> "夸克网盘签到成功"
                    },
                )
                if (days > 0) append(" · 连续签到 $days 天")
            },
            tasks = mapOf("sign" to "finish"),
            rewards = rewards,
            balance = toMb(after?.usedBytes ?: info.usedBytes).takeIf { it > 0 },
            refreshedCookies = refreshed,
        )
    }

    private sealed interface InfoResult {
        data class Ok(val info: Info) : InfoResult
        data class Failed(val result: PlatformRunResult) : InfoResult
    }

    private sealed interface SignResult {
        /** [alreadySigned] 表示服务端说「今天已经签过了」，不是这次真的签到。 */
        data class Ok(val rewardBytes: Long, val alreadySigned: Boolean = false) : SignResult
        data class Failed(val result: PlatformRunResult) : SignResult
    }

    /** 查签到状态与容量。 */
    private fun fetchInfo(creds: Credentials): InfoResult {
        val body = try {
            http.get(driveUrl(GROWTH_INFO, creds), headers = driveHeaders())
        } catch (e: IOException) {
            return InfoResult.Failed(
                PlatformRunResult.failure("连不上夸克：${e.message ?: "网络异常"}", FailureKind.NETWORK),
            )
        } catch (e: HeyboxHttpException) {
            // 夸克的业务错误会用 4xx 带着响应体回来，真实业务码就在 body 里
            return InfoResult.Failed(failureOf(e.body, e.message, e.status))
        } catch (e: Exception) {
            return InfoResult.Failed(
                PlatformRunResult.failure("查询失败：${e.message ?: "网络异常"}", FailureKind.OTHER),
            )
        }
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return InfoResult.Failed(
                PlatformRunResult.failure("夸克的响应看不懂", FailureKind.SERVER),
            )
        val code = json.optInt("code", -1)
        if (code != 0) {
            return InfoResult.Failed(failureFor(code, json.optString("message")))
        }
        val data = json.optJSONObject("data")
        // 假成功：HTTP 200 + code 0，但 data 是空的（网页 Cookie 那条路就是这样）
        if (data == null) {
            return InfoResult.Failed(
                PlatformRunResult.failure("夸克没有返回账号数据，请重新登录", FailureKind.SESSION, sessionExpired = true),
            )
        }
        val capSign = data.optJSONObject("cap_sign")
        val growth = data.optJSONObject("cap_growth")
        return InfoResult.Ok(
            Info(
                signedToday = capSign?.optBoolean("sign_daily", false) ?: false,
                dailyRewardBytes = capSign?.optLong("sign_daily_reward", 0L) ?: 0L,
                totalCapacityBytes = data.optLong("total_capacity", 0L),
                usedBytes = data.optLong("use_capacity", 0L),
                signDays = growth?.optInt("cur_total_sign_day", 0) ?: 0,
                signTarget = capSign?.optInt("sign_target", 0) ?: 0,
                memberType = data.optString("member_type"),
            ),
        )
    }

    /** 执行签到。 */
    private fun sign(creds: Credentials): SignResult {
        val body = try {
            http.postJson(
                driveUrl(GROWTH_SIGN, creds),
                """{"sign_cyclic":true}""",
                headers = driveHeaders(),
            )
        } catch (e: IOException) {
            return SignResult.Failed(
                PlatformRunResult.failure("连不上夸克：${e.message ?: "网络异常"}", FailureKind.NETWORK),
            )
        } catch (e: HeyboxHttpException) {
            // 「今天已经签过」夸克回的是 HTTP 400 + code 44210，不是 200：
            // 真机实测踩过这个坑，所以 4xx 也要按业务码判，不能一律当失败。
            val json = runCatching { JSONObject(e.body) }.getOrNull()
            val code = json?.optInt("code", -1) ?: -1
            return when (code) {
                CODE_ALREADY_SIGNED -> SignResult.Ok(0L, alreadySigned = true)
                CODE_GUEST, CODE_UID_UNKNOWN -> SignResult.Failed(expiredResult())
                else -> SignResult.Failed(failureOf(e.body, e.message, e.status))
            }
        } catch (e: Exception) {
            return SignResult.Failed(
                PlatformRunResult.failure("签到失败：${e.message ?: "网络异常"}", FailureKind.OTHER),
            )
        }
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return SignResult.Failed(
                PlatformRunResult.failure("夸克的响应看不懂", FailureKind.SERVER),
            )
        val code = json.optInt("code", -1)
        // 44210 是「今天已经签过了」，按成功处理。
        // 这条是 HTTP 200 的分支，得跟 4xx 分支一样标 alreadySigned，
        // 否则明明是「今天已经签过」也会报成「刚签到」。
        if (code == CODE_ALREADY_SIGNED) return SignResult.Ok(0L, alreadySigned = true)
        if (code != 0) return SignResult.Failed(failureFor(code, json.optString("message")))
        val reward = json.optJSONObject("data")?.optLong("sign_daily_reward", 0L) ?: 0L
        return SignResult.Ok(reward)
    }

    /**
     * 票据续期。
     *
     * UOP 通道会用老票据换一张新票据；换不到就说明这个账号确实要重新扫了。
     */
    private fun renew(creds: Credentials): Credentials? {
        val info = runCatching {
            QuarkAuth(http).basicInfo(creds.ticket, creds.utdid)
        }.getOrNull() ?: return null
        if (info.serviceTicket == creds.ticket && info.uid == creds.uid) {
            // 没换到新票据：再问一次多半还是不行
            return null
        }
        return Credentials(
            ticket = info.serviceTicket,
            uid = info.uid,
            nickname = info.nickname.ifBlank { creds.nickname },
            utdid = creds.utdid,
        )
    }

    /** 登录态体检：只读一次签到状态；票据失效时尝试续期，续到了把新票据交给体检写回。 */
    fun probeSession(cookies: Map<String, String>): SessionProbeResult {
        val ticket = cookies[QuarkAuth.KEY_TICKET]?.takeIf { it.isNotBlank() }
        val uid = cookies[QuarkAuth.KEY_UID]?.takeIf { it.isNotBlank() }
        if (ticket == null || uid == null) {
            return SessionProbeResult.Expired("登录已过期")
        }
        var creds = Credentials(
            ticket = ticket,
            uid = uid,
            nickname = cookies[QuarkAuth.KEY_NICKNAME].orEmpty(),
            utdid = cookies[QuarkAuth.KEY_UTDID]?.takeIf { it.isNotBlank() } ?: QuarkAuth.newUtdId(),
        )
        var refreshed: Map<String, String>? = null
        var result = fetchInfo(creds)
        if (result is InfoResult.Failed && result.result.errorKind == FailureKind.SESSION) {
            // 与 runDaily 一致：票据过期先走 UOP 续期，不直接判死
            val renewed = renew(creds)
            if (renewed != null) {
                creds = renewed
                refreshed = refreshedCookies(cookies, renewed)
                result = fetchInfo(creds)
            }
        }
        return when (result) {
            is InfoResult.Ok -> SessionProbeResult.Ok(refreshedCookies = refreshed)
            is InfoResult.Failed -> {
                val error = result.result.errorKind
                if (error == FailureKind.SESSION) {
                    SessionProbeResult.Expired("登录已过期")
                } else {
                    SessionProbeResult.Unavailable(error ?: FailureKind.OTHER, result.result.summary)
                }
            }
        }
    }

    /** 登录过期：界面要给「重登」，不是「重试」。 */
    private fun expiredResult(): PlatformRunResult =
        PlatformRunResult.failure("登录已过期，请重新登录", FailureKind.SESSION, sessionExpired = true)

    /** 从非 2xx 的响应体里翻出业务码与说明；没有 JSON 业务码时按 HTTP 状态归类。 */
    private fun failureOf(body: String, fallback: String?, status: Int = -1): PlatformRunResult {
        val json = runCatching { JSONObject(body) }.getOrNull()
        val code = json?.optInt("code", -1) ?: -1
        val message = json?.optString("message").orEmpty()
        if (code == CODE_GUEST || code == CODE_UID_UNKNOWN) return expiredResult()
        if (code != 0 && code != -1) return failureFor(code, message.ifBlank { fallback.orEmpty() })
        return when {
            status == 401 || status == 403 -> expiredResult()
            status == 429 -> PlatformRunResult.failure("请求太频繁，稍后再试", FailureKind.RATE_LIMIT)
            status >= 500 -> PlatformRunResult.failure("夸克服务异常（HTTP $status）", FailureKind.SERVER)
            else -> failureFor(code, message.ifBlank { fallback.orEmpty() })
        }
    }

    private fun failureFor(code: Int, message: String): PlatformRunResult = when (code) {
        // 凭据解不开：票据过期或被换掉了
        CODE_GUEST, CODE_UID_UNKNOWN -> PlatformRunResult.failure(
            "登录已过期，请重新登录",
            FailureKind.SESSION,
            sessionExpired = true,
        )

        else -> PlatformRunResult.failure(
            message.ifBlank { "夸克拒绝了这次请求（$code）" },
            FailureKind.SERVER,
        )
    }

    /** 现算凭据并拼出请求地址。 */
    private fun driveUrl(path: String, creds: Credentials): String {
        val wg = QuarkCrypto.mint(
            ticket = creds.ticket,
            uid = creds.uid,
            nickname = creds.nickname,
            vcode = System.currentTimeMillis().toString(),
        )
        return "$DRIVE_HOST$path?pr=ucpro&fr=android" +
            "&kps=${encode(wg.kps)}&sign=${encode(wg.sign)}&vcode=${wg.vcode}"
    }

    private fun driveHeaders(): Map<String, String> = mapOf(
        "User-Agent" to MOBILE_UA,
        "Accept" to "application/json, text/plain, */*",
    )

    private fun encode(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")

    private fun toMb(bytes: Long): Long = if (bytes <= 0L) 0L else bytes / (1024L * 1024L)

    companion object {
        private const val DRIVE_HOST = "https://drive-m.quark.cn"
        private const val GROWTH_INFO = "/1/clouddrive/capacity/growth/info"
        private const val GROWTH_SIGN = "/1/clouddrive/capacity/growth/sign"

        /** 31001：凭据解不开，等于没登录。 */
        private const val CODE_GUEST = 31001

        /** 31006：能解开，但这个 uid 网盘不认。 */
        private const val CODE_UID_UNKNOWN = 31006

        /** 44210：今天已经签过了。 */
        private const val CODE_ALREADY_SIGNED = 44210

        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    }
}
