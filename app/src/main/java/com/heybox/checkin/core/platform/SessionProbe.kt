package com.heybox.checkin.core.platform

import com.heybox.checkin.data.FailureKind

/**
 * 一次「登录态是否还有效」的只读探测结果。
 *
 * 和 [PlatformRunResult] 分开：签到结果关心奖励与任务状态，体检只关心三件事——
 * 凭据还能用、凭据明确失效、这一趟根本问不到。把网络错误当成失效，
 * 会让用户被无缘无故要求重登；把失效当成网络错误，又会让账号一直空跑。
 */
sealed interface SessionProbeResult {
    /** 登录态有效。服务端如果顺手轮换了 Cookie，带回完整的新 Cookie。 */
    data class Ok(val refreshedCookies: Map<String, String>? = null) : SessionProbeResult

    /** 服务端明确表示凭据无效。 [detail] 是给界面/诊断看的一句话。 */
    data class Expired(
        val detail: String = "登录已过期",
        val refreshedCookies: Map<String, String>? = null,
    ) : SessionProbeResult

    /** 网络、限流、服务端故障：这一趟无法确认，不能据此改账号状态。 */
    data class Unavailable(
        val kind: FailureKind,
        val detail: String,
        val refreshedCookies: Map<String, String>? = null,
    ) : SessionProbeResult

    /** 该平台暂时没有只读探测入口（本轮目标是没有这种情况）。 */
    data object Unsupported : SessionProbeResult
}
