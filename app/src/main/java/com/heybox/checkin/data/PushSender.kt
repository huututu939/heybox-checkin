package com.heybox.checkin.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * 群机器人发送的公共入口。
 *
 * 签到结果、月报和推送测试都走这里：每家各自超时、各自失败互不影响，
 * 渠道回执也统一记在 [SessionStore] 里。调用方负责在 IO 线程执行。
 */
internal object PushSender {

    /** @return 成功发出的渠道数量。 */
    suspend fun sendEnabled(context: Context, message: PushMessage): Int = coroutineScope {
        val store = SessionStore(context)
        PushWebhooks.all.mapNotNull { channel ->
            if (!store.pushEnabled(channel.kind)) return@mapNotNull null
            val url = store.pushUrl(channel.kind)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val secret = store.pushSecret(channel.kind).orEmpty()
            async {
                try {
                    PushWebhooks.send(channel, url, secret, message).getOrThrow()
                    store.markPushSuccess(channel.kind)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    store.markPushFailure(
                        channel.kind,
                        e.message?.takeIf { it.isNotBlank() } ?: "发送失败",
                    )
                    false
                }
            }
        }.awaitAll().count { it }
    }
}
