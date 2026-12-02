package com.heybox.checkin.core

import android.content.Context
import com.heybox.checkin.data.AppLog

/**
 * 包在真实 Transport 外面的日志层：每次请求与响应都留一笔，方便定位「卡在哪一步」。
 *
 * 只记 URL 的路径与关键参数，query 里的签名参数由 [AppLog.redact] 统一脱敏；
 * 响应体记摘要，够看清接口返回了什么状态。
 */
internal class LoggingTransport(
    private val context: Context,
    private val delegate: Transport = HttpTransport,
    private val tag: String = "http",
) : Transport {

    override fun execute(request: PreparedRequest): String {
        val method = if (request.body == null) "GET" else "POST"
        val path = pathOf(request.url)
        val started = System.currentTimeMillis()
        AppLog.info(context, tag, "→ $method $path")
        return try {
            val response = delegate.execute(request)
            val cost = System.currentTimeMillis() - started
            AppLog.info(context, tag, "← $method $path $cost ms ${AppLog.summarizeBody(response)}")
            response
        } catch (e: Exception) {
            val cost = System.currentTimeMillis() - started
            AppLog.error(context, tag, "✕ $method $path $cost ms ${e.javaClass.simpleName}: ${e.message}", e)
            throw e
        }
    }

    /** 只留路径与少量诊断参数：签名参数一律不带。 */
    private fun pathOf(url: String): String {
        val withoutQuery = url.substringBefore('?')
        val query = url.substringAfter('?', "")
        if (query.isEmpty()) return withoutQuery
        val keep = query.split('&').filter { part ->
            part.substringBefore('=') in KEEP_PARAMS
        }
        return if (keep.isEmpty()) withoutQuery else "$withoutQuery?${keep.joinToString("&")}"
    }

    private companion object {
        /** 这些参数不影响定位问题，又不含凭据，可以原样留着。 */
        val KEEP_PARAMS = setOf("type", "offset", "limit", "appid", "session_id", "time_")
    }
}
