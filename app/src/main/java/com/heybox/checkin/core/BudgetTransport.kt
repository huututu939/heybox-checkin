package com.heybox.checkin.core

/**
 * 套在真实 Transport 外面的预算层：每个请求前后都对一次账。
 *
 * 放在这里是因为它是**所有请求的必经之路**，而且在重试层的内层——
 * 每次尝试（包括重试）都会经过它。相比在业务代码里插检查点，这里不会漏。
 *
 * 它能抓到的是这种情况：进程被系统挂起，`delay` 停摆、`socket` 读超时也不走了，
 * 请求悬在那里。等进程恢复、请求终于返回（或超时抛异常），
 * 这里会立刻发现「距离上一次有进展已经过了很久」，抛出 [RunTimeoutException]。
 *
 * @param budget 预算对象。
 * @param delegate 真正的传输层。
 */
internal class BudgetTransport(
    private val budget: RunBudget,
    private val delegate: Transport,
) : Transport {

    override fun execute(request: PreparedRequest): String = executeWithHeaders(request).body

    override fun executeWithHeaders(request: PreparedRequest): TransportResponse {
        // 请求发出前对账：如果上一次请求之后卡了很久，这次根本不该发出去。
        budget.check("发起请求前")
        budget.touch()
        try {
            val response = delegate.executeWithHeaders(request)
            // 请求期间被系统冻结的话，这里才能发现「距上次进展已过了很久」；
            // 只 touch 会把冻结时长一笔勾销，空闲预算就白设了。
            budget.check("请求返回后")
            budget.touch()
            return response
        } catch (e: RunTimeoutException) {
            throw e
        } catch (e: Exception) {
            // 抛异常也算一次尝试结束：先检查是否冻结超时，再重置空闲计时。
            budget.check("请求异常后")
            budget.touch()
            throw e
        }
    }
}
