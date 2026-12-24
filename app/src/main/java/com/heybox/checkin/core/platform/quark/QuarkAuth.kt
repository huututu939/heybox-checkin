package com.heybox.checkin.core.platform.quark

import com.heybox.checkin.core.platform.PlatformAuth
import com.heybox.checkin.core.platform.PlatformHttp
import com.heybox.checkin.core.platform.QrState
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID

/**
 * 夸克网盘的扫码登录。
 *
 * 走的是夸克自己的账号中心（CAS）：
 * 1. 换一个二维码 token，二维码内容是一段链接，盒签本地画码；
 * 2. 手机上的夸克 App 扫了之后，CAS 换出一张 **service_ticket**；
 * 3. 拿票据走 UOP 通道问出账号的 uid 与昵称。
 *
 * 第 3 步同时会回一张**续期票据**：票据过期了先用它换新的，不用让用户重扫。
 *
 * 算法与接口来自 `nircikt/magpie-kbot`（MIT）的 `src/login-page.mjs`、`src/uop.mjs`。
 */
internal class QuarkAuth(private val http: PlatformHttp) {

    /**
     * 取一个二维码。
     *
     * @return 二维码内容（画码用） 与 轮询用的 key（token + Cookie）。
     */
    fun generateQr(): Pair<String, String> {
        val response = http.getWithHeaders(
            "$UOP_BASE/ajax/getTokenForQrcodeLogin?client_id=$CLIENT_ID",
            headers = mapOf("User-Agent" to DESKTOP_UA),
        )
        val json = runCatching { JSONObject(response.body) }.getOrNull()
            ?: throw IllegalStateException("夸克没有返回二维码")
        val token = json.optJSONObject("data")?.optJSONObject("members")?.optString("token")
        if (token.isNullOrBlank()) {
            throw IllegalStateException(json.optString("message").ifBlank { "夸克没有返回二维码" })
        }
        // CAS 要认这一步下发的 Cookie，后面轮询要带上
        val jar = response.setCookies().joinToString("; ") { it.substringBefore(';') }
        val query = linkedMapOf(
            "uc_param_str" to "",
            "token" to token,
            "tid" to UUID.randomUUID().toString().replace("-", "").substring(0, 16),
            "client_id" to CLIENT_ID,
            "uc_biz_str" to "S:custom|OPT:SAREA@0|OPT:IMMERSIVE@1|OPT:BACK_BTN_STYLE@0",
            "platform" to "win",
        )
        val qr = "https://su.quark.cn/8_iWD15?" + query.entries.joinToString("&") {
            "${it.key}=${encode(it.value)}"
        }
        val key = JSONObject().apply {
            put("token", token)
            put("jar", jar)
        }.toString()
        return qr to key
    }

    /** 轮询一次扫码状态；扫完就把凭据换好。 */
    fun pollQr(key: String): QrState {
        val state = runCatching { JSONObject(key) }.getOrNull()
            ?: return QrState.Failed("二维码已失效，正在换一张")
        val token = state.optString("token")
        val jar = state.optString("jar")
        if (token.isBlank()) return QrState.Failed("二维码已失效，正在换一张")

        val body = runCatching {
            http.get(
                "$UOP_BASE/ajax/getServiceTicketByQrcodeToken?token=${encode(token)}&client_id=$CLIENT_ID",
                cookies = jarToCookies(jar),
                headers = mapOf("User-Agent" to DESKTOP_UA),
            )
        }.getOrElse { return QrState.Failed("网络异常：${it.message ?: "连不上夸克"}") }

        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return QrState.Failed("夸克的响应看不懂")
        val status = json.optInt("status", 0)
        return when (status) {
            // 还没扫
            50004001 -> QrState.Waiting
            // 码过期了（一次性 token 被消费掉也走这里）
            50004002 -> QrState.Expired
            2000000 -> {
                val ticket = json.optJSONObject("data")?.optJSONObject("members")
                    ?.optString("service_ticket")
                if (ticket.isNullOrBlank()) {
                    QrState.Failed("夸克没有返回登录票据")
                } else {
                    when (val info = basicInfo(ticket, newUtdId())) {
                        null -> QrState.Failed("没能读到账号信息，请重试")
                        else -> QrState.Success(
                            PlatformAuth(
                                cookies = mapOf(
                                    KEY_TICKET to info.serviceTicket,
                                    KEY_UID to info.uid,
                                    KEY_NICKNAME to info.nickname,
                                    KEY_UTDID to info.utdid,
                                ),
                                accountId = info.uid,
                                displayName = info.nickname.ifBlank { null },
                            ),
                        )
                    }
                }
            }

            else -> QrState.Failed(json.optString("message").ifBlank { "扫码失败（$status）" })
        }
    }

    /**
     * 用 UOP 通道问账号信息，顺手拿一张续期票据。
     *
     * @return null 表示通道没给出账号信息（票据不对或网络问题）。
     */
    fun basicInfo(ticket: String, utdid: String): AccountInfo? {
        val payload = runCatching {
            val data = uopCall("cas.getUserBasicInfoByServiceTicket", mapOf("service_ticket" to ticket), utdid)
            val body = data.optJSONObject("data")
            val uid = body?.optString("uid")?.takeIf { it.isNotBlank() }
                ?: body?.optString("uid_string")?.takeIf { it.isNotBlank() }
                ?: return null
            val nickname = body?.optString("nickname").orEmpty()
            // 响应里可能带一张新票据（sta 开头）；有就用它续命
            val renewed = listOf(
                body?.optString("service_ticket").orEmpty(),
                body?.optString("st").orEmpty(),
                body?.optString("ticket").orEmpty(),
                body?.optString("new_service_ticket").orEmpty(),
            ).firstOrNull { it.startsWith("sta") && it != ticket }
            AccountInfo(
                uid = uid,
                nickname = nickname,
                serviceTicket = renewed ?: ticket,
                utdid = utdid,
            )
        }.getOrNull()
        return payload
    }

    data class AccountInfo(
        val uid: String,
        val nickname: String,
        val serviceTicket: String,
        val utdid: String,
    )

    /** UOP 通道：body 是信封加密后的 query，响应体以 Nx 开头。 */
    private fun uopCall(
        method: String,
        params: Map<String, String>,
        utdid: String,
    ): JSONObject {
        val base = linkedMapOf(
            "client_id" to CLIENT_ID,
            "client_info" to clientInfo(utdid),
            "method" to method,
            "request_id" to UUID.randomUUID().toString(),
            "v" to "1.2",
        )
        base.putAll(params)
        val signed = linkedMapOf<String, String>()
        signed.putAll(base)
        signed["sign"] = QuarkCrypto.uopSign(base)
        val query = signed.entries.joinToString("&") { "${it.key}=${encode(it.value)}" }
        val body = http.postText(
            ACCESS_URL,
            QuarkCrypto.encrypt(query),
            mapOf("Content-Type" to "text/plain", "User-Agent" to DESKTOP_UA),
        )
        val plain = QuarkCrypto.decryptAny(body)
            ?: throw IllegalStateException("夸克的通道响应解不开")
        return JSONObject(plain)
    }

    private fun clientInfo(utdid: String): String =
        listOf(
            "app_name" to "ucpro",
            "bssid" to "",
            "client_identity" to CLIENT_ID,
            "idfa" to "",
            "imei" to "",
            "imsi" to "",
            "ip" to "",
            "mac" to "",
            "machine" to "",
            "net_id" to "",
            "net_type" to "",
            "os" to "Windows",
            "port" to "",
            "sn" to "",
            "ssid" to "",
            "udid" to "",
            "utdid" to utdid,
            "version" to CLIENT_VERSION,
        ).joinToString("`") { "${it.first}:${it.second}" }

    private fun jarToCookies(jar: String): Map<String, String> =
        jar.split(';')
            .mapNotNull { part ->
                val item = part.trim()
                if (!item.contains('=')) null else item.substringBefore('=') to item.substringAfter('=')
            }
            .toMap()

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        const val KEY_TICKET = "service_ticket"
        const val KEY_UID = "uid"
        const val KEY_NICKNAME = "nickname"
        const val KEY_UTDID = "utdid"

        private const val UOP_BASE = "https://uop.quark.cn/cas"
        private const val ACCESS_URL = "https://access-open.quark.cn/wsg_access"
        private const val CLIENT_ID = "533"
        private const val CLIENT_VERSION = "7.6.0.1089"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/144.0.0.0 Safari/537.36"

        /** 设备 id：每台机器一个，签到时不用变。 */
        fun newUtdId(): String = "axT79" + UUID.randomUUID().toString().replace("-", "").substring(0, 19)
    }
}
