package com.heybox.checkin.data

import org.json.JSONObject
import java.net.URL

/**
 * 企业微信群机器人。
 *
 * 协议：POST `https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=…`，JSON body，
 * 返回 `{"errcode":0,"errmsg":"ok"}`；每个机器人每分钟最多 20 条，我们一天 1–3 条足够。
 * markdown 支持 `<font color="info|warning|comment">`，所以成败能用颜色区分。
 */
internal object WeComChannel : PushChannel {

    override val kind = PushKind.WeCom

    override val guide = "企业微信 → 群设置 → 群机器人 → 添加机器人，复制 webhook 地址。"

    override val secretLabel: String? = null

    private const val HOST = "qyapi.weixin.qq.com"
    private const val PATH = "/cgi-bin/webhook/send"

    /**
     * 只允许企业微信官方域名：粘贴错了或指向别处时，宁可直接拒绝，
     * 也不要把 key 发到不受信任的服务器上。
     */
    override fun validate(url: String): String? {
        val raw = url.trim()
        if (raw.isEmpty()) return "先粘贴 webhook 地址"
        val parsed = runCatching { URL(raw) }.getOrNull() ?: return "地址格式不对"
        if (parsed.protocol != "https") return "地址要以 https:// 开头"
        if (!parsed.host.equals(HOST, ignoreCase = true)) return "不是企业微信群机器人地址"
        if (parsed.path != PATH) return "不是企业微信群机器人地址"
        if (credentialOf(parsed).isNullOrBlank()) return "地址里缺少 key"
        return null
    }

    override fun tail(url: String): String? =
        runCatching { credentialOf(URL(url.trim())) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.takeLast(4)

    private fun credentialOf(parsed: URL): String? =
        parsed.query
            ?.split('&')
            ?.firstOrNull { it.startsWith("key=") }
            ?.substringAfter("key=")

    override fun build(url: String, secret: String, message: PushMessage, now: Long): PushRequest {
        val body = StringBuilder()
        body.append("## ").append(message.title).append('\n')
        val color = if (message.success) "info" else "warning"
        message.lines.forEachIndexed { index, line ->
            if (index == 0) {
                body.append("> <font color=\"$color\">").append(line).append("</font>\n")
            } else {
                body.append("> ").append(line).append('\n')
            }
        }
        message.hint?.let { body.append("> ").append(it).append('\n') }
        body.append("> <font color=\"comment\">").append(formatStamp(message.time)).append("</font>")
        val payload = JSONObject()
            .put("msgtype", "markdown")
            .put("markdown", JSONObject().put("content", PushWebhooks.truncate(body.toString())))
        return PushRequest(url.trim(), payload.toString())
    }

    override fun failureOf(body: String): String? {
        val json = jsonOf(body) ?: return "企业微信响应异常，检查地址是否正确"
        val errcode = json.optInt("errcode", -1)
        if (errcode == 0) return null
        val raw = json.optString("errmsg")
        return when (errcode) {
            93000 -> "地址无效或机器人已被移除，到群设置里重新复制"
            45009 -> "发送太频繁（每个机器人每分钟最多 20 条），稍后再试"
            else -> "企业微信返回 $errcode：${raw.ifBlank { "未知错误" }}"
        }
    }
}