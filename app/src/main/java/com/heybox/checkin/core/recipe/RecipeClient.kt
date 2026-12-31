package com.heybox.checkin.core.recipe

import com.heybox.checkin.core.HttpTransport
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.data.FailureKind
import java.net.InetAddress

/**
 * 把配方执行接入平台通道的桥。
 *
 * 阶段 2 会在 `Platforms.runDaily` 的 CUSTOM 分支调用这里；阶段 1 先独立可单测。
 */
internal object RecipeClient {

    fun runDaily(
        recipe: Recipe,
        credentials: Map<String, String>,
        transport: Transport = HttpTransport,
        allowHttpDomains: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis(),
        slot: Long = 0L,
        userAgent: String? = null,
        totalTimeoutMs: Long? = null,
        resolve: (String) -> List<InetAddress> = NetworkGuard::defaultResolve,
    ): PlatformRunResult = RecipeEngine.run(
        recipe = recipe,
        credentials = credentials,
        transport = transport,
        allowHttpDomains = allowHttpDomains,
        nowMs = nowMs,
        slot = slot,
        userAgent = userAgent,
        totalTimeoutMs = totalTimeoutMs,
        resolve = resolve,
    ).toPlatformRunResult()
}

internal fun RecipeResult.toPlatformRunResult(): PlatformRunResult {
    val tasks = steps
        .filter { it.name.isNotBlank() }
        .associate {
            it.name to when {
                it.skipped -> "skipped"
                it.ok -> "finish"
                else -> "failed"
            }
        }
    return if (success) {
        PlatformRunResult(
            success = true,
            summary = summary,
            tasks = tasks,
            rewards = rewards,
            balance = balance,
            refreshedCookies = refreshedCookies,
            refreshedSecrets = refreshedSecrets,
        )
    } else {
        PlatformRunResult(
            success = false,
            summary = summary,
            tasks = tasks,
            error = error ?: summary,
            errorKind = errorKind ?: FailureKind.OTHER,
            sessionExpired = sessionExpired,
            refreshedCookies = refreshedCookies,
            refreshedSecrets = refreshedSecrets,
        )
    }
}
