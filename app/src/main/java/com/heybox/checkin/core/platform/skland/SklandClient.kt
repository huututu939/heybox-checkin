package com.heybox.checkin.core.platform.skland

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
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** 森空岛的稳定设备 id。 */
internal object SklandDevice {
    fun id(context: Context): String {
        val prefs = context.getSharedPreferences("skland_device", Context.MODE_PRIVATE)
        return prefs.getString("device_id", null)
            ?: UUID.randomUUID().toString().also {
                prefs.edit().putString("device_id", it).apply()
            }
    }

    /** 迁移导出用：只读，不顺手生成。 */
    fun stored(context: Context): String? =
        context.getSharedPreferences("skland_device", Context.MODE_PRIVATE)
            .getString("device_id", null)
            ?.takeIf { it.isNotBlank() }

    /** 迁移导入：沿用旧机的设备 id，和带过来的登录态保持一致。 */
    fun restore(context: Context, id: String) {
        if (id.isBlank()) return
        context.getSharedPreferences("skland_device", Context.MODE_PRIVATE)
            .edit()
            .putString("device_id", id.take(128))
            .apply()
    }
}

internal data class SklandRole(
    val game: SklandGame,
    val uid: String,
    val gameId: String,
    val nickname: String,
    /** 终末地签到头 sk-game-role 用。 */
    val roleId: String = "",
    val serverId: String = "",
)

internal enum class SklandGame(val id: String, val label: String, val appCode: String) {
    ARKNIGHTS("arknights", "明日方舟", "arknights"),
    ENDFIELD("endfield", "终末地", "endfield"),
}

/**
 * 森空岛协议层。
 *
 * 登录走森空岛 App 扫码：scanCode → OAuth token → grant code → cred + signToken。
 * 签到按绑定角色进行：明日方舟走 `/api/v1/game/attendance`，终末地走
 * `/web/v1/game/endfield/attendance`；接口用 HMAC-SHA256 + MD5 的 sign 头。
 */
internal class SklandClient(
    private val http: PlatformHttp,
    private val deviceId: String,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {

    companion object {
        const val APP_CODE = "4ca99fa6b56cc2ba"

        private const val HYPERGRYPH = "https://as.hypergryph.com"
        private const val ZONAI = "https://zonai.skland.com"
        private const val SCAN_CREATE = "$HYPERGRYPH/general/v1/gen_scan/login"
        private const val SCAN_STATUS = "$HYPERGRYPH/general/v1/scan_status"
        private const val SCAN_TOKEN = "$HYPERGRYPH/user/auth/v1/token_by_scan_code"
        private const val GRANT = "$HYPERGRYPH/user/oauth2/v2/grant"
        private const val CRED = "$ZONAI/web/v1/user/auth/generate_cred_by_code"
        private const val BINDING = "$ZONAI/api/v1/game/player/binding"
        private const val ARKNIGHTS_SIGN = "$ZONAI/api/v1/game/attendance"
        private const val ENDFIELD_SIGN = "$ZONAI/web/v1/game/endfield/attendance"

        private const val SKLAND_UA =
            "Skland/1.21.0 (com.hypergryph.skland; build:102100065; iOS 17.6.0; ) Alamofire/5.7.1"
        private const val HYPERGRYPH_UA =
            "Mozilla/5.0 (Linux; Android 12; SM-A5560 Build/V417IR; wv) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 " +
                "Chrome/101.0.4951.61 Safari/537.36; SKLand/1.52.1"
        private const val WEB_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/129.0.0.0 Safari/537.36"

        private const val ALREADY_SIGNED = 10001
    }

    private class SessionExpired : Exception()

    /** 生成二维码：返回二维码内容和 scanId。 */
    fun generateQr(): Pair<String, String> {
        val json = httpJson(
            http.postJson(
                SCAN_CREATE,
                "{}",
                headers = hypergryphHeaders(),
            ),
        )
        if (json.optInt("status", -1) != 0) {
            throw IllegalStateException(json.optString("msg").ifBlank { "生成森空岛二维码失败" })
        }
        val data = json.optJSONObject("data") ?: throw IllegalStateException("二维码接口返回不完整")
        val scanId = data.optString("scanId")
        val scanUrl = data.optString("scanUrl")
        if (scanId.isBlank() || scanUrl.isBlank()) throw IllegalStateException("二维码接口返回不完整")
        return scanUrl to scanId
    }

    /** 轮询扫码状态；确认后完成 token → grant → cred 的换证。 */
    fun pollQr(scanId: String): QrState {
        val json = runCatching {
            httpJson(http.get("$SCAN_STATUS?scanId=$scanId", headers = hypergryphHeaders()))
        }.getOrElse {
            return QrState.Failed(it.message?.takeIf(String::isNotBlank) ?: "扫码状态查询失败")
        }
        if (json.optInt("status", -1) == 0) {
            val scanCode = json.optJSONObject("data")?.optString("scanCode").orEmpty()
            if (scanCode.isBlank()) return QrState.Failed("扫码已确认，但没有拿到 scanCode")
            return try {
                finishLogin(scanCode)
            } catch (e: SessionExpired) {
                QrState.Failed("森空岛登录已失效，请重新扫码")
            } catch (e: Exception) {
                QrState.Failed(e.message?.takeIf(String::isNotBlank) ?: "森空岛登录失败")
            }
        }
        val message = json.optString("msg").ifBlank { json.optString("message") }
        return when {
            "未扫码" in message -> QrState.Waiting
            "待确认" in message || "已扫码" in message -> QrState.Scanned
            "失效" in message || "过期" in message -> QrState.Expired
            "取消" in message || "拒绝" in message -> QrState.Failed(message)
            else -> QrState.Waiting
        }
    }

    private fun finishLogin(scanCode: String): QrState {
        val tokenJson = httpJson(
            http.postJson(
                SCAN_TOKEN,
                JSONObject().put("scanCode", scanCode).toString(),
                headers = hypergryphHeaders(),
            ),
        )
        if (tokenJson.optInt("status", -1) != 0) {
            return QrState.Failed(tokenJson.optString("msg").ifBlank { "扫码凭证已失效" })
        }
        val oauth = tokenJson.optJSONObject("data")?.optString("token").orEmpty()
        if (oauth.isBlank()) return QrState.Failed("森空岛没有返回 OAuth Token")

        val exchanged = exchangeCred(oauth)
            ?: return QrState.Failed("获取森空岛凭据失败")

        val cookies = mapOf(
            "cred" to exchanged.cred,
            "token" to exchanged.signToken,
            "oauth_token" to oauth,
        )
        val firstRole = runCatching { fetchBindings(exchanged.cred, exchanged.signToken).firstOrNull() }
            .getOrNull()
        val userId = exchanged.userId?.takeIf { it.isNotBlank() }
            ?: firstRole?.uid?.takeIf { it.isNotBlank() }
            ?: md5(exchanged.cred).take(16)
        return QrState.Success(
            PlatformAuth(
                cookies = cookies,
                accountId = userId,
                displayName = firstRole?.nickname,
            ),
        )
    }

    /** 一次换证的结果：cred 与其配套的签名 token。 */
    private data class SklandCred(
        val cred: String,
        val signToken: String,
        val userId: String?,
    )

    /**
     * OAuth token → 授权码 → cred + 签名 token。
     *
     * 扫码登录和「cred 过期后刷新」走的是同一条链路：森空岛的 cred 只活约两小时，
     * 而 OAuth token 是长期的，所以过期时拿它重新换一张就行，不必让用户重扫。
     */
    private fun exchangeCred(oauth: String): SklandCred? {
        val grantJson = httpJson(
            http.postJson(
                GRANT,
                JSONObject().apply {
                    put("appCode", APP_CODE)
                    put("token", oauth)
                    put("type", 0)
                }.toString(),
                headers = hypergryphHeaders(),
            ),
        )
        if (grantJson.optInt("status", -1) != 0) return null
        val grantCode = grantJson.optJSONObject("data")?.optString("code").orEmpty()
        if (grantCode.isBlank()) return null

        val credJson = httpJson(
            http.postJson(
                CRED,
                JSONObject().apply {
                    put("code", grantCode)
                    put("kind", 1)
                }.toString(),
                headers = credHeaders(),
            ),
        )
        if (credJson.optInt("code", -1) != 0) return null
        val data = credJson.optJSONObject("data") ?: return null
        val cred = data.optString("cred")
        val signToken = data.optString("token")
        if (cred.isBlank() || signToken.isBlank()) return null
        return SklandCred(cred, signToken, data.optString("userId"))
    }

    /**
     * 跑一次日常：按开关签明日方舟和终末地。
     *
     * 森空岛的 cred 只活约两小时，自动签到往往在登录十几小时后才跑，第一次必然撞上过期。
     * 这里用长期 OAuth token 重新换一张凭据再跑一遍，不让用户每天手动重扫。
     * 刷新成功的新凭据随结果返回，由调用方写回存储，下一次就不用再刷。
     */
    fun runDaily(
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit,
    ): PlatformRunResult {
        val first = runOnce(cookies, options, onStage)
        // 只有「凭据过期」才值得刷新；网络、限流、没角色这些刷了也没用
        if (!first.sessionExpired) return first
        val oauth = cookies["oauth_token"].orEmpty()
        if (oauth.isBlank()) return first

        onStage("正在刷新森空岛凭据…")
        val fresh = try {
            exchangeCred(oauth)
        } catch (e: IOException) {
            // 换证时网络不通不是掉登录：这一趟按网络失败重试，别把账号标成过期
            return PlatformRunResult.failure("刷新森空岛凭据失败：${e.message}", FailureKind.NETWORK)
        } catch (e: HeyboxHttpException) {
            if (e.status in 500..599 || e.status == 429) {
                return PlatformRunResult.failure(
                    "刷新森空岛凭据失败：HTTP ${e.status}",
                    if (e.status == 429) FailureKind.RATE_LIMIT else FailureKind.SERVER,
                )
            }
            // 4xx 才算「这张 oauth 换不了」，交给下面的 first（标记过期）
            return first
        } catch (e: Exception) {
            return PlatformRunResult.failure(
                "刷新森空岛凭据失败：${e.message ?: "请求失败"}",
                FailureKind.SERVER,
            )
        } ?: return first
        val refreshed = cookies.toMutableMap().apply {
            put("cred", fresh.cred)
            put("token", fresh.signToken)
            put("oauth_token", oauth)
        }
        val second = runOnce(refreshed, options, onStage)
        // 成功就带上新凭据；失败也带上——下次至少不会因为同一张过期 cred 再卡一次
        return second.copy(refreshedCookies = refreshed)
    }

    /**
     * 只读登录态探测。
     *
     * cred 只活两小时，先看手里的 cred；过期就用长期 oauth_token 换一张再试。
     * 只有 oauth_token 也换不出来，才算登录失效；网络/5xx 是「无法确认」。
     */
    internal fun probeSession(cookies: Map<String, String>): SessionProbeResult {
        val cred = cookies["cred"].orEmpty()
        val token = cookies["token"].orEmpty()
        val oauth = cookies["oauth_token"].orEmpty()
        if (cred.isNotBlank() && token.isNotBlank()) {
            try {
                fetchBindings(cred, token)
                return SessionProbeResult.Ok()
            } catch (e: SessionExpired) {
                // 继续走 oauth 换证
            }
        }
        if (oauth.isBlank()) return SessionProbeResult.Expired("森空岛 cred 已过期且没有 oauth_token")
        val fresh = try {
            exchangeCred(oauth)
        } catch (e: IOException) {
            return SessionProbeResult.Unavailable(FailureKind.NETWORK, "刷新森空岛凭据失败：${e.message}")
        } catch (e: HeyboxHttpException) {
            if (e.status in 500..599 || e.status == 429) {
                return SessionProbeResult.Unavailable(
                    if (e.status == 429) FailureKind.RATE_LIMIT else FailureKind.SERVER,
                    "刷新森空岛凭据失败：HTTP ${e.status}",
                )
            }
            return SessionProbeResult.Expired("森空岛 oauth_token 已失效")
        } catch (e: Exception) {
            return SessionProbeResult.Unavailable(
                FailureKind.OTHER,
                e.message?.takeIf(String::isNotBlank) ?: "刷新森空岛凭据失败",
            )
        } ?: return SessionProbeResult.Expired("森空岛 oauth_token 已失效")
        val refreshed = cookies.toMutableMap().apply {
            put("cred", fresh.cred)
            put("token", fresh.signToken)
            put("oauth_token", oauth)
        }
        return try {
            fetchBindings(fresh.cred, fresh.signToken)
            SessionProbeResult.Ok(refreshed)
        } catch (e: SessionExpired) {
            SessionProbeResult.Expired("森空岛登录已过期", refreshed)
        }
    }

    private fun runOnce(
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit,
    ): PlatformRunResult {
        val cred = cookies["cred"].orEmpty()
        val token = cookies["token"].orEmpty()
        val hasOauth = !cookies["oauth_token"].isNullOrBlank()
        if (cred.isBlank() || token.isBlank()) {
            return sessionExpired(hasOauth)
        }
        val games = SklandGame.entries.filter { it.id in options.games }
        if (games.isEmpty()) return PlatformRunResult.failure("没有选择要签到的游戏")

        val allRoles = try {
            fetchBindings(cred, token)
        } catch (e: SessionExpired) {
            return sessionExpired(hasOauth)
        } catch (e: IOException) {
            return PlatformRunResult.failure("读取森空岛角色失败：${e.message}", FailureKind.NETWORK)
        } catch (e: Exception) {
            return PlatformRunResult.failure(e.message?.takeIf(String::isNotBlank) ?: "读取森空岛角色失败")
        }
        var total = 0
        var done = 0
        var anySuccess = false
        var networkError: IOException? = null
        val states = linkedMapOf<String, String>()
        val parts = mutableListOf<String>()

        for (game in games) {
            val roles = allRoles.filter { it.game == game }
            if (roles.isEmpty()) {
                states[game.id] = "none"
                parts += "${game.label} 无角色"
                continue
            }
            total += roles.size
            var gameDone = 0
            var gameFailed = 0
            var award = ""
            for (role in roles) {
                onStage("正在签到 ${game.label}…")
                try {
                    val outcome = signRole(role, cred, token)
                    when (outcome.state) {
                        SignState.SIGNED -> {
                            gameDone++
                            done++
                            if (award.isBlank()) award = outcome.award
                        }
                        SignState.ALREADY -> {
                            gameDone++
                            done++
                        }
                        SignState.FAILED -> gameFailed++
                    }
                } catch (e: SessionExpired) {
                    return sessionExpired(hasOauth)
                } catch (e: IOException) {
                    networkError = e
                    gameFailed++
                } catch (e: Exception) {
                    gameFailed++
                }
                sleep(1_000L)
            }
            states[game.id] = if (gameDone > 0) "finish" else "failed"
            if (gameDone > 0) {
                anySuccess = true
                parts += buildString {
                    append("${game.label} $gameDone/${roles.size}")
                    if (award.isNotBlank()) append("（$award）")
                }
            } else {
                parts += "${game.label} 失败"
            }
        }

        if (total == 0) return PlatformRunResult.failure("没有找到绑定角色，先在森空岛绑定游戏账号")
        if (!anySuccess) {
            return PlatformRunResult.failure(
                "签到失败：" + parts.joinToString(" · "),
                if (networkError != null) FailureKind.NETWORK else FailureKind.OTHER,
            )
        }
        return PlatformRunResult(
            success = true,
            summary = parts.joinToString(" · ").take(200),
            tasks = states,
            rewards = mapOf("signed" to done.toLong(), "roles" to total.toLong()),
            // 有的游戏签上了、有的被断网打断：整次算成功，但要补跑一次把剩下的补上
            networkIncomplete = networkError != null,
        )
    }

    private fun sessionExpired(hasOauth: Boolean) = PlatformRunResult.failure(
        // 森空岛是网页登录，不是扫码。两种情况的处理不同：
        // 有 OAuth token → 下次执行能自己换新 cred，用户只要重新登一次就好；
        // 没有 → 是老版本登录留下的凭据，只能重新登一次。
        if (hasOauth) "登录已过期，请重新登录一次（下次会自动续期）" else "登录已过期，请重新登录一次",
        FailureKind.SESSION,
        sessionExpired = true,
    )

    private enum class SignState { SIGNED, ALREADY, FAILED }

    private data class SignOutcome(val state: SignState, val award: String = "")

    /** 读绑定角色：方舟是 bindingList，终末地是 characters[].roles。 */
    private fun fetchBindings(cred: String, token: String): List<SklandRole> {
        val headers = signedHeaders("/api/v1/game/player/binding", "", cred, token)
        val json = try {
            httpJson(http.get(BINDING, headers = headers))
        } catch (e: HeyboxHttpException) {
            if (e.status == 401) throw SessionExpired()
            throw IllegalStateException(e.message?.take(80) ?: "读取角色失败")
        }
        if (json.optInt("code", -1) != 0) {
            val message = json.optString("message")
            if ("未登录" in message || json.optInt("code", 0) == 401) throw SessionExpired()
            throw IllegalStateException(message.ifBlank { "读取角色失败" })
        }
        val groups = json.optJSONObject("data")?.optJSONArray("list")
            ?: json.optJSONArray("data")
            ?: return emptyList()
        val out = mutableListOf<SklandRole>()
        for (index in 0 until groups.length()) {
            val group = groups.optJSONObject(index) ?: continue
            val appCode = group.optString("appCode")
            val game = SklandGame.entries.firstOrNull { it.appCode == appCode } ?: continue
            if (game == SklandGame.ARKNIGHTS) {
                val list = group.optJSONArray("bindingList") ?: continue
                for (i in 0 until list.length()) {
                    val role = list.optJSONObject(i) ?: continue
                    val uid = role.optString("uid")
                    val gameId = role.optString("channelMasterId")
                    if (uid.isBlank() || gameId.isBlank()) continue
                    out += SklandRole(
                        game = game,
                        uid = uid,
                        gameId = gameId,
                        nickname = role.optString("nickName").ifBlank { role.optString("channelName") },
                    )
                }
            } else {
                val list = group.optJSONArray("bindingList")
                    ?: group.optJSONArray("characters")
                    ?: continue
                for (i in 0 until list.length()) {
                    val character = list.optJSONObject(i) ?: continue
                    val roles = character.optJSONArray("roles") ?: continue
                    for (j in 0 until roles.length()) {
                        val role = roles.optJSONObject(j) ?: continue
                        val roleId = role.optString("roleId")
                        val serverId = role.optString("serverId")
                        if (roleId.isBlank() || serverId.isBlank()) continue
                        out += SklandRole(
                            game = game,
                            uid = character.optString("uid"),
                            gameId = character.optString("gameId", "3"),
                            nickname = role.optString("nickname").ifBlank { character.optString("gameName") },
                            roleId = roleId,
                            serverId = serverId,
                        )
                    }
                }
            }
        }
        return out
    }

    private fun signRole(role: SklandRole, cred: String, token: String): SignOutcome {
        return when (role.game) {
            SklandGame.ARKNIGHTS -> signArknights(role, cred, token)
            SklandGame.ENDFIELD -> signEndfield(role, cred, token)
        }
    }

    private fun signArknights(role: SklandRole, cred: String, token: String): SignOutcome {
        val query = "uid=${role.uid}&gameId=${role.gameId}"
        val info = httpJson(
            http.get("$ARKNIGHTS_SIGN?$query", headers = signedHeaders("/api/v1/game/attendance", query, cred, token)),
        )
        val infoCode = info.optInt("code", -1)
        if (infoCode == 401 || "未登录" in info.optString("message")) throw SessionExpired()
        if (infoCode == ALREADY_SIGNED) return SignOutcome(SignState.ALREADY)
        if (infoCode == 0) {
            // 只认今天的记录；历史记录不能当成今天已签
            val todayStart = LocalDate.now(ZoneId.of("Asia/Shanghai"))
                .atStartOfDay(ZoneId.of("Asia/Shanghai"))
                .toEpochSecond()
            val records = info.optJSONObject("data")?.optJSONArray("records")
            if (records != null) {
                for (index in 0 until records.length()) {
                    val ts = records.optJSONObject(index)?.optLong("ts", 0L) ?: 0L
                    if (ts >= todayStart) return SignOutcome(SignState.ALREADY)
                }
            }
        } else {
            throw IllegalStateException(info.optString("message").ifBlank { "读取签到状态失败" })
        }

        // 与参考实现保持同样的 Python json.dumps 默认分隔符，签名才对得上
        val body = "{\"gameId\": \"${role.gameId}\", \"uid\": \"${role.uid}\"}"
        val response = try {
            httpJson(
                http.postJson(
                    ARKNIGHTS_SIGN,
                    body,
                    headers = signedHeaders("/api/v1/game/attendance", body, cred, token),
                ),
            )
        } catch (e: HeyboxHttpException) {
            if (e.status == 401) throw SessionExpired()
            if (e.status == 403 && e.body.contains("10001")) return SignOutcome(SignState.ALREADY)
            throw e
        }
        return when (val code = response.optInt("code", -1)) {
            0 -> SignOutcome(SignState.SIGNED, arknightsAward(response))
            ALREADY_SIGNED -> SignOutcome(SignState.ALREADY)
            else -> {
                if ("未登录" in response.optString("message") || code == 401) throw SessionExpired()
                SignOutcome(SignState.FAILED)
            }
        }
    }

    private fun signEndfield(role: SklandRole, cred: String, token: String): SignOutcome {
        val headers = signedHeaders(
            "/web/v1/game/endfield/attendance",
            "",
            cred,
            token,
        ) + mapOf(
            "sk-game-role" to "3_${role.roleId}_${role.serverId}",
            "referer" to "https://game.skland.com/",
            "origin" to "https://game.skland.com/",
        )
        val response = try {
            httpJson(http.postJson(ENDFIELD_SIGN, "", headers = headers))
        } catch (e: HeyboxHttpException) {
            if (e.status == 401) throw SessionExpired()
            if (e.status == 403 && e.body.contains("10001")) return SignOutcome(SignState.ALREADY)
            throw e
        }
        return when (val code = response.optInt("code", -1)) {
            0 -> SignOutcome(SignState.SIGNED, endfieldAward(response))
            ALREADY_SIGNED -> SignOutcome(SignState.ALREADY)
            else -> {
                if ("未登录" in response.optString("message") || code == 401) throw SessionExpired()
                SignOutcome(SignState.FAILED)
            }
        }
    }

    private fun arknightsAward(response: JSONObject): String {
        val award = response.optJSONObject("data")?.optJSONArray("awards")?.optJSONObject(0) ?: return ""
        val name = award.optJSONObject("resource")?.optString("name").orEmpty()
        val count = award.optLong("count", 0)
        return if (name.isBlank()) "" else "$name×$count"
    }

    private fun endfieldAward(response: JSONObject): String {
        val data = response.optJSONObject("data") ?: return ""
        val id = data.optJSONArray("awardIds")?.optJSONObject(0)?.optString("id") ?: return ""
        val resource = data.optJSONObject("resourceInfoMap")?.optJSONObject(id) ?: return ""
        val name = resource.optString("name")
        val count = resource.optLong("count", 0)
        return if (name.isBlank()) "" else "$name×$count"
    }

    private fun hypergryphHeaders(): Map<String, String> = mapOf(
        "Content-Type" to "application/json",
        "User-Agent" to HYPERGRYPH_UA,
        "dId" to deviceId,
        "x-requested-with" to "com.hypergryph.skland",
    )

    private fun credHeaders(): Map<String, String> = mapOf(
        "content-type" to "application/json",
        "user-agent" to WEB_UA,
        "referer" to "https://www.skland.com/",
        "origin" to "https://www.skland.com",
        "dId" to deviceId,
        "platform" to "3",
        "timestamp" to (System.currentTimeMillis() / 1000).toString(),
        "vName" to "1.0.0",
    )

    /**
     * 森空岛签名头：
     * sign = md5(hex(hmac_sha256(signToken, path + bodyOrQuery + timestamp + headersJson)))
     */
    private fun signedHeaders(
        path: String,
        bodyOrQuery: String,
        cred: String,
        signToken: String,
    ): Map<String, String> {
        val timestamp = (System.currentTimeMillis() / 1000 - 2).toString()
        val signatureHeaders =
            "{\"platform\":\"1\",\"timestamp\":\"$timestamp\",\"dId\":\"$deviceId\",\"vName\":\"1.21.0\"}"
        val text = path + bodyOrQuery + timestamp + signatureHeaders
        val mac = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(signToken.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        }
        val hmacHex = mac.doFinal(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val sign = md5(hmacHex)
        return mapOf(
            "cred" to cred,
            "User-Agent" to SKLAND_UA,
            "Connection" to "keep-alive",
            "Content-Type" to "application/json",
            "platform" to "1",
            "timestamp" to timestamp,
            "dId" to deviceId,
            "vName" to "1.21.0",
            "sign" to sign,
        )
    }

    private fun md5(value: String): String =
        MessageDigest.getInstance("MD5")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun httpJson(text: String): JSONObject = JSONObject(text)
}
