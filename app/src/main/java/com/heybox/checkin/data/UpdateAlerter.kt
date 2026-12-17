package com.heybox.checkin.data

import android.content.Context
import com.heybox.checkin.BuildConfig
import com.heybox.checkin.work.Notifications

/**
 * 后台检查新版本，发现就发一条通知。
 *
 * 首页打开时的检查只在用户主动开 App 时才跑——不开 App 的人永远看不到更新。
 * 签到执行和看门狗是天然的定期唤醒点，顺手在这里查一次，把消息送到通知栏。
 *
 * 节流沿用首页那套（`UpdateCheck.shouldAutoCheck`）：成功六小时、失败一小时；
 * 同一个版本只提醒一次，用户「跳过这个版本」之后也不再提醒。
 */
internal object UpdateAlerter {

    /** 有新版本并且真的发出了通知时返回 true。 */
    suspend fun checkAndNotify(context: Context): Boolean = runCatching {
        val store = SessionStore(context)
        if (!UpdateCheck.shouldAutoCheck(
                lastCheckedAt = store.updateCheckedAt(),
                lastOk = store.updateCheckOk(),
                checkedVersion = store.updateCheckedVersion(),
                currentVersion = BuildConfig.VERSION_CODE,
            )
        ) {
            return false
        }
        val result = UpdateCheck.latest()
        store.markUpdateChecked(BuildConfig.VERSION_CODE, ok = result.isSuccess)
        val info = result.getOrNull() ?: return false
        if (info.tag == store.skippedVersion()) return false
        if (!UpdateCheck.isNewer(info.tag, BuildConfig.VERSION_NAME)) return false
        // 已经提醒过这个版本，或者用户已经回 App 看到过弹窗：不再响
        if (store.notifiedUpdate() == info.tag) return false
        if (store.pendingUpdate()?.let { decodeUpdateInfo(it)?.tag } == info.tag) return false
        store.markNotifiedUpdate(info.tag)
        // 同时存一份：用户点通知进来时，首页据此把更新弹窗摆出来
        store.setPendingUpdate(info.encode())
        Notifications.updateAvailable(context, info.tag)
        true
    }.getOrDefault(false)
}