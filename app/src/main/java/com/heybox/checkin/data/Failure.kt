package com.heybox.checkin.data

import com.heybox.checkin.core.DeviceTokenInvalidException
import com.heybox.checkin.core.HeyboxApiException
import com.heybox.checkin.core.HeyboxHttpException
import com.heybox.checkin.core.RunTimeoutException
import com.heybox.checkin.core.SessionExpiredException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * 失败按「用户接下来能做什么」分类，而不是按异常类型分。
 *
 * 签到失败最怕的是「不知道怎么回事、也不知道要不要管」：网络问题等下一次就好，
 * 登录过期必须自己去重登，人机验证是自动签到永远过不去的一道墙。这三件事在通知和
 * 记录页里必须长得不一样，否则用户只能猜。
 */
enum class FailureKind(val key: String, val label: String) {
    /** 断网、DNS、超时、连接被重置：多半是环境问题，等自动重试。 */
    NETWORK("network", "网络"),

    /** 小黑盒 5xx 或接口返回失败：上游问题，等重试。 */
    SERVER("server", "服务"),

    /** 登录态失效：不重登会一直失败。 */
    SESSION("session", "登录"),

    /** 命中人机验证：自动签到过不去，只能人工处理。 */
    CAPTCHA("captcha", "验证"),

    /** 请求太频繁：继续重试只会更糟。 */
    RATE_LIMIT("rate_limit", "限流"),

    /** 请求发出去了，但没核对到账：状态不明，稍后复查。 */
    VERIFY("verify", "核对"),

    /**
     * 执行被系统挂起后超时了：不是网络问题，是进程在后台被冻结。
     *
     * 单独一类是因为它值得单独提醒用户——这类问题重试常常能成，
     * 但如果一直出现，多半是系统后台管控没放行，光重试不够。
     */
    STALLED("stalled", "卡住"),

    OTHER("other", "其它");

    companion object {
        fun from(key: String?): FailureKind = entries.firstOrNull { it.key == key } ?: OTHER
    }
}

/** [message] 进记录与通知正文；[hint] 是给用户看的下一步。 */
data class Failure(
    val kind: FailureKind,
    val message: String,
    val hint: String,
)

/** 这类失败值不值得自动重试：登录要人重登，验证码要人去过，重试只会空跑。 */
val FailureKind.canAutoRetry: Boolean
    get() = this != FailureKind.SESSION && this != FailureKind.CAPTCHA

/**
 * 没有把当次的具体提示存下来时，按失败分类给一句通用处理建议。
 *
 * 通知里原本有 [Failure.hint] 的现场文案；记录页和账号详情只能拿到
 * `RunRecord.errorKind`，所以需要一份稳定的分类文案，避免两处各写一套。
 */
fun failureGuidance(kind: FailureKind): String = when (kind) {
    FailureKind.NETWORK -> "检查手机网络；盒签会在当晚自动重试，也可以点「立即重试」。"
    FailureKind.SERVER -> "平台服务暂时异常，稍后会自动重试；一直失败可以先停一天。"
    FailureKind.SESSION -> "点「重新登录」重新走一次登录，历史和定时不会丢。"
    FailureKind.CAPTCHA -> "自动签到过不去这一关；打开对应平台官方 App 手动完成一次签到或验证，之后盒签会恢复。"
    FailureKind.RATE_LIMIT -> "别连续手动点；等下一次自动重试。"
    FailureKind.VERIFY -> "请求发出去了但还没核对到账，稍后会自动复查。"
    FailureKind.STALLED -> "手机在后台限制了盒签；到系统设置允许后台运行 / 自启动，并把电池优化设为不限制。"
    FailureKind.OTHER -> "可以点「立即重试」再跑一次；反复失败就到设置 → 运行状态里做一次自检。"
}

/**
 * 把签到过程中的异常翻译成失败分类。
 *
 * 注意顺序：`SSLException` / `SocketTimeoutException` 都是 `IOException`，具体类型必须排在
 * `IOException` 前面；`SessionExpiredException` 也要先于通用分支，否则会被当成普通失败。
 */
fun classifyFailure(error: Throwable): Failure = when (error) {
    is SessionExpiredException, is DeviceTokenInvalidException -> Failure(
        FailureKind.SESSION,
        error.message ?: "登录已过期",
        "打开 App 重新登录，之前的记录不会丢",
    )

    is UnknownHostException -> Failure(FailureKind.NETWORK, "域名解析失败", "检查手机网络，等下次自动重试")
    is SocketTimeoutException -> Failure(FailureKind.NETWORK, "连接超时", "网络太慢或被拦截，等下次自动重试")
    is ConnectException -> Failure(FailureKind.NETWORK, "连不上服务器", "检查手机网络，等下次自动重试")
    is NoRouteToHostException -> Failure(FailureKind.NETWORK, "网络不可达", "检查手机网络，等下次自动重试")

    is HeyboxApiException -> when {
        error.captchaRequired -> Failure(
            FailureKind.CAPTCHA,
            "要求人机验证",
            "自动签到过不去这一关，需要打开小黑盒手动签一次",
        )

        error.rateLimited -> Failure(
            FailureKind.RATE_LIMIT,
            "请求太频繁",
            "别反复手动点，稍后会自动再试一次",
        )

        else -> Failure(FailureKind.SERVER, error.message ?: "接口未成功", "稍后会自动重试")
    }

    is HeyboxHttpException -> when {
        error.status == 401 -> Failure(FailureKind.SESSION, "登录已过期", "打开 App 重新登录")
        error.status == 429 -> Failure(FailureKind.RATE_LIMIT, "请求太频繁", "别反复手动点，稍后会自动再试一次")
        error.status in 500..599 -> Failure(FailureKind.SERVER, "小黑盒服务器 ${error.status}", "上游异常，稍后会自动重试")
        error.status == 403 -> Failure(FailureKind.SERVER, "请求被拒绝", "可能被风控挡了，先停一天再试")
        else -> Failure(FailureKind.SERVER, "HTTP ${error.status}", "稍后会自动重试")
    }

    // 被系统挂起后超时：单独一类，提醒用户去放开后台管控。
    is RunTimeoutException -> Failure(
        FailureKind.STALLED,
        error.message ?: "执行超时",
        "手机在后台限制了这个 App；可在系统设置里允许它后台运行或自启动",
    )
    is IllegalStateException -> {
        val text = error.message ?: ""
        if (text.contains("未确认") || text.contains("未结算") || text.contains("状态")) {
            Failure(FailureKind.VERIFY, text, "请求发出去了但没核对到账，10 分钟后会自动复查")
        } else {
            Failure(FailureKind.OTHER, text.ifEmpty { "执行中断" }, "可以点「立即重试」再跑一次")
        }
    }

    is IOException -> Failure(FailureKind.NETWORK, "网络中断", "检查手机网络，等下次自动重试")

    else -> Failure(
        FailureKind.OTHER,
        error.message ?: error.javaClass.simpleName,
        "可以点「立即重试」再跑一次",
    )
}
