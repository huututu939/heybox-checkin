package com.heybox.checkin.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 飞书群机器人。
 *
 * 协议：POST `https://open.feishu.cn/open-apis/bot/v2/hook/{token}`，返回 `code/msg`
 * （**注意是 `code`，不是企业微信/钉钉的 `errcode`**）。
 *
 * 飞书没有独立的 markdown 消息类型，格式化内容只能走 `interactive` 卡片：
 * header 上色（成功绿 / 失败红）比纯文本好认，正文放一个 markdown 元素。
 *
 * 加签算法与钉钉互为镜像，别写混：
 *   stringToSign = timestamp + "\n" + secret   （timestamp 为**秒**）
 *   sign = Base64(HMAC-SHA256(key = stringToSign, message = 空))
 * 两个参数放在**请求体顶层**，和 `msg_type`、`card` 同级；不是 query，也不是放进 card。
 */
internal object FeishuChannel : PushChannel {

    override val kind = PushKind.Feishu

    override val guide = "飞书 → 群设置 → 群机器人 → 添加机器人 → 自定义机器人，复制 webhook 地址。"

    override val secretLabel = "签名校验密钥（可选）"

    private const val HOST = "open.feishu.cn"
    private const val PATH_PREFIX = "/open-apis/bot/v2/hook/"

    override fun validate(url: String): String? {
        val raw = url.trim()
        if (raw.isEmpty()) return "先粘贴 webhook 地址"
        val parsed = runCatching { URL(raw) }.getOrNull() ?: return "地址格式不对"
        if (parsed.protocol != "https") return "地址要以 https:// 开头"
        if (!parsed.host.equals(HOST, ignoreCase = true)) return "不是飞书群机器人地址"
        if (!parsed.path.startsWith(PATH_PREFIX)) return "不是飞书群机器人地址"
        if (credentialOf(parsed).isNullOrBlank()) return "地址里缺少 token"
        return null
    }

    override fun tail(url: String): String? =
        runCatching { credentialOf(URL(url.trim())) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.takeLast(4)

    private fun credentialOf(parsed: URL): String? =
        parsed.path.removePrefix(PATH_PREFIX).trim('/').takeIf { it.isNotEmpty() }

    /** 见类注释里的算法；单独抽出来是为了能用固定向量做黄金测试。 */
    internal fun sign(secret: String, timestamp: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec("$timestamp\n$secret".toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val digest = mac.doFinal(ByteArray(0))
        return java.util.Base64.getEncoder().encodeToString(digest)
    }

    override fun build(url: String, secret: String, message: PushMessage, now: Long): PushRequest {
        // 首行是结果本身（增量/原因），加粗；其余明细和提示照常排
        val content = StringBuilder()
        message.lines.forEachIndexed { index, line ->
            if (index == 0) content.append("**").append(line).append("**\n")
            else content.append(line).append('\n')
        }
        message.hint?.let { content.append(it).append('\n') }
        content.append(formatStamp(message.time))

        val card = JSONObject()
            .put("config", JSONObject().put("wide_screen_mode", true))
            .put(
                "header",
                JSONObject()
                    .put("template", if (message.success) "green" else "red")
                    .put(
                        "title",
                        JSONObject().put("tag", "plain_text").put("content", message.title),
                    ),
            )
            .put(
                "elements",
                JSONArray().put(
                    JSONObject()
                        .put("tag", "markdown")
                        .put("content", PushWebhooks.truncate(content.toString())),
                ),
            )

        val payload = JSONObject()
            .put("msg_type", "interactive")
            .put("card", card)

        // 签名放请求体顶层；secret 为空时完全不加，等价于只开了关键词/IP 白名单
        val key = secret.trim()
        if (key.isNotEmpty()) {
            val timestamp = (now / 1000).toString() // 飞书要秒级
            payload.put("timestamp", timestamp).put("sign", sign(key, timestamp))
        }
        return PushRequest(url.trim(), payload.toString())
    }

    override fun failureOf(body: String): String? {
        val json = jsonOf(body) ?: return "飞书响应异常，检查地址是否正确"
        val code = json.optInt("code", -1)
        if (code == 0) return null
        val raw = json.optString("msg")
        return when (code) {
            // 线上实测：地址里的 token 无效就是这个码，比「格式错」更具体
            19001 -> "地址里的 token 无效，到群里重新复制 webhook 地址"
            19024 -> "飞书拒绝了这条消息：检查安全设置的关键词是否为「盒签」，或改用签名校验并填入密钥"
            19021 -> "签名校验失败：密钥不对，或手机时间与服务器差太多，校准后重试"
            19022 -> "IP 不在白名单里，改回关键词或签名校验"
            11232 -> "发送太频繁（每分钟最多 100 条），稍后再试"
            else -> "飞书返回 $code：${raw.ifBlank { "未知错误" }}"
        }
    }
}