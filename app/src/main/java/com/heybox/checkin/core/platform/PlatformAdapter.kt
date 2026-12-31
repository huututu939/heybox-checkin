package com.heybox.checkin.core.platform

import com.heybox.checkin.data.FailureKind

/**
 * 新平台的统一结果。字段刻意保持「平台自己说什么」，
 * 界面按平台标签渲染，不去猜小黑盒那套 H 币/电池的含义。
 */
data class PlatformRunResult(
    val success: Boolean,
    /** 一行摘要，通知和历史都用它。 */
    val summary: String,
    /** 任务 id → 状态（waiting / executed / finish），与小黑盒同一套词汇。 */
    val tasks: Map<String, String> = emptyMap(),
    /** 平台自己的收益，key 由平台定义：exp / coin / forums。 */
    val rewards: Map<String, Long> = emptyMap(),
    val error: String? = null,
    val errorKind: FailureKind? = null,
    /** 凭据失效：界面给「重登」而不是「重试」。 */
    val sessionExpired: Boolean = false,
    /**
     * 执行过程中刷新过的凭据，调用方要写回存储。
     *
     * 森空岛的 cred 只活约两小时，靠长期 OAuth token 换新的；写成「结果的一部分」
     * 而不是让客户端自己去碰存储，是因为客户端不该知道账号槽位。
     */
    val refreshedCookies: Map<String, String>? = null,
    /**
     * 自定义配方用：显式 `save_credential` 写回的 secret 新值。
     *
     * 内置平台没有这个机制，固定为 null；调用方把它和 [refreshedCookies] 一起写回加密存储。
     */
    val refreshedSecrets: Map<String, String>? = null,
    /**
     * 任务确认完成、但平台的第二份账本里没有这笔奖励。
     *
     * 和小黑盒的 [com.heybox.checkin.data.RunRecord.signUnpaid] 同一个含义：
     * 「服务端没记账」，通常是账号被平台限制。只有确实存在第二份账本或可信余额快照
     * 的平台才置位——小黑盒 H 币流水、B 站经验流水、天翼云盘总容量快照、
     * 什么值得买积分余额快照。其它平台只能读到签到接口自报的数字，一律保持 false，
     * 不假装能判。
     */
    val signUnpaid: Boolean = false,
    /**
     * 有任务因为断网没做成，其余任务已经完成（所以整次仍算成功）。
     *
     * 只标 **断网** 引起的漏项：风控、接口报错、账号限制都不置位——那些重试也没用，
     * 只会把请求打成高频。调用方据此隔一段时间补跑一次，把漏掉的部分补上
     * （签到是幂等的，已经做成的会返回「已签到」）。单任务的平台用不上：
     * 它们断网就是整次失败，走常规重试。
     */
    val networkIncomplete: Boolean = false,
    /**
     * B 站分享被风控拦了（HTTP 403/412，或响应里 `code = -403`）。
     *
     * 被拦之后不能马上再试：同一个账号反复撞风控只会更严重。调用方把它记下来，
     * 接下来几天自动执行都跳过分享；手动执行仍允许试一次。
     */
    val shareBlocked: Boolean = false,
    /**
     * 平台自己的余额（B 站是 B 币）。
     *
     * 记录页据此画「余额走势」；没有余额的平台留空，画每日收益。
     */
    val balance: Long? = null,
    /**
     * 凭据什么时候到期（毫秒时间戳）。
     *
     * 只有服务端给了 `Max-Age` / `Expires` 的平台才有——网易云是其中之一。
     * 调用方把它记下来，就能在掉登录之前提醒用户，而不是等签到失败才发现。
     */
    val expiresAt: Long? = null,
) {
    companion object {
        fun failure(
            message: String,
            kind: FailureKind = FailureKind.OTHER,
            sessionExpired: Boolean = false,
        ): PlatformRunResult = PlatformRunResult(
            success = false,
            summary = message,
            error = message,
            errorKind = kind,
            sessionExpired = sessionExpired,
        )
    }
}

/**
 * 平台的一次登录结果：凭据 + 展示名。
 *
 * 凭据本身是明文 Cookie Map，只在内存里传，落盘前由 PlatformStore 加密。
 */
data class PlatformAuth(
    val cookies: Map<String, String>,
    val accountId: String,
    val displayName: String? = null,
)

/** 扫码登录的过程状态。 */
sealed interface QrState {
    data object Waiting : QrState
    data object Scanned : QrState
    data class Success(val auth: PlatformAuth) : QrState
    data object Expired : QrState
    data class Failed(val message: String) : QrState

    /**
     * 平台风控拒绝这次扫码（网易云的 8821）。
     *
     * 和 [Failed] 分开：换一张二维码也没用，必须换登录方式，界面不要自动重试。
     */
    data class Blocked(val message: String) : QrState
}
