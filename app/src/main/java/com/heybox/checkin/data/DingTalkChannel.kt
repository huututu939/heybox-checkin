package com.heybox.checkin.data

import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 钉钉群机器人。
 *
 * 协议：POST `https://oapi.dingtalk.com/robot/send?access_token=…`，返回 `errcode/errmsg`。
 * 安全设置三选一（关键词、加签、IP 白名单），开了加签才需要 secret——只配关键词
 * （关键词填「盒签」即可，我们的标题固定带这两个字）时密钥留空也能发。
 *
 * 加签算法（与企业微信之外的另一家飞书**互为镜像**，别写混）：
 *   stringToSign = timestamp + "\n" + secret   （timestamp 为毫秒）
 *   sign = URLEncode(Base64(HMAC-SHA256(key = secret, message = stringToSign)))
 * 两个参数追加在 URL 的 query 上，不是放进 body。
 *
 * markdown 不支持 `<font color>`，所以只靠标题文字区分成败。
 */
internal object DingTalkChannel : PushChannel {

    override val kind = PushKind.DingTalk

    override val guide = "钉钉 → 群设置 → 智能群助手 → 添加机器人 → 自定义，复制 webhook 地址。"

    override val secretLabel = "加签密钥（可选）"

    private const val HOST = "oapi.dingtalk.com"
    private const val PATH = "/robot/send"

    override fun validate(url: String): String? {
        val raw = url.trim()
        if (raw.isEmpty()) return "先粘贴 webhook 地址"
        val parsed = runCatching { URL(raw) }.getOrNull() ?: return "地址格式不对"
        if (parsed.protocol != "https") return "地址要以 https:// 开头"
        if (!parsed.host.equals(HOST, ignoreCase = true)) return "不是钉钉群机器人地址"
        if (parsed.path != PATH) return "不是钉钉群机器人地址"
        if (credentialOf(parsed).isNullOrBlank()) return "地址里缺少 access_token"
        return null
    }

    override fun tail(url: String): String? =
        runCatching { credentialOf(URL(url.trim())) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.takeLast(4)

    private fun credentialOf(parsed: URL): String? =
        parsed.query
            ?.split('&')
            ?.firstOrNull { it.startsWith("access_token=") }
            ?.substringAfter("access_token=")

    /** 加签参数：timestamp（毫秒）+ 签名。secret 为空时不加签，直接返回原地址。 */
    internal fun signedUrl(url: String, secret: String, now: Long): String {
        val key = secret.trim()
        if (key.isEmpty()) return url.trim()
        val timestamp = now.toString()
        val sign = URLEncoder.encode(sign(key, timestamp), "UTF-8")
        val separator = if (url.contains('?')) '&' else '?'
        return "${url.trim()}$separator" + "timestamp=$timestamp&sign=$sign"
    }

    /** 见类注释里的算法；单独抽出来是为了能用固定向量做黄金测试。 */
    internal fun sign(secret: String, timestamp: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val digest = mac.doFinal("$timestamp\n$secret".toByteArray(Charsets.UTF_8))
        return java.util.Base64.getEncoder().encodeToString(digest)
    }

    override fun build(url: String, secret: String, message: PushMessage, now: Long): PushRequest {
        // markdown 的 title 会出现在通知栏，正文里放完整内容
        val text = StringBuilder()
        text.append("### ").append(message.title).append("\n\n")
        message.lines.forEach { text.append("> ").append(it).append('\n') }
        message.hint?.let { text.append("> ").append(it).append('\n') }
        text.append("\n> ").append(formatStamp(message.time))
        val payload = JSONObject()
            .put("msgtype", "markdown")
            .put(
                "markdown",
                JSONObject()
                    .put("title", message.title)
                    .put("text", PushWebhooks.truncate(text.toString())),
            )
        return PushRequest(signedUrl(url, secret, now), payload.toString())
    }

    override fun failureOf(body: String): String? {
        val json = jsonOf(body) ?: return "钉钉响应异常，检查地址是否正确"
        val errcode = json.optInt("errcode", -1)
        if (errcode == 0) return null
        val raw = json.optString("errmsg")
        return when (errcode) {
            // 关键词校验没过是最常见的配置错误，直接说清怎么改
            310000 -> "钉钉拒绝了这条消息：检查安全设置的关键词是否为「盒签」，或改用加签并填入密钥"
            // 文档写的是 300001，线上实测无效 token 返回 300005，两个都兜住
            300001, 300005 -> "access_token 无效，到群里重新复制 webhook 地址"
            410100 -> "发送太频繁（每个机器人每分钟最多 20 条），稍后再试"
            else -> "钉钉返回 $errcode：${raw.ifBlank { "未知错误" }}"
        }
    }
}