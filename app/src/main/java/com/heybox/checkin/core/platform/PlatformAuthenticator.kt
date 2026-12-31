package com.heybox.checkin.core.platform

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import com.heybox.checkin.core.platform.bilibili.BilibiliClient
import com.heybox.checkin.core.platform.baidupan.BaiduPanClient
import com.heybox.checkin.core.platform.cloud189.Cloud189Client
import com.heybox.checkin.core.platform.kuro.KuroClient
import com.heybox.checkin.core.platform.kuro.KuroLoginResult
import com.heybox.checkin.core.platform.kuro.KuroSmsResult
import com.heybox.checkin.core.platform.mihoyo.MihoyoClient
import com.heybox.checkin.core.platform.mihoyo.MihoyoDevice
import com.heybox.checkin.core.platform.netease.NeteaseClient
import com.heybox.checkin.core.platform.oppo.OppoClient
import com.heybox.checkin.core.platform.qidian.QidianClient
import com.heybox.checkin.core.platform.quark.QuarkAuth
import com.heybox.checkin.core.platform.skland.SklandClient
import com.heybox.checkin.core.platform.skland.SklandDevice
import com.heybox.checkin.core.platform.smzdm.SmzdmClient
import com.heybox.checkin.core.platform.tieba.TiebaClient
import com.heybox.checkin.core.platform.vivo.VivoClient
import com.heybox.checkin.core.platform.weibo.WeiboClient
import com.heybox.checkin.core.platform.workbuddy.WorkBuddyClient
import com.heybox.checkin.core.platform.zaimanhua.ZaimanhuaClient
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

    /** 米游社扫码补全 stoken 与游戏签到共用设备 id。 */
    private val mihoyoDeviceId by lazy { MihoyoDevice.id(context) }

    /** 生成登录二维码的内容。网络请求放 IO 线程，不能占主线程。 */
    suspend fun qrPayload(platform: Platform): Pair<String, String> = withContext(Dispatchers.IO) {
        when (platform) {
            Platform.BILIBILI -> BilibiliClient(http).generateQr()
            Platform.NETEASE -> NeteaseClient(http).generateQr()
            Platform.SKLAND -> SklandClient(http, sklandDeviceId).generateQr()
            Platform.MIHOYO -> MihoyoClient(http, mihoyoDeviceId).generateQr()
            // 天翼的二维码内容就是一段链接，和上面几家一样由盒签自己画
            Platform.CLOUD189 -> Cloud189Client(http).generateQr()
            // 夸克也是：CAS 换一段链接，盒签本地画码
            Platform.QUARK -> QuarkAuth(http).generateQr()
            else -> error("${platform.label} 不支持扫码登录")
        }
    }

    /** 轮询一次扫码状态。 */
    suspend fun pollQr(platform: Platform, key: String): QrState = withContext(Dispatchers.IO) {
        when (platform) {
            Platform.BILIBILI -> BilibiliClient(http).pollQr(key)
            Platform.NETEASE -> NeteaseClient(http).pollQr(key)
            Platform.SKLAND -> SklandClient(http, sklandDeviceId).pollQr(key)
            Platform.MIHOYO -> MihoyoClient(http, mihoyoDeviceId).pollQr(key)
            Platform.CLOUD189 -> Cloud189Client(http).pollQr(key)
            Platform.QUARK -> QuarkAuth(http).pollQr(key)
            else -> QrState.Failed("${platform.label} 不支持扫码登录")
        }
    }

    /**
     * 米游社：只取社区打卡需要的 stoken。
     *
     * 游戏签到继续用网页登录的 ltoken，这条链路不碰它。
     */
    suspend fun pollQrForStoken(platform: Platform, key: String): QrState =
        withContext(Dispatchers.IO) {
            if (platform != Platform.MIHOYO) {
                QrState.Failed("${platform.label} 不支持社区凭据扫码")
            } else {
                MihoyoClient(http, mihoyoDeviceId).pollQrForStoken(key)
            }
        }

    /** 米游社：用网页登录留下的 login_ticket 换 stoken；换不到返回 null。 */
    suspend fun exchangeMihoyoStoken(cookies: Map<String, String>): Map<String, String>? =
        withContext(Dispatchers.IO) {
            MihoyoClient(http, mihoyoDeviceId).exchangeStokenByLoginTicket(cookies)
        }

    /** 库街区：发短信验证码。 */
    suspend fun sendKuroSms(phone: String): KuroSmsResult = withContext(Dispatchers.IO) {
        KuroClient(http).sendSms(phone)
    }

    /** 库街区：验证码换 token。 */
    suspend fun loginKuro(phone: String, code: String): KuroLoginResult = withContext(Dispatchers.IO) {
        KuroClient(http).login(phone, code)
    }

    /** WorkBuddy：申请一次插件授权，返回轮询用的 state 与 WebView 要打开的 authUrl。 */
    suspend fun startWorkBuddyLogin(
        region: WorkBuddyClient.Region = WorkBuddyClient.Region.CN,
    ): WorkBuddyClient.LoginStart? = withContext(Dispatchers.IO) {
        WorkBuddyClient(http).startLogin(region)
    }

    /** WorkBuddy：轮询授权结果；未授权返回 null，拿到 token 后用账号信息组装凭据。 */
    suspend fun pollWorkBuddyLogin(
        state: String,
        region: WorkBuddyClient.Region = WorkBuddyClient.Region.CN,
    ): PlatformAuth? = withContext(Dispatchers.IO) {
        val client = WorkBuddyClient(http)
        val token = client.pollLogin(state, region) ?: return@withContext null
        client.finishLogin(state, token, region)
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
        Platform.SONKWO -> "https://www.sonkwo.cn/mobile/sign_in"
        // 微博的 login.php 在手机 UA 下会跳到 m.weibo.cn，Cookie 落在 .weibo.cn，
        // 网页接口在 .weibo.com 就看不到登录态；直接走 passport 的 SSO 登录页
        Platform.WEIBO ->
            "https://passport.weibo.com/sso/signin?entry=miniblog&source=miniblog" +
                "&url=https%3A%2F%2Fweibo.com%2F"
        // 什么值得买移动端登录页：账号密码 / 手机快捷登录，sess 落在 .smzdm.com
        Platform.SMZDM -> "https://zhiyou.m.smzdm.com/user/login"
        // 天翼只走扫码（见 Cloud189Client），这里给的地址不会被界面用到
        Platform.CLOUD189 -> "https://cloud.189.cn/"
        Platform.HEYBOX -> "https://www.xiaoheihe.cn/"
        // 夸克只走扫码（见 QuarkAuth），这里给的地址不会被界面用到
        Platform.QUARK -> "https://pan.quark.cn/"
        // vivo 社区：vivo 通行证登录页。带上 redirect_uri，登录完会跳回社区页，
        // 社区自己的会话 Cookie 也会随这一跳落到 bbs.vivo.com.cn 上；
        // 不带 redirect_uri 就会停在「账号中心」，社区凭据永远读不到。
        Platform.VIVO ->
            "https://passport.vivo.com.cn/v3/web/login/authorize?client_id=10" +
                "&response_type=code&redirect_uri=https%3A%2F%2Fbbs.vivo.com.cn%2Fnewbbs%2F"
        // 再漫画：手机版登录页，账号密码 / 手机验证码都在这里完成
        Platform.ZAIMANHUA -> "https://m.zaimanhua.com/pages/user/user-login"
        // 起点没有可用的网页签到入口，登录走专属的「粘贴四项凭据」页；这里只作占位
        Platform.QIDIAN -> "https://passport.qidian.com/"
        // 百度网盘和贴吧共用百度账号：同一个 wappass 登录页，只是登录后跳回网盘
        Platform.BAIDUPAN ->
            "https://wappass.baidu.com/passport/?login&u=https%3A%2F%2Fpan.baidu.com%2F"
        // WorkBuddy 走专属的插件授权页（state 由 startWorkBuddyLogin 现申请），这里只作占位
        Platform.WORKBUDDY -> "https://www.codebuddy.cn/login?platform=workbuddy"
        // OPPO 商城：欢太账号登录页。callback 必须指回积分商城页，登录成功后
        // 商城会借这一跳把会话 Cookie 落到 hd.opposhop.cn / msec.opposhop.cn 上
        Platform.OPPO ->
            "https://id.oppo.com/v3/auth/login?callback=" +
                "https%3A%2F%2Fhd.opposhop.cn%2Fbp%2Fb371ce270f7509f0"
        // 自定义配方不走 WebView 登录，凭据由用户在配方页填写
        Platform.CUSTOM -> ""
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
        Platform.SONKWO -> listOf("https://www.sonkwo.cn/", "https://api.sonkwo.cn/")
        Platform.WEIBO -> listOf("https://weibo.com/", "https://passport.weibo.com/")
        Platform.SMZDM -> listOf(
            "https://zhiyou.m.smzdm.com/",
            "https://zhiyou.smzdm.com/",
            "https://www.smzdm.com/",
            "https://m.smzdm.com/",
        )
        Platform.CLOUD189 -> emptyList()
        Platform.HEYBOX -> emptyList()
        Platform.QUARK -> emptyList()
        Platform.VIVO -> listOf("https://bbs.vivo.com.cn/", "https://passport.vivo.com.cn/")
        Platform.ZAIMANHUA -> listOf(
            "https://m.zaimanhua.com/",
            "https://i.zaimanhua.com/",
            "https://www.zaimanhua.com/",
        )
        // 起点的凭据来自 App 抓包，不经过浏览器 Cookie
        Platform.QIDIAN -> emptyList()
        // 百度网盘和贴吧一样：登录域、主域都可能写 Cookie，凭据必须从 pan.baidu.com 读
        Platform.BAIDUPAN -> listOf(
            "https://pan.baidu.com/",
            "https://wappass.baidu.com/",
            "https://passport.baidu.com/",
        )
        // WorkBuddy 的凭据来自插件授权轮询，不在浏览器 Cookie 里
        Platform.WORKBUDDY -> emptyList()
        // OPPO 商城：登录域写登录票据，商城域 / 会员域写业务会话，三处都要读
        Platform.OPPO -> listOf(
            "https://hd.opposhop.cn/",
            "https://id.oppo.com/",
            "https://msec.opposhop.cn/",
        )
        Platform.CUSTOM -> emptyList()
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
        val others = urls.drop(1).mapNotNull { readCookies(manager, it) }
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
            // 杉果的网页端把 access_token 和 id 写进 Cookie；只有 token 读不到账号
            Platform.SONKWO ->
                if (main["access_token"].isNullOrBlank() || main["id"].isNullOrBlank()) null
                else main["id"]
            // 微博的 SUB 就是登录态；账号 id 由 resolve() 查 uid，查不到再用哈希兜底
            Platform.WEIBO -> main["SUB"]?.takeIf { it.isNotBlank() }
            // 什么值得买的 sess 既是登录态，也是 App 接口里的 token。
            // 它可能被写成 zhiyou.smzdm.com 的主机专属 Cookie，主域 m 站读不到时要在其余域再找一遍。
            Platform.SMZDM -> (sequenceOf(main) + others.asSequence())
                .mapNotNull { it["sess"]?.takeIf(String::isNotBlank) }
                .firstOrNull()
            Platform.CLOUD189 -> null
            Platform.HEYBOX -> null
            // 夸克的凭据是扫码换来的票据，不在浏览器 Cookie 里
            Platform.QUARK -> null
            // vivo 社区的登录态是 HttpOnly 的 refresh_token（可见的 sessionId/cookieId
            // 单独拿来调接口仍是「未登录」）；BBS-CSRF-TOKEN 登录后才有，作为兜底识别。
            Platform.VIVO -> main["refresh_token"]?.takeIf { it.isNotBlank() }
                ?: main["BBS-CSRF-TOKEN"]?.takeIf { it.isNotBlank() }
            // 再漫画的登录态放在 lginfo / addinfo / token 里，几个域都可能落 Cookie；
            // 手机版登录页会直接写一个 host 为 .zaimanhua.com 的 token Cookie。
            Platform.ZAIMANHUA -> (sequenceOf(main) + others.asSequence())
                .mapNotNull {
                    it["lginfo"]?.takeIf(String::isNotBlank)
                        ?: it["addinfo"]?.takeIf(String::isNotBlank)
                        ?: it["token"]?.takeIf(String::isNotBlank)
                }
                .firstOrNull()
            // 起点的凭据不在浏览器 Cookie 里，见专属登录页
            Platform.QIDIAN -> null
            // 百度网盘的登录态和贴吧同源，都是 BDUSS；登录跳转期间可能只落在登录域，几个域都找一遍
            Platform.BAIDUPAN -> (sequenceOf(main) + others.asSequence())
                .mapNotNull { it["BDUSS"]?.takeIf(String::isNotBlank) }
                .firstOrNull()
            // OPPO 商城的会话 Cookie 名没公开核实过，不能拿某一把当账号 id：
            // 用主域 Cookie 集合的指纹判断「登录页是否已经变化」，真正的账号由 resolve() 查。
            // 只认 hd.opposhop.cn 上的 Cookie——id.oppo.com 未登录时也会下发匿名 Cookie，
            // 拿它当登录态会在登录页刚打开就误弹「还没读到账号」。
            Platform.OPPO -> if (main.isEmpty()) {
                null
            } else {
                main.entries.sortedBy { it.key }
                    .joinToString(";") { "${it.key}=${it.value}" }
                    .let { hashAccount(it) }
            }
            // WorkBuddy 的凭据来自插件授权轮询，不在浏览器 Cookie 里
            Platform.WORKBUDDY -> null
            Platform.CUSTOM -> null
        } ?: return null

        val cookies = linkedMapOf<String, String>()
        for ((name, value) in main) cookies[name] = value
        for (other in others) {
            for ((name, value) in other) {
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
        // Skland / Kuro 的登录凭据在 localStorage，单清 Cookie 会让旧账号“自动登录”回来
        WebStorage.getInstance().deleteAllData()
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
                Platform.CUSTOM -> null
                Platform.MIHOYO -> {
                    val uid = mihoyoUid(cookies) ?: return@withContext null
                    PlatformAuth(cookies, uid, null)
                }
                Platform.SKLAND -> null
                Platform.KURO -> null
                Platform.SONKWO -> {
                    val id = cookies["id"]?.takeIf { it.isNotBlank() }
                        ?: return@withContext null
                    if (cookies["access_token"].isNullOrBlank()) return@withContext null
                    PlatformAuth(
                        cookies = cookies.filterValues { value -> value.isNotBlank() },
                        accountId = id,
                        displayName = sonkwoName(cookies),
                    )
                }
                Platform.WEIBO -> {
                    // uid 在首页 CONFIG 里；实在拿不到就交给 accountId 用 SUB 哈希兜底
                    val profile = WeiboClient(http).profile(cookies)
                    // 只记结果和键名，不记凭据值；排查「登上了但读不到账号」时够用
                    com.heybox.checkin.data.AppLog.info(
                        context,
                        "weibo",
                        "登录解析 keys=${cookies.keys.sorted().joinToString(",")} " +
                            "结果=${if (profile != null) "成功" else "失败"}",
                    )
                    if (profile == null) return@withContext null
                    PlatformAuth(
                        cookies = cookies.filterValues { value -> value.isNotBlank() },
                        accountId = profile.uid,
                        displayName = profile.name,
                    )
                }
                Platform.SMZDM -> SmzdmClient(http).profile(cookies)?.let {
                    PlatformAuth(
                        cookies = it.cookies,
                        accountId = it.userId,
                        displayName = it.name,
                    )
                }
                // 天翼的账号信息在扫码成功时已经随会话带全，不需要再查
                Platform.CLOUD189 -> null
                // 夸克同理：uid 与昵称在扫码成功时就带回来了
                Platform.QUARK -> null
                // vivo 社区的 uid / 昵称不在 Cookie 里，要用 auth/auth 查一次
                Platform.VIVO -> VivoClient(http).profile(cookies)?.let {
                    PlatformAuth(
                        cookies = it.cookies,
                        accountId = it.uid,
                        displayName = it.name,
                    )
                }
                // 再漫画的 uid / 昵称在 lginfo/addinfo 里；再用 userInfo 接口校验一次 token
                Platform.ZAIMANHUA -> ZaimanhuaClient(http).profile(cookies)?.let {
                    PlatformAuth(
                        cookies = cookies.filterValues { value -> value.isNotBlank() },
                        accountId = it.uid,
                        displayName = it.name,
                    )
                }
                // 起点：QDInfo/SDKSign 解密校验通过后再用主页面确认账号
                Platform.QIDIAN -> QidianClient(http).profile(cookies)?.let {
                    PlatformAuth(
                        cookies = cookies.filterValues { value -> value.isNotBlank() },
                        accountId = it.uid,
                        displayName = it.name,
                    )
                }
                // 百度网盘：BDUSS 就是登录态，账号 id 用哈希；昵称顺带查一次
                Platform.BAIDUPAN -> {
                    val hash = cookies["BDUSS"]?.takeIf { it.isNotBlank() }
                        ?.let { hashAccount(it) }
                        ?: return@withContext null
                    val name = runCatching { BaiduPanClient(http).profile(cookies) }.getOrNull()?.name
                    PlatformAuth(cookies, hash, name)
                }
                // WorkBuddy：凭据是插件授权换来的令牌，uid 与昵称在本地 map / JWT 里
                Platform.WORKBUDDY -> WorkBuddyClient(http).profile(cookies)?.let {
                    PlatformAuth(
                        cookies = cookies.filterValues { value -> value.isNotBlank() },
                        accountId = WorkBuddyClient.accountIdOf(cookies) ?: it.uid,
                        displayName = it.name,
                    )
                }
                // OPPO 商城：isLogin 通过后再查 member/check 拿会员名与账号 id
                Platform.OPPO -> OppoClient(http).profile(cookies)?.let {
                    PlatformAuth(
                        cookies = cookies.filterValues { value -> value.isNotBlank() },
                        accountId = it.uid,
                        displayName = it.name,
                    )
                }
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
                    Platform.SONKWO -> sonkwoName(cookies)
                    Platform.WEIBO -> WeiboClient(http).profile(cookies)?.name
                    Platform.SMZDM -> SmzdmClient(http).profile(cookies)?.name
                    // 天翼的账号名只在换会话的响应里出现，登录时已经写进展示名
                    Platform.CLOUD189 -> null
                    Platform.HEYBOX -> null
                    Platform.QUARK -> cookies[QuarkAuth.KEY_NICKNAME]?.takeIf { it.isNotBlank() }
                    Platform.VIVO -> VivoClient(http).profile(cookies)?.name
                    Platform.ZAIMANHUA -> ZaimanhuaClient(http).profile(cookies)?.name
                    Platform.QIDIAN -> QidianClient(http).profile(cookies)?.name
                    Platform.BAIDUPAN -> BaiduPanClient(http).profile(cookies)?.name
                    Platform.WORKBUDDY -> WorkBuddyClient(http).profile(cookies)?.name
                    Platform.OPPO -> OppoClient(http).profile(cookies)?.name
                    Platform.CUSTOM -> null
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
        Platform.SONKWO -> cookies["id"]?.takeIf { it.isNotBlank() }
        // 微博 uid 不挂在 Cookie 上：用 SUB 哈希保证不把登录令牌当账号 id
        Platform.WEIBO -> cookies["SUB"]?.takeIf { it.isNotBlank() }?.let { hashAccount(it) }
        Platform.SMZDM -> cookies["smzdm_id"]?.takeIf {
            it.isNotBlank() && it != "0" && !it.equals("null", ignoreCase = true)
        }
        // 夸克的 uid 就是网盘账号 id，不是敏感凭据，可以直接当账号标识
        Platform.QUARK -> cookies[QuarkAuth.KEY_UID]?.takeIf { it.isNotBlank() }
        Platform.ZAIMANHUA -> ZaimanhuaClient(http).loginInfo(cookies)?.uid
        // 百度网盘和贴吧共用百度账号：不能拿 BDUSS 明文当 id，存哈希
        Platform.BAIDUPAN -> cookies["BDUSS"]?.takeIf { it.isNotBlank() }?.let { hashAccount(it) }
        Platform.WORKBUDDY -> WorkBuddyClient.accountIdOf(cookies)
        else -> null
    }

    /** 杉果的昵称是 js-cookie 写进去的，值是 URL 编码过的。 */
    private fun sonkwoName(cookies: Map<String, String>): String? {
        val raw = cookies["nickname"]?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }
            .getOrDefault(raw)
            .takeIf { it.isNotBlank() }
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
