package com.heybox.checkin.core

/**
 * 带 HTTP 状态码的异常。不同平台的客户端各写各的，但重试策略要统一看状态码，
 * 所以抽象出这一个共同点。
 */
interface HttpStatusException {
    val status: Int
}

/** 平台侧的 HTTP 异常。 */
class PlatformHttpException(override val status: Int, val body: String) :
    Exception("HTTP $status: ${body.take(120)}"),
    HttpStatusException
