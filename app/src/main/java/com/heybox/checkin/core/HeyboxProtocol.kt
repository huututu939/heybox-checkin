package com.heybox.checkin.core

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** 登录用 RSA 公钥（对应 APP NDKTools.getrsakey）。分享上报复用同一把。 */
private const val PUBLIC_KEY = """-----BEGIN PUBLIC KEY-----
MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDZgjVwAiKTjZ55nG+mW6r3TSU4
ECvNYqDMIS/bhCj2QaH5GI/KZb2TBp+CBvUj9SLFnmJQ0kzHzHoGZCQ88VevCffF
7JePGF9cmKQqotlfTKbV4oxV5iLz7JSG6b/Vg7AXtrTolNtWsa8HiB0tI0YClYaQ
lOXm4UxLeSxQwSFETwIDAQAB
-----END PUBLIC KEY-----"""

private const val AES_IV = "abcdefghijklmnop"

data class AppInfo(
    val version: String = HeyboxSign.APP_VERSION,
    val build: String = HeyboxSign.APP_BUILD,
    val shaderVersion: String = HeyboxSign.SHADER_VERSION,
)

data class DeviceInfo(
    val model: String,
    val osVersion: String,
    /** 官方 `dw` 参数：屏幕宽度 dp。官方按真实设备取值（常见 360、392、411），硬编码会多一个指纹差异。 */
    val widthDp: String = "360",
)

data class SessionInfo(
    val heyboxId: String,
    val pkey: String,
    val deviceId: String,
    val tokenId: String = "",
)

data class HeyboxConfig(
    val session: SessionInfo,
    val device: DeviceInfo,
    val app: AppInfo = AppInfo(),
)

data class PreparedRequest(
    val url: String,
    val headers: Map<String, String>,
    val body: String? = null,
    /**
     * HTTP 方法；为空时沿用历史行为（body 为 null 当 GET，否则当 POST）。
     * 自定义配方的 PUT/PATCH/DELETE 以及 PROBE 的显式方法走这里。
     */
    val method: String? = null,
    val connectTimeoutMs: Int = 10_000,
    val readTimeoutMs: Int = 20_000,
    /**
     * 响应体最大字节数；只对 [HttpTransport] 生效，超过时在读取过程中就中断并抛
     * [ResponseTooLargeException]，不会先把整个 body 读进内存再检查。
     */
    val maxResponseBytes: Int? = null,
)

object HeyboxCrypto {

    val random = SecureRandom()

    /** 与 APP 一致：每 76 字符换行，末尾补一个换行。 */
    fun androidBase64(bytes: ByteArray): String {
        val b64 = java.util.Base64.getEncoder().encodeToString(bytes)
        if (b64.isEmpty()) return ""
        val sb = StringBuilder()
        var i = 0
        while (i < b64.length) {
            sb.append(b64, i, minOf(i + 76, b64.length))
            sb.append('\n')
            i += 76
        }
        return sb.toString()
    }

    fun rsaEncryptBase64(publicKeyPem: String, plain: ByteArray): String {
        val der = publicKeyPem
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace(Regex("\\s"), "")
        val spec = java.security.spec.X509EncodedKeySpec(java.util.Base64.getDecoder().decode(der))
        val key = java.security.KeyFactory.getInstance("RSA").generatePublic(spec)
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return androidBase64(cipher.doFinal(plain))
    }

    fun encryptPhone(phone: String): String =
        rsaEncryptBase64(PUBLIC_KEY, phone.toByteArray(Charsets.UTF_8))

    data class ReportPayload(val data: String, val key: String, val sid: String, val time: String)

    /**
     * 上报体：8 字节随机 key（hex 当 AES 密钥）→ gzip → AES-128-CBC → RSA 包裹 key。
     * 顺序必须是先压缩再加密。
     */
    fun encryptReport(eventsJson: String, time: String = (System.currentTimeMillis() / 1000).toString()): ReportPayload {
        val aesKey = ByteArray(8).also { random.nextBytes(it) }.toHexLower()
        return encryptReportWithKey(eventsJson, aesKey, time)
    }

    fun encryptReportWithKey(eventsJson: String, aesKey: String, time: String): ReportPayload {
        val gzipped = gzip(eventsJson.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(aesKey.toByteArray(Charsets.US_ASCII), "AES"),
            IvParameterSpec(AES_IV.toByteArray(Charsets.US_ASCII)),
        )
        val data = androidBase64(cipher.doFinal(gzipped))
        val key = rsaEncryptBase64(PUBLIC_KEY, aesKey.toByteArray(Charsets.US_ASCII))
        return ReportPayload(data = data, key = key, sid = md5Hex(key + time) + md5Hex(data), time = time)
    }

    fun decryptReportForTest(dataB64: String, aesKeyHex: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(aesKeyHex.toByteArray(Charsets.US_ASCII), "AES"),
            IvParameterSpec(AES_IV.toByteArray(Charsets.US_ASCII)),
        )
        val plain = cipher.doFinal(java.util.Base64.getMimeDecoder().decode(dataB64))
        return GZIPInputStream(plain.inputStream()).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun gzip(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(input) }
        return out.toByteArray()
    }

    fun md5Hex(value: String): String =
        MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8)).toHexLower()

    private fun ByteArray.toHexLower(): String = joinToString("") { "%02x".format(it) }
}

/**
 * 响应体超过调用方给定的上限。
 *
 * 在读取响应流的过程中抛出，不等读完整个 body；不属于 [java.io.IOException]，
 * 因此重试层不会把它当成临时网络错误反复重试。
 */
internal class ResponseTooLargeException(val maxBytes: Int) :
    Exception("响应体超过 ${maxBytes / 1024 / 1024} MB")

/**
 * 带响应头的响应。
 *
 * 扫码登录的凭据在 `Set-Cookie` 里，普通接口只关心 body。
 */
data class TransportResponse(
    val body: String,
    val headers: Map<String, List<String>> = emptyMap(),
    /** HTTP 状态码；旧调用方只关心 body 时默认 200。 */
    val status: Int = 200,
) {
    /** 所有 Set-Cookie 行，多个 Cookie 可能分在多行里。 */
    fun setCookies(): List<String> = headers["set-cookie"].orEmpty()
}

interface Transport {
    fun execute(request: PreparedRequest): String

    /** 需要读响应头的接口重写它；默认只有 body。 */
    fun executeWithHeaders(request: PreparedRequest): TransportResponse =
        TransportResponse(execute(request))
}

object HttpTransport : Transport {
    override fun execute(request: PreparedRequest): String = executeWithHeaders(request).body

    override fun executeWithHeaders(request: PreparedRequest): TransportResponse {
        val conn = URL(request.url).openConnection() as HttpURLConnection
        conn.requestMethod = request.method ?: if (request.body == null) "GET" else "POST"
        conn.instanceFollowRedirects = false
        conn.connectTimeout = request.connectTimeoutMs
        conn.readTimeout = request.readTimeoutMs
        for ((k, v) in request.headers) conn.setRequestProperty(k, v)
        if (request.body != null && conn.requestMethod != "GET") {
            conn.doOutput = true
            conn.outputStream.use { it.write(request.body.toByteArray(Charsets.UTF_8)) }
        }
        val maxBytes = request.maxResponseBytes
        val code = conn.responseCode
        if (maxBytes != null && conn.contentLengthLong > maxBytes) {
            conn.disconnect()
            throw ResponseTooLargeException(maxBytes)
        }
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val bytes = stream?.use { readBytesLimited(it, maxBytes) } ?: ByteArray(0)
        val text = decodeResponseBody(bytes, maxBytes)
        // 头名统一小写，调用方不用猜服务端怎么写
        val headers = conn.headerFields
            .filterKeys { it != null }
            .map { (name, values) -> name.lowercase() to values.orEmpty() }
            .toMap()
        conn.disconnect()
        if (code !in 200..299) throw HeyboxHttpException(code, text.take(200), headers, rawBody = text)
        return TransportResponse(text, headers, code)
    }
}

/** 读取流；给定上限时边读边计数，超限立刻抛出，不等到整个 body 读完。 */
internal fun readBytesLimited(input: java.io.InputStream, maxBytes: Int?): ByteArray {
    if (maxBytes == null) return input.readBytes()
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    var total = 0
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) throw ResponseTooLargeException(maxBytes)
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

/** 服务端可能无视请求头直接回 gzip；统一在这里解，调用方只看文本。 */
internal fun decodeResponseBody(bytes: ByteArray, maxBytes: Int? = null): String {
    if (bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) {
        try {
            GZIPInputStream(bytes.inputStream()).use { input ->
                return readBytesLimited(input, maxBytes).toString(Charsets.UTF_8)
            }
        } catch (e: ResponseTooLargeException) {
            throw e
        } catch (_: Exception) {
            // 坏掉的 gzip 退化为原文
        }
    }
    return bytes.toString(Charsets.UTF_8)
}

/**
 * 非 2xx 响应。[body] 截断到 200 字符用于错误提示；[rawBody] 保留完整正文，
 * 供脚本宿主把非 2xx 响应完整交给脚本（仍受脚本自己的 2 MB 响应上限约束）。
 */
class HeyboxHttpException(
    override val status: Int,
    val body: String,
    val responseHeaders: Map<String, List<String>> = emptyMap(),
    val rawBody: String = body,
) :
    Exception("HTTP $status: $body"),
    HttpStatusException

/** 接口返回 status 不是 ok；captcha 单独标记，便于 UI 给出明确提示。 */
class HeyboxApiException(
    val endpoint: String,
    val status: String,
    val upstreamMessage: String,
) : Exception(messageFor(status, upstreamMessage)) {
    val captchaRequired: Boolean get() = status == "show_captcha"
    val rateLimited: Boolean get() = Regex("频繁|次数.*限制").containsMatchIn(upstreamMessage)

    companion object {
        private fun messageFor(status: String, detail: String): String = when {
            status == "show_captcha" -> "小黑盒要求完成人机验证后才能继续登录"
            detail.contains("验证码") && (detail.contains("过期") || detail.contains("失效")) -> "验证码已过期，请重新获取"
            Regex("频繁|次数.*限制").containsMatchIn(detail) -> "请求过于频繁，请稍后再试"
            detail.contains("验证码") && (detail.contains("错误") || detail.contains("不正确")) -> "验证码不正确，请重新输入"
            else -> "接口未成功（$status）"
        }
    }
}

class SessionExpiredException : Exception("登录已过期，请重新登录")
class DeviceTokenInvalidException : Exception("设备令牌无效，请重新登录")

class HeyboxClient(private val config: HeyboxConfig, private val transport: Transport = HttpTransport) {

    fun prepareNative(
        endpoint: String,
        extra: Map<String, String> = emptyMap(),
        body: Map<String, String>? = null,
    ): PreparedRequest {
        val sign = HeyboxSign.nativeSignature(
            path = HeyboxSign.normalizePath(endpoint),
            timeSeconds = System.currentTimeMillis() / 1000,
            debugInfo = config.session.deviceId + config.session.heyboxId,
            osVersion = config.device.osVersion,
            version = config.app.version,
            shaderVersion = config.app.shaderVersion,
        )
        val params = linkedMapOf(
            "heybox_id" to config.session.heyboxId,
            "imei" to config.session.deviceId,
            "device_info" to config.device.model,
            "os_type" to "Android",
            "x_os_type" to "Android",
            "x_client_type" to "mobile",
            "os_version" to config.device.osVersion,
            "version" to config.app.version,
            "build" to config.app.build,
            "dw" to config.device.widthDp,
            "channel" to "heybox",
            "x_app" to "heybox",
            "time_zone" to "Asia/Shanghai",
        )
        params.putAll(extra)
        params["hkey"] = sign.hkey
        params["_time"] = sign.time
        params["nonce"] = sign.nonce
        params["_rnd"] = sign.rnd

        val headers = mutableMapOf(
            "User-Agent" to "Mozilla/5.0 AppleWebKit/537.36 (KHTML, like Gecko) Chrome/41.0.2272.118 Safari/537.36 ApiMaxJia/1.0",
            "Accept" to "application/json",
            "Referer" to "http://api.maxjia.com/",
            "Cookie" to "pkey=${config.session.pkey};x_xhh_tokenid=${config.session.tokenId}",
        )
        if (body != null) headers["Content-Type"] = "application/x-www-form-urlencoded"
        return PreparedRequest("https://api.xiaoheihe.cn$endpoint?${encode(params)}", headers, body?.let { encode(it) })
    }

    fun prepareWeb(
        endpoint: String,
        extra: Map<String, String> = emptyMap(),
        host: String = "api.xiaoheihe.cn",
        body: Map<String, String>? = null,
    ): PreparedRequest {
        val sign = HeyboxSign.webSignature(endpoint)
        val params = linkedMapOf(
            "app" to "heybox",
            "os_type" to "web",
            "x_app" to "heybox",
            "x_client_type" to "web",
            "x_os_type" to "Android",
            "x_client_version" to config.app.version,
            "version" to "999.0.4",
            "heybox_id" to config.session.heyboxId,
        )
        params.putAll(extra)
        params["hkey"] = sign.hkey
        params["_time"] = sign.time
        params["nonce"] = sign.nonce

        val headers = mutableMapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android ${config.device.osVersion}; ${config.device.model}; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/143.0.7499.192 Mobile Safari/537.36",
            "Accept" to "application/json, text/plain, */*",
            "Origin" to "https://web.xiaoheihe.cn",
            "Referer" to "https://web.xiaoheihe.cn/",
            "X-Requested-With" to "com.max.xiaoheihe",
            "Cookie" to "pkey=${config.session.pkey};x_xhh_tokenid=${config.session.tokenId};x_pkey=${config.session.pkey};x_heybox_id=${config.session.heyboxId}",
        )
        if (body != null) headers["Content-Type"] = "application/x-www-form-urlencoded;charset=UTF-8"
        return PreparedRequest("https://$host$endpoint?${encode(params)}", headers, body?.let { encode(it) })
    }

    fun native(endpoint: String, extra: Map<String, String> = emptyMap(), body: Map<String, String>? = null): String =
        transport.execute(prepareNative(endpoint, extra, body))

    fun web(
        endpoint: String,
        extra: Map<String, String> = emptyMap(),
        host: String = "api.xiaoheihe.cn",
        body: Map<String, String>? = null,
    ): String = transport.execute(prepareWeb(endpoint, extra, host, body))

    fun tasks(): String = web("/task/list_v2/")
    fun signState(): String = native("/task/sign_v4/get_sign_state")
    fun sign(): String = native("/task/sign_v3/sign")
    fun shaderFix(): String = native("/account/getui/fix")

    fun report(sessionId: String, eventsJson: String): String {
        val payload = HeyboxCrypto.encryptReport(eventsJson)
        return web(
            "/account/data_report/",
            mapOf("type" to "104", "time_" to payload.time, "session_id" to sessionId),
            host = "data.xiaoheihe.cn",
            body = mapOf("data" to payload.data, "key" to payload.key, "sid" to payload.sid),
        )
    }

    /** 解析统一响应体，status 不 ok 时抛异常。 */
    fun unwrap(endpoint: String, raw: String): org.json.JSONObject {
        val root = org.json.JSONObject(raw)
        val status = root.optString("status", "unknown")
        when (status) {
            "ok" -> return root.optJSONObject("result") ?: org.json.JSONObject()
            "relogin" -> throw SessionExpiredException()
            "lack_token" -> throw DeviceTokenInvalidException()
            else -> throw HeyboxApiException(endpoint, status, root.optString("msg", ""))
        }
    }

    fun tasksResult(): org.json.JSONObject = unwrap("/task/list_v2/", tasks())
    fun signStateResult(): org.json.JSONObject = unwrap("/task/sign_v4/get_sign_state", signState())
    fun signResult(): org.json.JSONObject = unwrap("/task/sign_v3/sign", sign())
    fun shaderFixResult(): org.json.JSONObject = unwrap("/account/getui/fix", shaderFix())
    fun webResult(endpoint: String, extra: Map<String, String> = emptyMap()): org.json.JSONObject =
        unwrap(endpoint, web(endpoint, extra))
    fun reportResult(sessionId: String, eventsJson: String): org.json.JSONObject =
        unwrap("/account/data_report/", report(sessionId, eventsJson))

    private fun encode(params: Map<String, String>): String =
        params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
}

object LoginApi {

    fun pendingConfig(
        deviceModel: String,
        osVersion: String,
        token: String,
        deviceId: String = java.util.UUID.randomUUID().toString(),
        widthDp: String = "360",
    ): HeyboxConfig = HeyboxConfig(
        session = SessionInfo(heyboxId = "-1", pkey = "", deviceId = deviceId, tokenId = token),
        device = DeviceInfo(model = deviceModel, osVersion = osVersion, widthDp = widthDp),
    )

    fun normalizePhone(phone: String): String {
        val trimmed = phone.trim()
        if (Regex("^1[3-9]\\d{9}$").matches(trimmed)) return "+86$trimmed"
        if (Regex("^\\+[1-9]\\d{7,14}$").matches(trimmed)) return trimmed
        throw IllegalArgumentException("手机号格式不正确，海外号码请包含 + 和国家区号")
    }

    /**
     * 发短信验证码。
     *
     * **必须看 status**：小黑盒风控时会回 `show_captcha`（短信根本没发出去），
     * 不校验就会把「没发出去」当成「已发送」——用户一直等验证码，还以为是手机号/网络的问题。
     */
    fun sendCode(
        client: HeyboxClient,
        phone: String,
        captchaTicket: String = "",
        captchaRandstr: String = "",
    ) {
        val extra = if (captchaTicket.isEmpty()) emptyMap() else mapOf(
            "captcha_type" to "confirm",
            "ticket" to captchaTicket,
            "randstr" to captchaRandstr,
        )
        val raw = client.native(
            "/account/get_login_code/",
            extra,
            mapOf("phone_num" to HeyboxCrypto.encryptPhone(normalizePhone(phone))),
        )
        client.unwrap("/account/get_login_code/", raw)
    }

    fun verifyCode(
        client: HeyboxClient,
        phone: String,
        code: String,
        captchaTicket: String = "",
        captchaRandstr: String = "",
    ): String {
        // 不假设位数：官方换过验证码长度，客户端只校验「非空且全是数字」
        require(Regex("^\\d+$").matches(code)) { "验证码格式不正确" }
        val extra = linkedMapOf("code" to code, "is_new_device" to "1")
        if (captchaTicket.isNotEmpty()) {
            extra["captcha_type"] = "confirm"
            extra["ticket"] = captchaTicket
            extra["randstr"] = captchaRandstr
        }
        return client.native(
            "/account/login_code/",
            extra,
            mapOf("phone_num" to HeyboxCrypto.encryptPhone(normalizePhone(phone))),
        )
    }
}
