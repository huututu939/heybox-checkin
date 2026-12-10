package com.heybox.checkin.core.platform

import android.content.Context
import android.webkit.CookieManager
import com.heybox.checkin.core.platform.bilibili.BilibiliClient
import com.heybox.checkin.core.platform.kuro.KuroClient
import com.heybox.checkin.core.platform.kuro.KuroLoginResult
import com.heybox.checkin.core.platform.kuro.KuroSmsResult
import com.heybox.checkin.core.platform.netease.NeteaseClient
import com.heybox.checkin.core.platform.skland.SklandClient
import com.heybox.checkin.core.platform.skland.SklandDevice
import com.heybox.checkin.core.platform.tieba.TiebaClient
import com.heybox.checkin.data.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 平台登录的通用入口。
 *
 * B 站扫码、手机号网页；两种方式最后都产出同一份 [PlatformAuth]，
 * 上层不需要知道这个平台是怎么登的。
 */
internal class PlatformAuthenticator(private val context: Context) {

    private val http = PlatformHttp(
        Platforms.transport(context),
        userAgent = Platforms.webViewUserAgent(context),
    )

    /** 森空岛扫码和签到必须用同一个设备 id。 */
    private val sklandDeviceId by lazy { SklandDevice.id(context) }

    /** 生成登录二维码的内容。网络请求放 IO 线程，不能占主线程。 */
    suspend fun qrPayload(platform: Platform): Pair<String, String> = withContext(Dispatchers.IO) {
        when (platform) {
            Platform.BILIBILI -> BilibiliClient(http).generateQr()
            Platform.NETEASE -> NeteaseClient(http).generateQr()
            Platform.SKLAND -> SklandClient(http, sklandDeviceId).generateQr()
            else -> error("${platform.label} 不支持扫码登录")
        }
    }

    /** 轮询一次扫码状态。 */
    suspend fun pollQr(platform: Platform, key: String): QrState = withContext(Dispatchers.IO) {
        when (platform) {
            Platform.BILIBILI -> BilibiliClient(http).pollQr(key)
            Platform.NETEASE -> NeteaseClient(http).pollQr(key)
            Platform.SKLAND -> SklandClient(http, sklandDeviceId).pollQr(key)
            else -> QrState.Failed("${platform.label} 不支持扫码登录")
        }
    }

    /** 库街区：发短信验证码。 */
    suspend fun sendKuroSms(phone: String): KuroSmsResult = withContext(Dispatchers.IO) {
        KuroClient(http).sendSms(phone)
    }

    /** 库街区：验证码换 token。 */
    suspend fun loginKuro(phone: String, code: String): KuroLoginResult = withContext(Dispatchers.IO) {
        KuroClient(http).login(phone, code)
    }

    /**
     * 手机号登录用的网页。
     *
     * B 站与百度的短信接口都要过极验滑块，客户端自己拼表单会被风控直接拒掉；
     * 交给平台自己的 H5 登录页，滑块、验证码、风控都由页面处理，登录完把 Cookie 取回来。
     */
    fun webLoginUrl(platform: Platform): String = when (platform) {
        Platform.BILIBILI ->
            "https://passport.bilibili.com/h5-app/passport/login?gourl=https%3A%2F%2Fwww.bilibili.com%2F"
        Platform.TIEBA ->
            "https://wappass.baidu.com/passport/?login&u=https%3A%2F%2Ftieba.baidu.com%2F"
        // 网易云的手机号登录只在内嵌登录页里能用；裸首页在手机上会被判成桌面环境
        Platform.NETEASE ->
            "https://music.163.com/login?targetUrl=https%3A%2F%2Fmusic.163.com%2F"
        Platform.MIHOYO -> "https://user.mihoyo.com/#/login/captcha"
        Platform.SKLAND -> "https://www.skland.com/"
        Platform.KURO -> "https://www.kurobbs.com/"
        Platform.HEYBOX -> "https://www.xiaoheihe.cn/"
    }

    /** 网页登录会把凭据写在主域或登录域上，两处都要查。 */
    private fun cookieUrls(platform: Platform): List<String> = when (platform) {
        Platform.BILIBILI -> listOf("https://www.bilibili.com/", "https://passport.bilibili.com/")
        Platform.TIEBA -> listOf(
            "https://tieba.baidu.com/",
            "https://wappass.baidu.com/",
            "https://passport.baidu.com/",
        )
        Platform.NETEASE -> listOf("https://music.163.com/")
        Platform.MIHOYO -> listOf("https://user.mihoyo.com/")
        Platform.SKLAND -> emptyList()
        Platform.KURO -> emptyList()
        Platform.HEYBOX -> emptyList()
    }

    /**
     * 从网页 Cookie 里取这个平台的凭据。
     *
     * 取不到说明用户还没登完。
     */
    fun cookiesFromBrowser(platform: Platform): Pair<Map<String, String>, String>? {
        val manager = CookieManager.getInstance()
        val urls = cookieUrls(platform)
        if (urls.isEmpty()) return null
        val main = readCookies(manager, urls.first()) ?: emptyMap()
        // 凭据必须来自主域。登录域上可能有登录中途留下的同名临时 Cookie，
        // 拿它去调接口，百度会判成「未登录」——明明网页里已经登上了。
        val credential = when (platform) {
            Platform.BILIBILI ->
                if (main["SESSDATA"].isNullOrBlank() || main["DedeUserID"].isNullOrBlank()) null
                else main["DedeUserID"]
            Platform.TIEBA -> main["BDUSS"]?.takeIf { it.isNotBlank() }
            Platform.NETEASE -> main["MUSIC_U"]?.takeIf { it.isNotBlank() }
            Platform.MIHOYO -> mihoyoUid(main)?.takeIf {
                !main["ltoken"].isNullOrBlank() || !main["ltoken_v2"].isNullOrBlank()
            }
            Platform.SKLAND -> null
            Platform.KURO -> null
            Platform.HEYBOX -> null
        } ?: return null

        val cookies = linkedMapOf<String, String>()
        for ((name, value) in main) cookies[name] = value
        for (url in urls.drop(1)) {
            readCookies(manager, url)?.forEach { (name, value) ->
                if (name !in cookies) cookies[name] = value
            }
        }
        return cookies to credential
    }

    private fun readCookies(manager: CookieManager, url: String): Map<String, String>? {
        val raw = manager.getCookie(url) ?: return null
        val out = linkedMapOf<String, String>()
        for (part in raw.split(';')) {
            val item = part.trim()
            if (!item.contains('=')) continue
            val name = item.substringBefore('=').trim()
            val value = item.substringAfter('=').trim()
            if (name.isNotEmpty() && value.isNotEmpty()) out[name] = value
        }
        return out.ifEmpty { null }
    }

    /**
     * 进登录页前清掉网页会话。
     *
     * 不清的话，一进页面就直接读到上一次的 Cookie，会被当成已经登录，
     * 重登也就成了空转。
     */
    fun clearWebCookies() {
        val manager = CookieManager.getInstance()
        manager.removeAllCookies(null)
        manager.flush()
    }

    /**
     * 用 Cookie 换完整的账号信息。
     *
     * B 站/贴吧的账号 id 就在 Cookie 里；网易云的 userId 必须再查一次接口，
     * 不能拿 MUSIC_U 当账号标识（重新登录会变，备份也认不回来）。
     */
    suspend fun resolve(platform: Platform, cookies: Map<String, String>): PlatformAuth? =
        withContext(Dispatchers.IO) {
            when (platform) {
                Platform.NETEASE -> NeteaseClient(http).account(cookies)?.let {
                    PlatformAuth(
                        cookies = cookies.filterValues { value -> value.isNotBlank() },
                        accountId = it.id,
                        displayName = it.nickname,
                    )
                }
                Platform.BILIBILI -> {
                    val mid = cookies["DedeUserID"]?.takeIf { it.isNotBlank() } ?: return@withContext null
                    val name = runCatching { BilibiliClient(http).nav(cookies).uname }
                        .getOrNull()
                        ?.takeIf { it.isNotBlank() }
                    PlatformAuth(cookies, mid, name)
                }
                Platform.TIEBA -> {
                    val hash = cookies["BDUSS"]?.takeIf { it.isNotBlank() }
                        ?.let { hashAccount(it) }
                        ?: return@withContext null
                    val name = runCatching { TiebaClient(http).userName(cookies) }.getOrNull()
                    PlatformAuth(cookies, hash, name)
                }
                Platform.HEYBOX -> null
                Platform.MIHOYO -> {
                    val uid = mihoyoUid(cookies) ?: return@withContext null
                    PlatformAuth(cookies, uid, null)
                }
                Platform.SKLAND -> null
                Platform.KURO -> null
            }
        }

    /** 登录成功后拿昵称；拿不到不影响登录。 */
    suspend fun displayName(platform: Platform, cookies: Map<String, String>): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                when (platform) {
                    Platform.BILIBILI -> BilibiliClient(http).nav(cookies).uname.takeIf { it.isNotBlank() }
                    Platform.TIEBA -> TiebaClient(http).userName(cookies)
                    Platform.NETEASE -> NeteaseClient(http).account(cookies)?.nickname
                    Platform.MIHOYO -> null
                    Platform.SKLAND -> null
                    Platform.KURO -> null
                    Platform.HEYBOX -> null
                }
            }.getOrNull()
        }

    /**
     * 贴吧没有稳定的用户 id，用 BDUSS 的哈希当账号标识；明文 BDUSS 不能落进账号列表。
     * 网易云的 userId 不在 Cookie 里，扫码成功时已经随 [QrState.Success] 带回。
     */
    fun accountId(platform: Platform, cookies: Map<String, String>): String? = when (platform) {
        Platform.TIEBA -> cookies["BDUSS"]?.takeIf { it.isNotBlank() }?.let { hashAccount(it) }
        Platform.BILIBILI -> cookies["DedeUserID"]?.takeIf { it.isNotBlank() }
        Platform.MIHOYO -> mihoyoUid(cookies)
        else -> null
    }

    /** 米游社网页登录后的账号 id 在 ltuid / account_id 里。 */
    private fun mihoyoUid(cookies: Map<String, String>): String? =
        listOf("ltuid", "ltuid_v2", "account_id", "account_id_v2", "stuid")
            .firstNotNullOfOrNull { key -> cookies[key]?.takeIf { it.isNotBlank() } }

    private fun hashAccount(value: String): String {
        val sha = java.security.MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
        return sha.joinToString("") { "%02x".format(it) }.take(16)
    }
}
