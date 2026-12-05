package com.heybox.checkin.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.SessionStore

class CheckInReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // 旧版排下的闹钟没有 slot extra：缺省落到槽位 0（升级前唯一的账号），
        // 不能落到「当前账号」——用户升级后可能已经切到第二个号
        val slot = intent.getIntExtra(Scheduler.EXTRA_SLOT, 0)

        // 截止检查：窗口结束还没跑就补一次（由精确闹钟触发，允许拉起前台服务）
        if (intent.action == Scheduler.ACTION_DEADLINE) {
            // 暂停的账号不补签；恢复时由界面重新排程。
            if (SessionStore(context, slot).paused()) return
            Watchdog.catchUp(context, slot)
            return
        }

        val store = SessionStore(context, slot)
        AppLog.info(context, "trigger", "闹钟触发 槽位=$slot 类型=${intent.action ?: "普通"}")
        if (!store.scheduledEnabled()) return
        // 单账号暂停：闹钟到点也不跑，也不重排（恢复时由界面重新排一次）。
        if (store.paused()) {
            AppLog.info(context, "trigger", "槽位=$slot 已暂停，跳过")
            return
        }
        // 凭据被清掉（退出登录 / 重登中）时不要空跑一次再报失败；等重新登录后首页重排。
        if (!store.hasCredentials()) {
            AppLog.warn(context, "trigger", "槽位=$slot 没有凭据，跳过")
            return
        }
        // 登录已过期：再跑也是每天一条过期通知 + 一次无效请求。重排到明天维持周期，
        // 用户重新登录后首页会立刻按新时刻排。
        if (store.sessionExpired()) {
            AppLog.warn(context, "trigger", "槽位=$slot 登录已过期，重排到明天")
            Scheduler.scheduleNext(context, slot, skipToday = true)
            return
        }

        try {
            // 长流程（几十秒到两分钟）必须靠前台服务承载；在接收器里硬跑会被系统按 ANR 掐断。
            CheckInService.start(context, slot)
        } catch (e: Exception) {
            // Android 12+ 少数机型拒绝后台起前台服务：给明确提示并按预算稍后重试，不在接收器里执行任务。
            Notifications.result(
                context,
                slot = slot,
                accountLabel = store.accountAlias(slot),
                success = false,
                text = "系统拒绝后台启动，稍后会再试一次；反复出现请打开 App 手动执行",
            )
            store.setLastResult("系统拒绝后台启动：${e.javaClass.simpleName}")
            if (store.takeRetry()) {
                val at = System.currentTimeMillis() + 10 * 60_000L
                val ok = Scheduler.schedule(context, at, slot)
                store.setNextTrigger(if (ok) at else 0L)
            }
        }
    }
}