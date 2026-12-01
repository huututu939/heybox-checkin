package com.heybox.checkin.data

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 推送渠道的公共骨架。
 *
 * 企业微信、钉钉、飞书的群机器人协议同形不同构：都是「一个 HTTPS 地址 + 一段 JSON」，
 * 但凭证位置（query / path）、加签算法、消息体格式和返回字段各不相同。这里把
 * 「签到结果长什么样」和「某个渠道怎么发」拆开——签到流程只认识 [PushMessage]，
 * 渠道差异全部收敛进各自的实现，加渠道时不用再动业务代码。
 */
internal enum class PushKind(val key: String, val label: String) {
    WeCom("wecom", "企业微信"),
    DingTalk("dingtalk", "钉钉"),
    Feishu("feishu", "飞书"),
}

/**
 * 渠道无关的签到结果。标题里的成败措辞在这里统一决定，各渠道只负责排版，
 * 免得三家各写一套「连续 N 天没签上」的逻辑还写得不一样。
 */
internal data class PushMessage(
    val title: String,
    val success: Boolean,
    val lines: List<String>,
    val hint: String?,
    val time: Long,
)

/** 一次发送要用的完整请求：地址（可能已带上加签参数）和 JSON 正文。 */
internal data class PushRequest(val url: String, val body: String)

internal interface PushChannel {
    val kind: PushKind

    /** 弹窗里告诉用户去哪儿复制地址。 */
    val guide: String

    /** 加签密钥输入框的标题；null 表示这个渠道不需要密钥。 */
    val secretLabel: String?

    /** @return null 表示地址合法；否则是给用户看的一句话。 */
    fun validate(url: String): String?

    /** 凭证末 4 位。界面只展示尾号，不回显完整地址。 */
    fun tail(url: String): String?

    fun build(url: String, secret: String, message: PushMessage, now: Long): PushRequest

    /** 解析响应；null 表示成功，否则是能直接展示给用户的失败原因。 */
    fun failureOf(body: String): String?
}

/** 签到结果 → 各渠道共用的标题与正文。 */
internal fun resultMessage(
    success: Boolean,
    text: String,
    hint: String? = null,
    streak: Int = 0,
    accountLabel: String? = null,
    now: Long = System.currentTimeMillis(),
): PushMessage {
    val base = when {
        success && text.contains("今天已完成") -> "盒签 · 今日已完成"
        success -> "盒签 · 签到完成"
        streak >= 2 -> "盒签 · 连续 $streak 天没签上"
        else -> "盒签 · 签到失败"
    }
    return PushMessage(
        title = if (accountLabel.isNullOrBlank()) base else "$base · $accountLabel",
        success = success,
        lines = text.trim().lines().map { it.trim() }.filter { it.isNotEmpty() },
        hint = hint?.trim()?.takeIf { it.isNotEmpty() && !success },
        time = now,
    )
}

internal fun testMessage(now: Long = System.currentTimeMillis()): PushMessage =
    PushMessage(
        title = "盒签 · 推送测试",
        success = true,
        lines = listOf("通了，签到结果以后会发到这里"),
        hint = null,
        time = now,
    )

internal fun formatStamp(now: Long): String =
    SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(now))

/** 推送渠道列表里的一行回执；失败优先于成功，没推过返回 null。 */
internal fun pushReceipt(lastOkAt: Long, lastError: String?, lastErrorAt: Long): String? = when {
    !lastError.isNullOrBlank() && lastErrorAt > 0L -> "上次推送失败 · ${formatStamp(lastErrorAt)}"
    lastOkAt > 0L -> "上次推送成功 · ${formatStamp(lastOkAt)}"
    else -> null
}

/**
 * 渠道注册表与共用发送层。
 *
 * 三家都是阻塞式 HTTP，调用方要在 IO 线程执行。失败一律返回 [Result.failure]，
 * message 已经是可以直接展示的一句话——上层吞掉即可，不该影响签到主流程。
 */
internal object PushWebhooks {

    private const val TIMEOUT_MS = 5_000

    /** 企业微信 markdown 上限 4096 字节，留足余量；另两家没有更小的硬限制，统一按这个截。 */
    private const val MAX_BODY_BYTES = 3_800

    val all: List<PushChannel> = listOf(WeComChannel, DingTalkChannel, FeishuChannel)

    fun byKind(kind: PushKind): PushChannel = all.first { it.kind == kind }

    fun send(
        channel: PushChannel,
        url: String,
        secret: String,
        message: PushMessage,
        now: Long = System.currentTimeMillis(),
    ): Result<Unit> = runCatching {
        channel.validate(url)?.let { throw IllegalArgumentException(it) }
        val request = channel.build(url, secret, message, now)
        val conn = (URL(request.url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("User-Agent", "heybox-checkin")
        }
        try {
            conn.outputStream.use { it.write(request.body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("${channel.kind.label} HTTP $code")
            channel.failureOf(body)?.let { throw IllegalStateException(it) }
            Unit
        } finally {
            runCatching { conn.disconnect() }
        }
    }.recoverCatching { error ->
        // 网络类异常换成一句能行动的提示，其余保留原话
        if (error is IOException) {
            throw IllegalStateException("连不上${channel.kind.label}，检查网络后再试", error)
        }
        throw error
    }

    internal fun truncate(text: String): String {
        if (text.toByteArray(Charsets.UTF_8).size <= MAX_BODY_BYTES) return text
        var end = text.length
        while (end > 0 && text.substring(0, end).toByteArray(Charsets.UTF_8).size > MAX_BODY_BYTES) {
            end -= 50
        }
        return text.substring(0, end.coerceAtLeast(0))
    }
}

/** 把渠道返回体解析成 [JSONObject]；解析不出来时由调用方按「响应异常」处理。 */
internal fun jsonOf(body: String): JSONObject? = runCatching { JSONObject(body) }.getOrNull()