package com.heybox.checkin.core.platform

import com.heybox.checkin.core.BudgetTransport
import com.heybox.checkin.core.LoggingTransport
import com.heybox.checkin.core.RetryingTransport
import com.heybox.checkin.core.RunBudget
import com.heybox.checkin.core.RunTimeoutException
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.platform.bilibili.BilibiliClient
import com.heybox.checkin.core.platform.kuro.KuroClient
import com.heybox.checkin.core.platform.mihoyo.MihoyoClient
import com.heybox.checkin.core.platform.mihoyo.MihoyoDevice
import com.heybox.checkin.core.platform.netease.NeteaseClient
import com.heybox.checkin.core.platform.skland.SklandClient
import com.heybox.checkin.core.platform.skland.SklandDevice
import com.heybox.checkin.core.platform.sonkwo.SonkwoClient
import com.heybox.checkin.core.platform.tieba.TiebaClient
import com.heybox.checkin.core.platform.weibo.WeiboClient
import com.heybox.checkin.data.AppLog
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
    fun runDaily(
        context: Context,
        platform: Platform,
        cookies: Map<String, String>,
        options: PlatformOptions,
        onStage: (String) -> Unit = {},
        transport: Transport = transport(context),
        /** 今天的投币已经被风控拦过了，别再试。 */
        skipCoin: Boolean = false,
        /** 上次投币被要求人机验证：换一套新设备指纹再试。 */
        newBilibiliFingerprint: Boolean = false,
    ): PlatformRunResult {
        val http = PlatformHttp(transport, userAgent = webViewUserAgent(context))
        // 只记 Cookie 的名字，不记值：排查「凭据缺了哪个」够用，也不会把会话写进日志
        AppLog.info(
            context,
            "platform",
            "${platform.label} 凭据键=${cookies.keys.sorted().joinToString(",")} UA=${webViewUserAgent(context)}",
        )
        return try {
            when (platform) {
                Platform.BILIBILI -> {
                    val client = BilibiliClient(http)
                    val target = client.pickVideo(cookies)
                    client.runDaily(
                        rawCookies = cookies,
                        options = options,
                        watchTarget = target,
                        skipCoin = skipCoin,
                        onStage = onStage,
                        forceNewFingerprint = newBilibiliFingerprint,
                    )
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
                Platform.NETEASE -> NeteaseClient(http).runDaily(cookies, onStage)
                Platform.MIHOYO -> MihoyoClient(http, MihoyoDevice.id(context))
                    .runDaily(cookies, options, onStage)
                Platform.SKLAND -> SklandClient(http, SklandDevice.id(context))
                    .runDaily(cookies, options, onStage)
                Platform.KURO -> KuroClient(http).runDaily(cookies, options, onStage)
                Platform.SONKWO -> SonkwoClient(http).runDaily(cookies, options, onStage)
                Platform.WEIBO -> WeiboClient(http).runDaily(cookies, options, onStage)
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
                e is HttpStatusException && e.status >= 500 -> FailureKind.SERVER
                else -> FailureKind.OTHER
            }
            PlatformRunResult.failure(message, kind)
        }
    }

    /** 日志层放在重试内层：每次尝试都能在日志里看到一行。 */
    fun transport(context: Context): Transport =
        RetryingTransport(LoggingTransport(context, tag = "platform"))

    /**
     * 带预算的传输链：日志层在重试内层，预算层在最内层。
     *
     * 预算层放最内层是有意的——每次尝试（包括重试）都要过它，
     * 卡死的请求恢复后第一个被发现。
     */
    fun budgetTransport(context: Context, budget: RunBudget): Transport =
        RetryingTransport(BudgetTransport(budget, LoggingTransport(context, tag = "platform")))

    /**
     * 登录页 WebView 用的默认 UA。
     *
     * 贴吧会核对登录时的浏览器身份，接口请求必须跟网页登录用同一个 UA，
     * 否则明明登录了也返回「未登录」。
     */
    fun webViewUserAgent(context: Context): String? =
        runCatching { android.webkit.WebSettings.getDefaultUserAgent(context) }.getOrNull()
}
