package com.heybox.checkin.core

import java.io.IOException

/**
 * 只对安全 GET 做短重试：移动网络下 DNS 抖动、连接被重置、偶发 502 很常见，
 * 单次失败不该让当天的签到直接作废。
 *
 * 有副作用的 POST 和签到请求不重试：前者可能重复上报，后者可能重复签到。
 * 签到遇网络异常由 [TaskRunner] 先查签到状态再决定，避免为了可靠性把请求打成高频。
 */
internal class RetryingTransport(
    private val delegate: Transport = HttpTransport,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) : Transport {

    override fun execute(request: PreparedRequest): String = executeWithHeaders(request).body

    override fun executeWithHeaders(request: PreparedRequest): TransportResponse {
        val attempts = if (retryable(request)) 3 else 1
        var last: Throwable? = null
        repeat(attempts) { index ->
            try {
                return delegate.executeWithHeaders(request)
            } catch (e: Throwable) {
                val transient = e is IOException || (e is HttpStatusException && e.status in 500..599)
                if (!transient) throw e
                last = e
                if (index < attempts - 1) {
                    // 第一次很快重试，第二次多等一会儿，给网络切换留时间
                    sleep(if (index == 0) 1_000L else 3_000L)
                }
            }
        }
        throw last ?: IllegalStateException("请求失败")
    }

    private fun retryable(request: PreparedRequest): Boolean {
        // 有请求体的一律不重试：POST 可能重复上报/重复签到
        if (request.body != null) return false
        val url = request.url
        return when {
            // 小黑盒：除签到本身（GET 但有副作用）都可以短重试
            url.startsWith("https://api.xiaoheihe.cn/") ||
                url.startsWith("https://data.xiaoheihe.cn/") ->
                !url.contains("/task/sign_v3/sign")
            // 新平台只重试明确的读接口；贴吧的 POST 在上面已被排除
            url.startsWith("https://api.bilibili.com/x/web-interface/nav") -> true
            url.startsWith("https://api.bilibili.com/x/member/web/exp/log") -> true
            url.startsWith("https://passport.bilibili.com/x/passport-login/web/qrcode/poll") -> true
            // 网易云：只重试扫码轮询，签到与账号读写不重试
            url.startsWith("https://music.163.com/api/login/qrcode/client/login") -> true
            url.startsWith("https://tieba.baidu.com/") -> true
            else -> false
        }
    }
}
