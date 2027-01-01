package com.heybox.checkin.core.script

/**
 * JS 侧宿主能力回调（由原生 QuickJS 调用）。
 *
 * - [sync]：同步宿主调用（crypto / kv / log），返回 JSON 信封 `{ok, value|error}`。
 * - [startHttp] / [startTimer]：异步调用立即返回，完成后由实现方调 [QuickJsSession.completeHttp]。
 * - [cancelAll]：脚本结束/超时/取消时取消在途请求。
 */
internal interface QuickJsHost {
    fun sync(method: String, argsJson: String): String

    fun startHttp(id: Long, requestJson: String)

    fun startTimer(id: Long, delayMs: Long)

    fun cancelAll()
}
