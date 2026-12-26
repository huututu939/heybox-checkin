package com.heybox.checkin.core.platform

import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.PlatformHttpException
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse
import java.io.UnsupportedEncodingException
import java.net.URLEncoder

/**
 * 新平台的 HTTP 封装。
 *
 * 复用小黑盒那层 [Transport] 抽象，日志、重试都套在同一个实现上；
 * 这里只补「表单提交」「Cookie 拼接」这些平台差异。
 */
internal class PlatformHttp(
    private val transport: Transport,
    /**
     * 登录页 WebView 的默认 UA。
     *
     * 贴吧会核对登录时的浏览器身份：拿网页登录的 Cookie、却用另一个 UA 调接口，
     * 会被判成「未登录」。所以接口请求要跟登录页用同一个 UA。
     */
    private val userAgent: String? = null,
) {

    /**
     * 登录页 WebView 的 UA，供各平台客户端取用。
     *
     * **请求必须用这个 UA**：登录时的身份（Cookie、buvid）都是跟着 WebView 的 UA 认的，
     * 换个 UA 调接口，平台会判成「冒用身份」——轻则要人机验证（B 站回
     * `code -401 非法访问` + verify_captcha_level2），重则直接 WAF 挑战页。
     */
    val defaultUserAgent: String?
        get() = userAgent?.takeIf { it.isNotBlank() }

    fun get(
        url: String,
        cookies: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ): String = transport.execute(
        PreparedRequest(url, headers + cookieHeader(cookies)),
    )

    /** GET 并保留响应头：扫码登录要从 Set-Cookie 里取凭据。 */
    fun getWithHeaders(
        url: String,
        cookies: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ): TransportResponse = transport.executeWithHeaders(
        PreparedRequest(url, headers + cookieHeader(cookies)),
    )

    /** `application/x-www-form-urlencoded` 表单提交。 */
    fun postForm(
        url: String,
        form: Map<String, String>,
        cookies: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ): String = transport.execute(
        PreparedRequest(
            url = url,
            headers = headers + cookieHeader(cookies) + mapOf(
                "Content-Type" to "application/x-www-form-urlencoded",
            ),
            body = encodeForm(form),
        ),
    )

    /** POST 表单并保留响应头：weapi 续期要从 Set-Cookie 里取新凭据。 */
    fun postFormWithHeaders(
        url: String,
        form: Map<String, String>,
        cookies: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        /**
         * 允许在 Cookie 头里保留空值的键。
         *
         * 某些 App 协议把「字段存在但值为空」当成设备指纹的一部分（SMZDM 的 `device_type`），
         * 默认过滤空值会把这个字段整个删掉。
         */
        keepEmptyCookieKeys: Set<String> = emptySet(),
    ): TransportResponse = transport.executeWithHeaders(
        PreparedRequest(
            url = url,
            headers = headers + cookieHeader(cookies, keepEmptyCookieKeys) + mapOf(
                "Content-Type" to "application/x-www-form-urlencoded",
            ),
            body = encodeForm(form),
        ),
    )

    /** JSON 提交。 */
    fun postJson(
        url: String,
        body: String,
        cookies: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ): String = transport.execute(
        PreparedRequest(
            url = url,
            headers = headers + cookieHeader(cookies) + mapOf(
                "Content-Type" to "application/json",
            ),
            body = body,
        ),
    )

    /** JSON 提交并保留响应头：vivo 社区要从 Set-Cookie 里看会话有没有轮换。 */
    fun postJsonWithHeaders(
        url: String,
        body: String,
        cookies: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ): TransportResponse = transport.executeWithHeaders(
        PreparedRequest(
            url = url,
            headers = headers + cookieHeader(cookies) + mapOf(
                "Content-Type" to "application/json;charset=utf-8",
            ),
            body = body,
        ),
    )

    /**
     * 纯文本提交：body 原样发出去，内容类型由调用方给。
     *
     * 夸克的 UOP 通道要把一段信封密文当 `text/plain` 发，
     * 表单与 JSON 都不合适，所以留这个口子。
     */
    fun postText(
        url: String,
        body: String,
        headers: Map<String, String> = emptyMap(),
    ): String = transport.execute(
        PreparedRequest(url = url, headers = headers, body = body),
    )

    /** 跟登录页一致的移动端请求头。 */
    fun mobileHeaders(referer: String? = null): Map<String, String> = buildMap {
        put("User-Agent", userAgent?.takeIf { it.isNotBlank() } ?: UA_MOBILE)
        put("Accept", "application/json, text/plain, */*")
        put("Accept-Language", "zh-CN,zh;q=0.9")
        put("X-Requested-With", "XMLHttpRequest")
        referer?.let { put("Referer", it) }
    }

    private fun cookieHeader(
        cookies: Map<String, String>,
        keepEmptyKeys: Set<String> = emptySet(),
    ): Map<String, String> {
        if (cookies.isEmpty()) return emptyMap()
        val value = cookies.entries
            .filter { it.value.isNotBlank() || it.key in keepEmptyKeys }
            .joinToString("; ") { "${it.key}=${it.value}" }
        if (value.isEmpty()) return emptyMap()
        return mapOf("Cookie" to value)
    }

    companion object {
        private const val UA_MOBILE =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        private const val UA_DESKTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        fun mobileHeaders(referer: String? = null): Map<String, String> = buildMap {
            put("User-Agent", UA_MOBILE)
            put("Accept", "application/json, text/plain, */*")
            put("Accept-Language", "zh-CN,zh;q=0.9")
            referer?.let { put("Referer", it) }
        }

        fun desktopHeaders(referer: String? = null): Map<String, String> = buildMap {
            put("User-Agent", UA_DESKTOP)
            put("Accept", "application/json, text/plain, */*")
            put("Accept-Language", "zh-CN,zh;q=0.9")
            referer?.let { put("Referer", it) }
        }

        fun encodeForm(form: Map<String, String>): String =
            form.entries.joinToString("&") { (key, value) ->
                "${encode(key)}=${encode(value)}"
            }

        private fun encode(value: String): String = try {
            URLEncoder.encode(value, "UTF-8")
        } catch (e: UnsupportedEncodingException) {
            value
        }
    }
}
