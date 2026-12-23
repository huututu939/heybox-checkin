package com.heybox.checkin.testing

import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.TransportResponse

/**
 * 测试用的假传输层：按 URL 片段路由到预设响应。
 *
 * 平台客户端都是通过 [com.heybox.checkin.core.platform.PlatformHttp] 发请求的，
 * 把传输层换掉就等于换掉了整个网络——不需要 mock 框架，也不用真网。
 */
class FakeTransport : Transport {

    /** 发出去的请求，按顺序。断言「到底请求了哪个地址」用得上。 */
    val requests = mutableListOf<PreparedRequest>()

    private val routes = mutableListOf<Pair<String, (PreparedRequest) -> TransportResponse>>()

    /** URL 里含 [fragment] 的请求一律回 [body]。 */
    fun on(fragment: String, body: String, headers: Map<String, List<String>> = emptyMap()) {
        on(fragment) { TransportResponse(body, headers) }
    }

    /** URL 里含 [fragment] 的请求走自定义逻辑。 */
    fun on(fragment: String, response: (PreparedRequest) -> TransportResponse) {
        routes += fragment to response
    }

    /** URL 里含 [fragment] 的请求直接抛异常（断网、超时、限流都靠它）。 */
    fun fail(fragment: String, error: Throwable) {
        on(fragment) { throw error }
    }

    override fun execute(request: PreparedRequest): String = executeWithHeaders(request).body

    override fun executeWithHeaders(request: PreparedRequest): TransportResponse {
        requests += request
        val route = routes.firstOrNull { request.url.contains(it.first) }
        return route?.second?.invoke(request) ?: TransportResponse("{}")
    }
}
