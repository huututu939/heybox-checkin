package com.heybox.checkin

import com.heybox.checkin.data.DingTalkChannel
import com.heybox.checkin.data.FeishuChannel
import com.heybox.checkin.data.PushKind
import com.heybox.checkin.data.PushWebhooks
import com.heybox.checkin.data.WeComChannel
import com.heybox.checkin.data.pushReceipt
import com.heybox.checkin.data.resultMessage
import com.heybox.checkin.data.testMessage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/**
 * 三个推送渠道的地址校验、消息构造与加签。
 *
 * 加签用固定 timestamp + secret 的黄金向量钉死——钉钉和飞书的算法互为镜像
 * （一个拿 secret 当密钥签 `ts\nsecret`，另一个拿 `ts\nsecret` 当密钥签空串），
 * 写反了功能照样能跑通单测，只有固定向量能抓住。
 */
class PushChannelTest {

    private val wecom = "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=demo-key-abcd"
    private val dingtalk = "https://oapi.dingtalk.com/robot/send?access_token=demo-token-wxyz"
    private val feishu = "https://open.feishu.cn/open-apis/bot/v2/hook/demo-hook-7890"

    private val secret = "SECtestsecret1234567890"

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance().apply {
            clear()
            set(year, month - 1, day, hour, minute, 0)
        }.timeInMillis

    // ---- 地址校验 ----

    @Test
    fun `企业微信地址校验`() {
        assertNull(WeComChannel.validate(wecom))
        assertNull(WeComChannel.validate("  $wecom  "))
        assertNotNull(WeComChannel.validate(""))
        assertNotNull(WeComChannel.validate("http://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=abc"))
        assertNotNull(WeComChannel.validate("https://evil.example.com/cgi-bin/webhook/send?key=abc"))
        assertNotNull(WeComChannel.validate("https://qyapi.weixin.qq.com/cgi-bin/webhook/send"))
        assertNotNull(WeComChannel.validate("https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key="))
    }

    @Test
    fun `钉钉地址校验`() {
        assertNull(DingTalkChannel.validate(dingtalk))
        assertNotNull(DingTalkChannel.validate("http://oapi.dingtalk.com/robot/send?access_token=abc"))
        assertNotNull(DingTalkChannel.validate("https://oapi.dingtalk.com/robot/send"))
        assertNotNull(DingTalkChannel.validate("https://oapi.dingtalk.com/robot/send?access_token="))
        assertNotNull(DingTalkChannel.validate("https://qyapi.weixin.qq.com/robot/send?access_token=abc"))
        assertNotNull(DingTalkChannel.validate("https://oapi.dingtalk.com/robot/other?access_token=abc"))
    }

    @Test
    fun `飞书地址校验`() {
        assertNull(FeishuChannel.validate(feishu))
        assertNotNull(FeishuChannel.validate("http://open.feishu.cn/open-apis/bot/v2/hook/abc"))
        assertNotNull(FeishuChannel.validate("https://open.feishu.cn/open-apis/bot/v2/hook/"))
        assertNotNull(FeishuChannel.validate("https://open.feishu.cn/open-apis/bot/v1/hook/abc"))
        assertNotNull(FeishuChannel.validate("https://evil.example.com/open-apis/bot/v2/hook/abc"))
    }

    @Test
    fun `三个渠道的凭证尾号`() {
        assertEquals("abcd", WeComChannel.tail(wecom))
        assertEquals("wxyz", DingTalkChannel.tail(dingtalk))
        assertEquals("7890", FeishuChannel.tail(feishu))
        assertNull(WeComChannel.tail("https://qyapi.weixin.qq.com/cgi-bin/webhook/send"))
        assertNull(FeishuChannel.tail("https://open.feishu.cn/open-apis/bot/v2/hook/"))
    }

    // ---- 共用标题逻辑 ----

    @Test
    fun `成功标题`() {
        val message = resultMessage(success = true, text = "经验 +90 · H 币 +300", now = at(2026, 11, 30, 8, 12))
        assertEquals("盒签 · 签到完成", message.title)
        assertEquals(listOf("经验 +90 · H 币 +300"), message.lines)
        assertNull(message.hint)
    }

    @Test
    fun `今天已完成用另一个标题`() {
        val message = resultMessage(success = true, text = "今天已完成，跳过", now = at(2026, 11, 30, 9, 0))
        assertEquals("盒签 · 今日已完成", message.title)
    }

    @Test
    fun `连续漏签标题带天数`() {
        val message = resultMessage(success = false, text = "连接超时", streak = 3, now = at(2026, 11, 30, 9, 0))
        assertEquals("盒签 · 连续 3 天没签上", message.title)
    }

    @Test
    fun `失败标题与建议`() {
        val message = resultMessage(
            success = false,
            text = "连接超时",
            hint = "检查手机网络，等下次自动重试",
            now = at(2026, 11, 29, 19, 55),
        )
        assertEquals("盒签 · 签到失败", message.title)
        assertEquals("检查手机网络，等下次自动重试", message.hint)
    }

    @Test
    fun `成功时忽略建议`() {
        val message = resultMessage(success = true, text = "经验 +1", hint = "不该出现", now = at(2026, 11, 30, 9, 0))
        assertNull(message.hint)
    }

    @Test
    fun `测试消息`() {
        val message = testMessage(at(2026, 11, 30, 9, 41))
        assertEquals("盒签 · 推送测试", message.title)
        assertTrue(message.success)
    }

    // ---- 各渠道的消息体 ----

    @Test
    fun `企业微信正文带颜色`() {
        val message = resultMessage(success = false, text = "连接超时", hint = "检查网络", now = at(2026, 11, 29, 19, 55))
        val body = JSONObject(WeComChannel.build(wecom, "", message, message.time).body)
        assertEquals("markdown", body.getString("msgtype"))
        val content = body.getJSONObject("markdown").getString("content")
        assertTrue(content.contains("## 盒签 · 签到失败"))
        assertTrue(content.contains("color=\"warning\""))
        assertTrue(content.contains("检查网络"))
        assertTrue(content.contains("11月29日 19:55"))
    }

    @Test
    fun `钉钉正文不带颜色且带标题`() {
        val message = resultMessage(success = true, text = "经验 +90", now = at(2026, 11, 30, 8, 12))
        val body = JSONObject(DingTalkChannel.build(dingtalk, "", message, message.time).body)
        assertEquals("markdown", body.getString("msgtype"))
        val markdown = body.getJSONObject("markdown")
        assertEquals("盒签 · 签到完成", markdown.getString("title"))
        val text = markdown.getString("text")
        assertTrue(text.contains("经验 +90"))
        assertTrue(text.contains("11月30日 08:12"))
        // 钉钉的 markdown 不支持 font color，混进去会原样显示成标签
        assertFalse(text.contains("font color"))
    }

    @Test
    fun `飞书用卡片且颜色随成败变化`() {
        val ok = resultMessage(success = true, text = "经验 +90", now = at(2026, 11, 30, 8, 12))
        val okCard = JSONObject(FeishuChannel.build(feishu, "", ok, ok.time).body)
            .getJSONObject("card")
        assertEquals("green", okCard.getJSONObject("header").getString("template"))

        val bad = resultMessage(success = false, text = "连接超时", now = at(2026, 11, 30, 8, 12))
        val badBody = JSONObject(FeishuChannel.build(feishu, "", bad, bad.time).body)
        assertEquals("interactive", badBody.getString("msg_type"))
        assertEquals("red", badBody.getJSONObject("card").getJSONObject("header").getString("template"))
    }

    @Test
    fun `飞书正文包含内容与时间`() {
        val message = resultMessage(success = true, text = "经验 +90", now = at(2026, 11, 30, 8, 12))
        val element = JSONObject(FeishuChannel.build(feishu, "", message, message.time).body)
            .getJSONObject("card")
            .getJSONArray("elements")
            .getJSONObject(0)
        val content = element.getString("content")
        assertTrue(content.contains("经验 +90"))
        assertTrue(content.contains("11月30日 08:12"))
    }

    @Test
    fun `长文本截断到字节上限内`() {
        val message = resultMessage(success = false, text = "超长原因".repeat(2000), now = at(2026, 11, 30, 9, 0))
        val payload = WeComChannel.build(wecom, "", message, message.time).body
        val content = JSONObject(payload).getJSONObject("markdown").getString("content")
        assertTrue(content.toByteArray(Charsets.UTF_8).size <= 3_800)
    }

    // ---- 加签：黄金向量 ----

    @Test
    fun `钉钉加签黄金向量`() {
        val timestamp = "1700000000000"
        assertEquals("DIgNmDPSuof38xh133eRNOmAE5BwDTBd6ogR7/feFXM=", DingTalkChannel.sign(secret, timestamp))
    }

    @Test
    fun `钉钉加签参数追加到 query`() {
        val url = DingTalkChannel.signedUrl(dingtalk, secret, 1700000000000L)
        assertTrue(url.startsWith(dingtalk))
        assertTrue(url.contains("&timestamp=1700000000000"))
        // base64 里的 / 和 = 必须转义，否则 query 会被截断
        assertTrue(url.contains("sign=DIgNmDPSuof38xh133eRNOmAE5BwDTBd6ogR7%2FfeFXM%3D"))
    }

    @Test
    fun `钉钉密钥留空时不加签`() {
        assertEquals(dingtalk, DingTalkChannel.signedUrl(dingtalk, "", 1700000000000L))
        val message = testMessage(1700000000000L)
        val request = DingTalkChannel.build(dingtalk, "   ", message, message.time)
        assertEquals(dingtalk, request.url)
    }

    @Test
    fun `飞书签名黄金向量`() {
        val timestamp = "1700000000"
        assertEquals("dun+klq00C+SXUob+Ewx/QTiRid7R+2cDyFH7ZB1Pd8=", FeishuChannel.sign(secret, timestamp))
    }

    @Test
    fun `飞书签名放请求体顶层且用秒`() {
        val message = testMessage(1700000000000L)
        val body = JSONObject(FeishuChannel.build(feishu, secret, message, message.time).body)
        assertEquals("1700000000", body.getString("timestamp"))
        assertEquals("dun+klq00C+SXUob+Ewx/QTiRid7R+2cDyFH7ZB1Pd8=", body.getString("sign"))
        // 位置错了飞书会直接忽略签名，等于没开校验
        assertFalse(body.getJSONObject("card").has("sign"))
    }

    @Test
    fun `飞书密钥留空时不带签名`() {
        val message = testMessage(1700000000000L)
        val body = JSONObject(FeishuChannel.build(feishu, "", message, message.time).body)
        assertFalse(body.has("timestamp"))
        assertFalse(body.has("sign"))
    }

    // ---- 错误码映射 ----

    @Test
    fun `企业微信错误码`() {
        assertNull(WeComChannel.failureOf("""{"errcode":0,"errmsg":"ok"}"""))
        assertEquals(
            "地址无效或机器人已被移除，到群设置里重新复制",
            WeComChannel.failureOf("""{"errcode":93000,"errmsg":"invalid webhook url"}"""),
        )
        assertTrue(WeComChannel.failureOf("""{"errcode":45009,"errmsg":"api freq out of limit"}""")!!.contains("太频繁"))
    }

    @Test
    fun `钉钉错误码`() {
        assertNull(DingTalkChannel.failureOf("""{"errcode":0,"errmsg":"ok"}"""))
        assertTrue(
            DingTalkChannel.failureOf("""{"errcode":310000,"errmsg":"keywords not in content"}""")!!
                .contains("盒签"),
        )
        assertTrue(DingTalkChannel.failureOf("""{"errcode":300001,"errmsg":"token is not exist"}""")!!.contains("access_token"))
        // 线上实测无效 token 返回的是 300005，不是文档里写的 300001
        assertTrue(DingTalkChannel.failureOf("""{"errcode":300005,"errmsg":"token is not exist"}""")!!.contains("access_token"))
        assertTrue(DingTalkChannel.failureOf("""{"errcode":410100,"errmsg":"send too fast"}""")!!.contains("太频繁"))
    }

    @Test
    fun `飞书错误码`() {
        assertNull(FeishuChannel.failureOf("""{"code":0,"msg":"success"}"""))
        assertTrue(
            FeishuChannel.failureOf("""{"code":19024,"msg":"Key Words Not Found"}""")!!.contains("盒签"),
        )
        assertTrue(FeishuChannel.failureOf("""{"code":19021,"msg":"sign match fail"}""")!!.contains("签名校验失败"))
        assertTrue(FeishuChannel.failureOf("""{"code":11232,"msg":"rate limit"}""")!!.contains("太频繁"))
        // 线上实测地址里的 token 无效时返回 19001
        assertTrue(FeishuChannel.failureOf("""{"code":19001,"msg":"param invalid: incoming webhook access token invalid"}""")!!.contains("token"))
    }

    @Test
    fun `响应不是 JSON 时报错而不是抛异常`() {
        assertNotNull(WeComChannel.failureOf("<html>502 Bad Gateway</html>"))
        assertNotNull(FeishuChannel.failureOf(""))
    }

    // ---- 注册表 ----

    @Test
    fun `推送回执失败优先，没推过返回空`() {
        assertNull(pushReceipt(lastOkAt = 0L, lastError = null, lastErrorAt = 0L))
        val ok = pushReceipt(lastOkAt = 1_800_000_000_000L, lastError = null, lastErrorAt = 0L)!!
        assertTrue(ok.startsWith("上次推送成功"))
        val failed = pushReceipt(
            lastOkAt = 1_800_000_000_000L,
            lastError = "关键词不匹配",
            lastErrorAt = 1_800_100_000_000L,
        )!!
        assertTrue(failed.startsWith("上次推送失败"))
    }

    @Test
    fun `注册表按 kind 取到对应渠道`() {
        assertEquals(3, PushWebhooks.all.size)
        assertEquals(WeComChannel, PushWebhooks.byKind(PushKind.WeCom))
        assertEquals(DingTalkChannel, PushWebhooks.byKind(PushKind.DingTalk))
        assertEquals(FeishuChannel, PushWebhooks.byKind(PushKind.Feishu))
    }
}