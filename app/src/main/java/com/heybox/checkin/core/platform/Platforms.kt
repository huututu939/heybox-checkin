package com.heybox.checkin.core.platform

import com.heybox.checkin.core.BudgetTransport
import com.heybox.checkin.core.LoggingTransport
import com.heybox.checkin.core.RetryingTransport
import com.heybox.checkin.core.RunBudget
import com.heybox.checkin.core.RunTimeoutException
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.platform.bilibili.BilibiliClient
import com.heybox.checkin.core.platform.bilibili.BilibiliDeviceInfo
import com.heybox.checkin.core.platform.baidupan.BaiduPanClient
import com.heybox.checkin.core.platform.cloud189.Cloud189Client
import com.heybox.checkin.core.platform.kuro.KuroClient
import com.heybox.checkin.core.platform.mihoyo.MihoyoClient
import com.heybox.checkin.core.platform.mihoyo.MihoyoDevice
import com.heybox.checkin.core.platform.netease.NeteaseClient
import com.heybox.checkin.core.platform.oppo.OppoClient
import com.heybox.checkin.core.platform.qidian.QidianClient
import com.heybox.checkin.core.platform.quark.QuarkClient
import com.heybox.checkin.core.platform.skland.SklandClient
import com.heybox.checkin.core.platform.skland.SklandDevice
import com.heybox.checkin.core.platform.smzdm.SmzdmClient
import com.heybox.checkin.core.platform.sonkwo.SonkwoClient
import com.heybox.checkin.core.platform.tieba.TiebaClient
import com.heybox.checkin.core.platform.vivo.VivoClient
import com.heybox.checkin.core.platform.weibo.WeiboClient
import com.heybox.checkin.core.platform.workbuddy.WorkBuddyClient
import com.heybox.checkin.core.platform.zaimanhua.ZaimanhuaClient
import com.heybox.checkin.core.recipe.RecipeClient
import com.heybox.checkin.core.script.ScriptRunner
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.CustomKind
import com.heybox.checkin.data.CustomStore
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.PlatformOptions
import android.content.Context
import com.heybox.checkin.core.HttpStatusException
import java.io.IOException

/**
 * 平台注册表：按平台 id 给出登录方式、跑日常的入口与界面文案。
 *
 * 以后加平台只在这里加一行 + 写一个客户端，界面不用动。
 */
internal object Platforms {

    /** 跑一次日常。凭据由调用方从 PlatformStore 取出。 */
    suspend fun runDaily(
        context: Context,
        platform: Platform,
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit = {},
        transport: Transport = transport(context),
        /** B 站分享被风控拦过：自动执行先跳过，不再打分享接口。 */
        skipShare: Boolean = false,
        /** 自定义配方需要知道是哪个槽位（其它平台不需要）。 */
        ref: AccountRef? = null,
    ): PlatformRunResult {
        val http = PlatformHttp(transport, userAgent = webViewUserAgent(context))
        // 只记 Cookie 的名字，不记值：排查「凭据缺了哪个」够用，也不会把会话写进日志。
        // buvid_fp 等于 buvid3 是「设备档案没建过」的线索；值本身不能进日志，只记这个布尔。
        val fingerprintFallback = cookies["buvid3"]?.takeIf { it.isNotBlank() }?.let {
            it == cookies["buvid_fp"]
        } ?: false
        AppLog.info(
            context,
            "platform",
            "${platform.label} 凭据键=${cookies.keys.sorted().joinToString(",")} " +
                "UA=${webViewUserAgent(context)} 指纹回退=$fingerprintFallback",
        )
        return try {
            when (platform) {
                Platform.BILIBILI -> {
                    val client = BilibiliClient(http, BilibiliDeviceInfo.from(context))
                    // 只做漫画/大会员时不用打推荐接口
                    val target = if (options.watch || options.share) client.pickVideo(cookies) else null
                    client.runDaily(cookies, options, target, onStage, skipShare)
                }
                Platform.TIEBA -> {
                    TiebaClient(http).runDaily(cookies, options, onStage) { ms ->
                        // 签到要慢一点，别把贴吧接口打出高频
                        try {
                            Thread.sleep(ms)
                        } catch (e: InterruptedException) {
                            Thread.currentThread().interrupt()
                        }
                    }
                }
                Platform.NETEASE -> NeteaseClient(http).runDaily(cookies, options, onStage)
                Platform.MIHOYO -> MihoyoClient(http, MihoyoDevice.id(context))
                    .runDaily(cookies, options, onStage)
                Platform.SKLAND -> SklandClient(http, SklandDevice.id(context))
                    .runDaily(cookies, options, onStage)
                Platform.KURO -> KuroClient(http).runDaily(cookies, options, onStage)
                Platform.SONKWO -> SonkwoClient(http).runDaily(cookies, options, onStage)
                Platform.WEIBO -> WeiboClient(http).runDaily(cookies, options, onStage)
                Platform.CLOUD189 -> Cloud189Client(http).runDaily(cookies, options, onStage)
                Platform.SMZDM -> SmzdmClient(http).runDaily(cookies, options, onStage)
                Platform.QUARK -> QuarkClient(http).runDaily(cookies, options, onStage)
                Platform.BAIDUPAN -> BaiduPanClient(http).runDaily(cookies, options, onStage)
                Platform.VIVO -> VivoClient(http).runDaily(cookies, options, onStage)
                Platform.ZAIMANHUA -> ZaimanhuaClient(http).runDaily(cookies, options, onStage)
                Platform.QIDIAN -> QidianClient(http).runDaily(cookies, options, onStage)
                Platform.WORKBUDDY -> WorkBuddyClient(http).runDaily(cookies, options, onStage)
                Platform.OPPO -> OppoClient(http).runDaily(cookies, options, onStage)
                Platform.CUSTOM -> {
                    val currentRef = ref
                    if (currentRef == null) {
                        PlatformRunResult.failure("缺少账号引用", FailureKind.OTHER)
                    } else {
                        val customStore = CustomStore(context)
                        val account = customStore.account(currentRef)
                        if (account == null) {
                            PlatformRunResult.failure("自定义配方不存在或校验失败", FailureKind.OTHER)
                        } else if (account.kind == CustomKind.SCRIPT) {
                            val script = customStore.scriptFor(account)
                            if (script == null) {
                                PlatformRunResult.failure("脚本不存在或校验失败", FailureKind.OTHER)
                            } else {
                                onStage("脚本执行")
                                ScriptRunner.runDaily(
                                    context = context,
                                    script = script,
                                    credentials = cookies,
                                    transport = transport,
                                    onStage = onStage,
                                )
                            }
                        } else {
                            val recipe = customStore.recipeFor(currentRef)
                            if (recipe == null) {
                                PlatformRunResult.failure("自定义配方不存在或校验失败", FailureKind.OTHER)
                            } else {
                                RecipeClient.runDaily(
                                    recipe = recipe,
                                    credentials = cookies,
                                    transport = transport,
                                    allowHttpDomains = customStore.allowHttpDomains(),
                                    slot = currentRef.slot.toLong(),
                                    userAgent = http.defaultUserAgent,
                                )
                            }
                        }
                    }
                }
                Platform.HEYBOX -> PlatformRunResult.failure(
                    "小黑盒不走平台通道",
                    FailureKind.OTHER,
                )
            }
        } catch (e: RunTimeoutException) {
            // 执行超时不在这里兜底：上层要回头查一次真实状态再决定记成功还是失败，
            // 吞成普通失败会让「其实已经签到了」变成一条假失败记录。
            throw e
        } catch (e: Exception) {
            // 平台偶尔会回一整页 HTML（风控/403），记录里只要一句人话
            val message = e.message
                ?.lineSequence()
                ?.firstOrNull()
                ?.take(60)
                ?.takeIf { it.isNotBlank() }
                ?: "执行失败"
            // 分类要准确：网络/服务端错误才配得上「当晚补签」的预算，
            // 全部塞进 OTHER 会让平台账号永远不触发补签。
            val kind = when {
                e is IOException -> FailureKind.NETWORK
                e is HttpStatusException -> when {
                    e.status == 401 || e.status == 403 -> FailureKind.SESSION
                    e.status == 429 -> FailureKind.RATE_LIMIT
                    e.status >= 500 -> FailureKind.SERVER
                    else -> FailureKind.OTHER
                }
                else -> FailureKind.OTHER
            }
            PlatformRunResult.failure(
                message,
                kind,
                sessionExpired = kind == FailureKind.SESSION,
            )
        }
    }

    /** 日志层放在重试内层：每次尝试都能在日志里看到一行。 */
    fun transport(context: Context): Transport =
        RetryingTransport(LoggingTransport(context, tag = "platform"))

    /**
     * 体检用的传输链：只试一次。
     *
     * 重试是给「签到这种有副作用的请求」兜底的；体检只是问一句「还在不在」，
     * 反复问三次只会把体检拖慢，还容易撞出限流。
     */
    fun probeTransport(context: Context): Transport =
        LoggingTransport(context, tag = "probe")

    /**
     * 带预算的传输链：日志层在重试内层，预算层在最内层。
     *
     * 预算层放最内层是有意的——每次尝试（包括重试）都要过它，
     * 卡死的请求恢复后第一个被发现。
     */
    fun budgetTransport(context: Context, budget: RunBudget): Transport =
        RetryingTransport(BudgetTransport(budget, LoggingTransport(context, tag = "platform")))

    /**
     * 只读登录态探测：新平台通用入口。
     *
     * 只查「这个凭据还能不能用」，不签到、不写任何业务状态。
     * 失败分三类：凭据明确失效、暂时问不到（网络/限流/服务端故障）、其它。
     * 中间那类不能当成失效——否则一次断网就会让用户被要求重登。
     */
    fun probeSession(
        context: Context,
        platform: Platform,
        cookies: Map<String, String>,
        transport: Transport = probeTransport(context),
    ): SessionProbeResult {
        val http = PlatformHttp(transport, userAgent = webViewUserAgent(context))
        return probeSessionWith(
            http = http,
            platform = platform,
            cookies = cookies,
            mihoyoDeviceId = MihoyoDevice.id(context),
            sklandDeviceId = SklandDevice.id(context),
        )
    }

    /**
     * 不依赖 Context 的探测入口：给单测用，也方便在别处复用同一套分发。
     *
     * 平台设备 id 由调用方给；单测里随便填一个就行。
     */
    internal fun probeSessionWith(
        http: PlatformHttp,
        platform: Platform,
        cookies: Map<String, String>,
        mihoyoDeviceId: String = "probe-device",
        sklandDeviceId: String = "probe-device",
    ): SessionProbeResult {
        return try {
            when (platform) {
                Platform.BILIBILI -> BilibiliClient(http).probeSession(cookies)
                Platform.TIEBA -> TiebaClient(http).probeSession(cookies)
                Platform.NETEASE -> NeteaseClient(http).probeSession(cookies)
                Platform.MIHOYO -> MihoyoClient(http, mihoyoDeviceId).probeSession(cookies)
                Platform.SKLAND -> SklandClient(http, sklandDeviceId).probeSession(cookies)
                Platform.KURO -> KuroClient(http).probeSession(cookies)
                Platform.SONKWO -> SonkwoClient(http).probeSession(cookies)
                Platform.WEIBO -> WeiboClient(http).probeSession(cookies)
                Platform.CLOUD189 -> Cloud189Client(http).probeSession(cookies)
                Platform.SMZDM -> SmzdmClient(http).probeSession(cookies)
                Platform.QUARK -> QuarkClient(http).probeSession(cookies)
                Platform.BAIDUPAN -> BaiduPanClient(http).probeSession(cookies)
                Platform.VIVO -> VivoClient(http).probeSession(cookies)
                Platform.ZAIMANHUA -> ZaimanhuaClient(http).probeSession(cookies)
                Platform.QIDIAN -> QidianClient(http).probeSession(cookies)
                Platform.WORKBUDDY -> WorkBuddyClient(http).probeSession(cookies)
                Platform.OPPO -> OppoClient(http).probeSession(cookies)
                // 小黑盒不走平台通道，凭据在 SessionStore 里，由 SessionHealth 单独探测
                Platform.CUSTOM -> SessionProbeResult.Unsupported
                Platform.HEYBOX -> SessionProbeResult.Unsupported
            }
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: Exception) {
            when {
                e is HttpStatusException -> when {
                    e.status == 401 || e.status == 403 -> SessionProbeResult.Expired("登录已过期")
                    e.status == 429 -> SessionProbeResult.Unavailable(FailureKind.RATE_LIMIT, "请求太频繁")
                    e.status >= 500 -> SessionProbeResult.Unavailable(FailureKind.SERVER, "服务异常")
                    else -> SessionProbeResult.Unavailable(FailureKind.OTHER, "HTTP ${e.status}")
                }
                e is IOException -> SessionProbeResult.Unavailable(
                    FailureKind.NETWORK,
                    e.message ?: "网络不通",
                )
                else -> SessionProbeResult.Unavailable(
                    FailureKind.OTHER,
                    e.message?.takeIf(String::isNotBlank) ?: "探测失败",
                )
            }
        }
    }

    /**
     * 小黑盒的登录态探测：读一次任务与签到状态，不做任何写入。
     *
     * 走 [TaskRunner.inspect]：它已经包含「返回的用户是不是这个号」的校验，
     * 比单看一个接口更能说明凭据还有效。
     */
    suspend fun probeHeybox(
        context: Context,
        slot: Int,
        transport: Transport = probeTransport(context),
    ): SessionProbeResult {
        val config = com.heybox.checkin.data.SessionStore(context, slot).load()
            ?: return SessionProbeResult.Expired("小黑盒没有登录")
        return try {
            val store = com.heybox.checkin.data.SessionStore(context, slot)
            val client = com.heybox.checkin.core.HeyboxClient(config, transport)
            // 必须传入该账号实际开启的分享任务：默认值为全部三个，
            // 用户关了某个分享后服务端可能不再下发该任务，默认值会把有效账号误判成「无法确认」
            com.heybox.checkin.core.TaskRunner(
                client = client,
                account = config.session.heyboxId,
                enabledShares = store.enabledShares(),
            ).inspect()
            SessionProbeResult.Ok()
        } catch (e: com.heybox.checkin.core.SessionExpiredException) {
            SessionProbeResult.Expired(e.message ?: "小黑盒登录已过期")
        } catch (e: com.heybox.checkin.core.DeviceTokenInvalidException) {
            SessionProbeResult.Expired(e.message ?: "设备令牌无效")
        } catch (e: Exception) {
            when {
                e is HttpStatusException -> when {
                    e.status == 401 || e.status == 403 -> SessionProbeResult.Expired("登录已过期")
                    e.status == 429 -> SessionProbeResult.Unavailable(FailureKind.RATE_LIMIT, "请求太频繁")
                    e.status >= 500 -> SessionProbeResult.Unavailable(FailureKind.SERVER, "服务异常")
                    else -> SessionProbeResult.Unavailable(FailureKind.OTHER, "HTTP ${e.status}")
                }
                e is IOException -> SessionProbeResult.Unavailable(
                    FailureKind.NETWORK,
                    e.message ?: "网络不通",
                )
                else -> SessionProbeResult.Unavailable(
                    FailureKind.OTHER,
                    e.message?.takeIf(String::isNotBlank) ?: "探测失败",
                )
            }
        }
    }

    /**
     * 登录页 WebView 用的默认 UA。
     *
     * 贴吧会核对登录时的浏览器身份，接口请求必须跟网页登录用同一个 UA，
     * 否则明明登录了也返回「未登录」。
     */
    fun webViewUserAgent(context: Context): String? =
        runCatching { android.webkit.WebSettings.getDefaultUserAgent(context) }.getOrNull()
}
