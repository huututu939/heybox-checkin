package com.heybox.checkin.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.AppLog

class CheckInReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // 汇总推送的兜底时刻：把攒着的结果发出去（由精确闹钟触发，允许拉起前台服务）
        if (intent.action == Scheduler.ACTION_DIGEST) {
            CheckInService.startDigest(context)
            return
        }

        // 当晚未执行审计：到点核对今天到底有没有任何记录
        if (intent.action == Scheduler.ACTION_NIGHT_AUDIT) {
            val day = intent.getIntExtra(Scheduler.EXTRA_NIGHT_AUDIT_DAY, 0)
            CheckInService.startNightAudit(context, day)
            return
        }

        // 旧版排下的闹钟没有账号 extra：缺省落到小黑盒槽位 0（升级前唯一的账号），
        // 不能落到「当前账号」——用户升级后可能已经切到第二个号
        val ref = AccountRef.parse(intent.getStringExtra(Scheduler.EXTRA_ACCOUNT))
            ?: AccountRef.heybox(intent.getIntExtra(Scheduler.EXTRA_SLOT, 0))

        // 截止检查：窗口结束还没跑就补一次（由精确闹钟触发，允许拉起前台服务）
        if (intent.action == Scheduler.ACTION_DEADLINE) {
            // 暂停的账号不补签；恢复时由界面重新排程。
            if (AccountRegistry.paused(context, ref)) return
            if (!Watchdog.catchUp(context, ref)) {
                // 只是因为有常规重试还排着才没补：在重试之后再检查一次，
                // 否则一次性截止闹钟就白等了，当晚补签会错过。
                Watchdog.rearmAfterPendingRetry(context, ref)
            }
            return
        }

        AppLog.info(context, "trigger", "闹钟触发 账号=${ref.id} 类型=${intent.action ?: "普通"}")
        if (!com.heybox.checkin.data.SessionStore(context).scheduledEnabled()) return
        // 单账号暂停：闹钟到点也不跑，也不重排（恢复时由界面重新排一次）。
        if (AccountRegistry.paused(context, ref)) {
            AppLog.info(context, "trigger", "账号=${ref.id} 已暂停，跳过")
            return
        }
        // 凭据被清掉（退出登录 / 重登中）时不要空跑一次再报失败；等重新登录后首页重排。
        if (!AccountRegistry.hasCredentials(context, ref)) {
            AppLog.warn(context, "trigger", "账号=${ref.id} 没有凭据，跳过")
            return
        }
        // 登录已过期：再跑也是每天一条过期通知 + 一次无效请求。重排到明天维持周期，
        // 用户重新登录后首页会立刻按新时刻排。
        if (AccountRegistry.expired(context, ref)) {
            AppLog.warn(context, "trigger", "账号=${ref.id} 登录已过期，重排到明天")
            Scheduler.scheduleNext(context, ref, skipToday = true)
            return
        }

        try {
            // 长流程（几十秒到两分钟）必须靠前台服务承载；在接收器里硬跑会被系统按 ANR 掐断。
            CheckInService.start(context, ref)
        } catch (e: Exception) {
            // Android 12+ 少数机型拒绝后台起前台服务：给明确提示并按预算稍后重试，不在接收器里执行任务。
            val label = AccountRegistry.all(context).firstOrNull { it.ref == ref }?.label
            Notifications.result(
                context,
                ref = ref,
                accountLabel = label,
                success = false,
                text = "系统拒绝后台启动，稍后会再试一次；反复出现请打开 App 手动执行",
            )
            AccountRegistry.setLastResult(context, ref, "系统拒绝后台启动：${e.javaClass.simpleName}")
            val retryScheduled = if (ref.platform == com.heybox.checkin.data.Platform.HEYBOX) {
                val store = com.heybox.checkin.data.SessionStore(context, ref.slot)
                if (store.takeRetry()) {
                    val at = System.currentTimeMillis() + 10 * 60_000L
                    val ok = Scheduler.schedule(context, at, ref)
                    store.setNextTrigger(if (ok) at else 0L)
                    store.setNextKind(
                        if (ok) com.heybox.checkin.data.NextKind.RETRY
                        else com.heybox.checkin.data.NextKind.NONE,
                    )
                    ok
                } else false
            } else {
                // 平台账号同样要重排，否则 next_trigger 停在过期时间，当天不会再试
                val platformStore = com.heybox.checkin.data.PlatformStore(context)
                val day = com.heybox.checkin.data.AccountRegistry.todayKey()
                val used = platformStore.retryCount(ref, day)
                if (used < com.heybox.checkin.data.SessionStore.MAX_RETRIES) {
                    platformStore.setRetryCount(ref, day, used + 1)
                    val at = System.currentTimeMillis() + 10 * 60_000L
                    Scheduler.scheduleWithKind(context, at, ref, com.heybox.checkin.data.NextKind.RETRY)
                } else false
            }
            if (!retryScheduled) {
                // 重试预算用完且启动一直被拒：把主闹钟排到下一天，
                // 别让 next_trigger 停在过去的那一刻、从此没有明天。
                Scheduler.scheduleNext(context, ref, skipToday = true)
            }
        }
    }
}
