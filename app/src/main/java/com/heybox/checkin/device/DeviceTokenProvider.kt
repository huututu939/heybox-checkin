package com.heybox.checkin.device

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.heybox.checkin.data.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 用 WebView 跑官方设备指纹 SDK，拿 x_xhh_tokenid（"B" + 88 位）。
 * 这是整套方案唯一无法纯算法复现的一步。
 *
 * 排查清单：
 * 1. WebView 必须主线程创建，baseUrl 必须是 https://www.xiaoheihe.cn/
 * 2. 先注入 _smConf 再执行 SDK
 * 3. 需要能访问 fp-it.portal101.cn
 * 4. 拿不到多半是 WebView 指纹采集失败（硬件加速、老版本 WebView）
 */
class DeviceTokenProvider(private val context: Context) {

    private val sdkUrl = "https://static.portal101.cn/dist/web/v3.0.0/fp.min.js"
    private val tokenPattern = Regex("^B[A-Za-z0-9+/=_-]{88}$")

    private val smConf = """
        {"organization":"0yD85BjYvGFAvHaSQ1mc","appId":"heybox_website",
         "publicKey":"MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQCXj9exmI4nQjmT52iwr+yf7hAQ06bfSZHTAHUfRBYiagCf/whhd8es0R79wBigpiHLd28TKA8b8mGR8OiiI1hV+qfynCWihvp3mdj8MiiH6SU3lhro2hkfYzImZB0RmWr2zE4Xt1+A6Oyp6bf+W7JSxYUXHw3nNv7Td4jw4jEFKQIDAQAB",
         "staticHost":"static.portal101.cn","protocol":"https","noNeedRetry":true}
    """.trimIndent()

    private val bootstrapHtml = """
        <!doctype html><html><head><meta charset="utf-8"></head><body>
        <script>window._smConf = __SM_CONF__; window._smReadyFuncs = []; window.SMSdk = {};</script>
        </body></html>
    """.trimIndent()

    suspend fun fetch(timeoutMs: Long = 25_000): String {
        val source = withContext(Dispatchers.IO) { downloadSdk() }
        return withContext(Dispatchers.Main) { runWebView(source, timeoutMs) }
    }

    private fun downloadSdk(): String {
        val conn = URL(sdkUrl).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.setRequestProperty("User-Agent", CHROME_UA)
        return try {
            val code = conn.responseCode
            require(code == 200) { "设备令牌组件下载失败：HTTP $code" }
            val bytes = conn.inputStream.use { it.readBytes() }
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
            // 只执行复核过的版本：官方会原地替换同一路径的文件，内容变了就停，
            // 等我们人工看过新文件再把校验值加进清单。
            require(digest in REVIEWED_SDK_SHA256) {
                "官网设备令牌组件已更新，需要更新盒签到最新版后重试"
            }
            AppLog.info(context, "token", "SDK 下载完成 ${bytes.size} 字节 sha=${digest.take(12)}")
            bytes.toString(Charsets.UTF_8)
        } catch (e: Exception) {
            AppLog.error(context, "token", "SDK 下载/校验失败", e)
            throw e
        } finally {
            conn.disconnect()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun runWebView(source: String, timeoutMs: Long): String =
        suspendCancellableCoroutine { cont ->
            val webView = WebView(context)
            val handler = Handler(Looper.getMainLooper())
            var finished = false
            var poll: Runnable? = null
            // SDK 内部出错时会回调 onError：把错误码留下来，超时时能说清是哪一步坏了
            var sdkError: String? = null

            fun cleanup() {
                poll?.let { handler.removeCallbacks(it) }
                webView.stopLoading()
                webView.destroy()
            }

            fun succeed(token: String) {
                if (finished) return
                finished = true
                cleanup()
                AppLog.info(context, "token", "设备令牌已获取")
                cont.resume(token)
            }

            fun fail(message: String) {
                if (finished) return
                finished = true
                cleanup()
                cont.resumeWithException(IllegalStateException(message))
            }

            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                userAgentString = CHROME_UA
            }
            webView.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                    // 官方 SDK 把错误打在 console 里；只留警告以上，TIP/LOG 太吵
                    val level = message.messageLevel()
                    if (level == android.webkit.ConsoleMessage.MessageLevel.WARNING ||
                        level == android.webkit.ConsoleMessage.MessageLevel.ERROR
                    ) {
                        val text = message.message().take(200)
                        sdkError = text
                        AppLog.warn(context, "token", "WebView $level: $text")
                    }
                    return true
                }
            }
            webView.webViewClient = object : WebViewClient() {
                override fun onReceivedError(view: WebView, request: android.webkit.WebResourceRequest, error: android.webkit.WebResourceError) {
                    AppLog.warn(context, "token", "WebView 请求失败 ${request.url} ${error.description}")
                }

                override fun onPageFinished(view: WebView, url: String) {
                    view.evaluateJavascript(source, null)

                    var attempts = 0
                    val maxAttempts = (timeoutMs / 100).toInt()
                    poll = object : Runnable {
                        override fun run() {
                            if (finished) return
                            view.evaluateJavascript(POLL_JS) { raw ->
                                if (finished) return@evaluateJavascript
                                val token = unquote(raw).trim()
                                if (tokenPattern.matches(token)) succeed(token)
                            }
                            attempts++
                            if (attempts >= maxAttempts) {
                                val hint = sdkError?.let { "（SDK 报错 $it）" }.orEmpty()
                                AppLog.error(context, "token", "等待设备令牌超时$hint")
                                fail("等待设备令牌超时$hint（SDK 未返回 B 开头 88 位令牌）")
                            } else {
                                handler.postDelayed(this, 100)
                            }
                        }
                    }
                    handler.post(poll!!)
                }
            }

            cont.invokeOnCancellation { fail("已取消") }

            webView.loadDataWithBaseURL(
                "https://www.xiaoheihe.cn/",
                bootstrapHtml.replace("__SM_CONF__", smConf),
                "text/html",
                "utf-8",
                null,
            )
        }

    private fun unquote(raw: String?): String {
        val value = raw ?: return ""
        if (value == "null" || value.isEmpty()) return ""
        if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length - 1)
        }
        return value
    }

    companion object {
        /**
         * 复核过的官方 SDK 校验值。
         *
         * 官方会在同一个 URL 上原地替换文件（2026-11 与 2026-12 各一次），路径和版本号都不变。
         * 每次换内容都要人工看过新文件再往这里加一条——只放确实读过、确认只跟
         * fp-it.portal101.cn 通信的版本。
         */
        private val REVIEWED_SDK_SHA256 = setOf(
            // 2026-11 复核：web 版 SDK，配置键与 getDeviceId 接口一致
            "654b94891624c759ba1b887b39261d8e894144da5f56a6dc42b5b6e0d66562f9",
            // 2026-12-01 复核：同一路径原地替换，仍只连 fp-it.portal101.cn/deviceprofile/v4
            "6654d4b947cec7b6064195587bfdbd334bc21071594bed8df9fcd1402323e47b",
        )

        private const val CHROME_UA =
            "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/143.0.7499.192 Mobile Safari/537.36"

        private const val POLL_JS =
            "(function(){try{if(window.SMSdk&&window.SMSdk.getDeviceId){var t=window.SMSdk.getDeviceId();return t?String(t):''}return ''}catch(e){return ''}})()"
    }
}
