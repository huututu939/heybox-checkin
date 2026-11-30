package com.heybox.checkin.data

import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 企业微信群机器人推送。
 *
 * 备用机不在身边时，签到结果只能回 App 看；把结果推到企业微信群，主力手机随手可见。
 * 协议：POST `https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=…`，JSON body，
 * 返回 `{"errcode":0,"errmsg":"ok"}`；每个机器人每分钟最多 20 条，我们一天 1–3 条足够。
 *
 * 地址里的 key 等同于发送凭证：只存本机、不进配置导出与历史备份，界面上只露尾号。
 */
object WeComWebhook {

    private const val HOST = "qyapi.weixin.qq.com"
    private const val PATH = "/cgi-bin/webhook/send"
    private const val TIMEOUT_MS = 5_000
    private const val MAX_MARKDOWN_BYTES = 3_800 // 官方上限 4096，留足余量

    /**
     * 校验 webhook 地址。只允许企业微信官方域名：粘贴错了或指向别处时，
     * 宁可直接拒绝，也不要把 key 发到不受信任的服务器上。
     *
     * @return null 表示合法；否则是给用户看的一句话原因。
     */
    fun validate(raw: String): String? {
        val url = raw.trim()
        if (url.isEmpty()) return "先粘贴 webhook 地址"
        val parsed = runCatching { URL(url) }.getOrNull() ?: return "地址格式不对"
        if (parsed.protocol != "https") return "地址要以 https:// 开头"
        if (!parsed.host.equals(HOST, ignoreCase = true)) return "不是企业微信群机器人地址"
        if (parsed.path != PATH) return "不是企业微信群机器人地址"
        if (keyOf(parsed).isNullOrBlank()) return "地址里缺少 key"
        return null
    }

    /** key 的末 4 位，给界面展示用；不合法或缺 key 时返回 null。 */
    fun keyTail(raw: String): String? =
        runCatching { keyOf(URL(raw.trim())) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.takeLast(4)

    private fun keyOf(parsed: URL): String? =
        parsed.query
            ?.split('&')
            ?.firstOrNull { it.startsWith("key=") }
            ?.substringAfter("key=")

    /**
     * 签到结果正文（企业微信 markdown）。
     * 成功首行用绿色，失败原因用橙色，时间用灰色；多行内容每行都进引用块。
     */
    internal fun resultMarkdown(
        success: Boolean,
        text: String,
        hint: String? = null,
        streak: Int = 0,
        now: Long = System.currentTimeMillis(),
    ): String {
        val title = when {
            success && text.contains("今天已完成") -> "盒签 · 今日已完成"
            success -> "盒签 · 签到完成"
            streak >= 2 -> "盒签 · 连续 $streak 天没签上"
            else -> "盒签 · 签到失败"
        }
        val body = StringBuilder()
        body.append("## ").append(title).append('\n')
        val lines = text.trim().lines().filter { it.isNotBlank() }
        val color = if (success) "info" else "warning"
        lines.forEachIndexed { index, line ->
            if (index == 0) {
                body.append("> <font color=\"$color\">").append(line).append("</font>\n")
            } else {
                body.append("> ").append(line).append('\n')
            }
        }
        if (!success) {
            hint?.takeIf { it.isNotBlank() }?.let { body.append("> ").append(it).append('\n') }
        }
        body.append("> <font color=\"comment\">").append(timeText(now)).append("</font>")
        return truncate(body.toString())
    }

    /** 设置页「发送测试」用。 */
    internal fun testMarkdown(now: Long = System.currentTimeMillis()): String =
        "## 盒签 · 推送测试\n" +
            "> <font color=\"info\">通了，签到结果以后会发到这里</font>\n" +
            "> <font color=\"comment\">${timeText(now)}</font>"

    /**
     * 发送一条 markdown 消息。阻塞调用，调用方要在 IO 线程执行。
     * 失败返回 Result.failure，message 已经是能直接展示给用户的一句话。
     */
    fun send(rawUrl: String, markdown: String): Result<Unit> = runCatching {
        validate(rawUrl)?.let { throw IllegalArgumentException(it) }
        val conn = (URL(rawUrl.trim()).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("User-Agent", "heybox-checkin")
        }
        try {
            val payload = org.json.JSONObject()
                .put("msgtype", "markdown")
                .put("markdown", org.json.JSONObject().put("content", markdown))
                .toString()
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("企业微信 HTTP $code")
            val json = runCatching { org.json.JSONObject(response) }.getOrNull()
                ?: throw IllegalStateException("企业微信响应异常")
            val errcode = json.optInt("errcode", -1)
            if (errcode != 0) {
                throw IllegalStateException(errorText(errcode, json.optString("errmsg")))
            }
        } finally {
            runCatching { conn.disconnect() }
        }
    }.recoverCatching { error ->
        // 网络类异常换成一句能行动的提示，其余保留原话
        if (error is IOException) {
            throw IllegalStateException("连不上企业微信，检查网络后再试", error)
        }
        throw error
    }

    private fun errorText(code: Int, raw: String): String = when (code) {
        93000 -> "地址无效或机器人已被移除，到群设置里重新复制"
        45009 -> "发送太频繁（每个机器人每分钟最多 20 条），稍后再试"
        else -> "企业微信返回 $code：${raw.ifBlank { "未知错误" }}"
    }

    private fun timeText(now: Long): String =
        SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(now))

    /** markdown 有 4096 字节上限；正常内容远小于它，这里只做防御性截断。 */
    private fun truncate(markdown: String): String {
        if (markdown.toByteArray(Charsets.UTF_8).size <= MAX_MARKDOWN_BYTES) return markdown
        var end = markdown.length
        while (end > 0 && markdown.substring(0, end).toByteArray(Charsets.UTF_8).size > MAX_MARKDOWN_BYTES) {
            end -= 50
        }
        return markdown.substring(0, end.coerceAtLeast(0))
    }
}
