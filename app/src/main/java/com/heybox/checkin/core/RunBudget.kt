package com.heybox.checkin.core

/**
 * 一次执行的墙钟预算。
 *
 * ## 为什么需要它
 *
 * 有些 ROM（vivo / OriginOS、部分国产省电策略）会在应用退到后台后把进程**整体挂起**：
 * 所有线程被塞进 frozen cgroup，`kotlinx.coroutines.delay`、socket 读超时、看门狗定时器
 * 全部停摆。用户一碰 App，进程解冻，积压的定时器一次性放行——于是出现「做小黑盒的时候
 * 卡住了，点进 App 就又继续了」。
 *
 * 这类冻结有三个致命特征：
 * 1. **墙钟照走，但协程不走**。`delay(3000)` 可能实际耗时 800 秒。
 * 2. **冻结期间没有任何回调**。`withTimeout` 靠的是 `delay`，同样会被冻住，不能用。
 * 3. **卡住的位置是随机的**。可能停在任意一次 `delay` 上，不一定是网络请求。
 *
 * ## 判据：空闲超时，不是总时长
 *
 * 总时长不适合当判据：一次正常执行最坏要六分钟左右（签到轮询约 160 秒 +
 * 三个分享各 55 秒），和「被冻结了五分钟」在时间上根本分不开。
 *
 * 能分开的是**空闲**：两次「有进展」之间隔了多久。
 * - 正常执行：任何两次请求之间最多几十秒（B 站的「等待经验结算」最久，约 40 秒）。
 * - 被冻结：几分钟后、几小时后、甚至第二天才动。
 *
 * 所以这里记两个时刻：
 * - [touch]：有进展了（发出一个请求、或收到一个响应）。
 * - [check]：确认没有卡死。空闲超过 [idleLimitMs] 就判定超时。
 *
 * ## 用法
 *
 * ```
 * val budget = RunBudget(idleLimitMs = 3 * 60_000L)
 * transport = BudgetTransport(budget, LoggingTransport(context))
 * // 每个请求前后：
 * budget.check("分享帖子")
 * ```
 */
class RunBudget(
    /**
     * 空闲多久算卡死。
     *
     * 要明显大于正常流程里两次请求之间的最大间隔。B 站「等待经验结算」要轮询到账，
     * 约 40 秒；这里给 3 分钟留足余量，又比冻结常见的几分钟～几小时短得多。
     */
    val idleLimitMs: Long,
    /** 取当前墙钟的接口，单测可注入假时钟。 */
    private val now: () -> Long = { System.currentTimeMillis() },
) {

    /** 上一次有进展的时刻。 */
    private var lastProgressAt: Long = now()

    /** 本次执行一共等了多久（累计空闲）。 */
    private var idleTotalMs: Long = 0L

    /** 记录一次「有进展」。 */
    fun touch() {
        val current = now()
        idleTotalMs += (current - lastProgressAt).coerceAtLeast(0L)
        lastProgressAt = current
    }

    /** 距离上一次有进展过了多久。 */
    fun idleMs(): Long = (now() - lastProgressAt).coerceAtLeast(0L)

    /**
     * 检查点：确认没有卡死。
     *
     * @param step 当前步骤的名字，只出现在日志和异常消息里。
     * @throws RunTimeoutException 空闲超过上限时抛出。
     */
    fun check(step: String) {
        val idle = idleMs()
        if (idle <= idleLimitMs) return
        throw RunTimeoutException(step, idle, idleLimitMs)
    }

    /** 超时时的说明文字，给日志和通知用。 */
    fun expiredMessage(step: String): String =
        "执行超时：卡在「$step」，${idleMs() / 1000} 秒没有任何进展"

    /** 给日志的一行摘要。 */
    fun summary(): String = "空闲 ${idleMs() / 1000} 秒 / 上限 ${idleLimitMs / 1000} 秒"
}

/**
 * 一次执行卡死了。
 *
 * 单独一个类型而不是复用 [IllegalStateException]：调用方要靠它区分
 * 「被系统挂起后卡住了，重试有意义」和「接口逻辑错了，重试也没用」。
 */
class RunTimeoutException(
    val step: String,
    val idleMs: Long,
    val limitMs: Long,
) : Exception("执行超时：卡在「$step」，${idleMs / 1000} 秒没有任何进展")
