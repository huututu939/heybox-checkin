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

    override fun execute(request: PreparedRequest): String {
        val attempts = if (retryable(request)) 3 else 1
        var last: Throwable? = null
        repeat(attempts) { index ->
            try {
                return delegate.execute(request)
            } catch (e: Throwable) {
                val transient = e is IOException || (e is HeyboxHttpException && e.status in 500..599)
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
        if (request.body != null) return false
        if (!request.url.startsWith("https://api.xiaoheihe.cn/") &&
            !request.url.startsWith("https://data.xiaoheihe.cn/")
        ) {
            return false
        }
        // 签到是 GET，但有副作用；重复提交可能触发风控，交给 TaskRunner 查状态。
        return !request.url.contains("/task/sign_v3/sign")
    }
}