package com.heybox.checkin.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.heybox.checkin.data.SessionStore

class CheckInReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // 截止检查：窗口结束还没跑就补一次（由精确闹钟触发，允许拉起前台服务）
        if (intent.action == Scheduler.ACTION_DEADLINE) {
            Watchdog.catchUp(context)
            return
        }

        val store = SessionStore(context)
        if (!store.scheduledEnabled()) return
        // 凭据被清掉（退出登录 / 重登中）时不要空跑一次再报失败；等重新登录后首页重排。
        if (!store.hasCredentials()) return
        // 登录已过期：再跑也是每天一条过期通知 + 一次无效请求。重排到明天维持周期，
        // 用户重新登录后首页会立刻按新时刻排。
        if (store.sessionExpired()) {
            Scheduler.scheduleNext(context, skipToday = true)
            return
        }

        try {
            // 长流程（几十秒到两分钟）必须靠前台服务承载；在接收器里硬跑会被系统按 ANR 掐断。
            CheckInService.start(context)
        } catch (e: Exception) {
            // Android 12+ 少数机型拒绝后台起前台服务：给明确提示并按预算稍后重试，不在接收器里执行任务。
            Notifications.result(context, false, "系统拒绝后台启动，稍后会再试一次；反复出现请打开 App 手动执行")
            store.setLastResult("系统拒绝后台启动：${e.javaClass.simpleName}")
            if (store.takeRetry()) {
                val at = System.currentTimeMillis() + 10 * 60_000L
                val ok = Scheduler.schedule(context, at)
                store.setNextTrigger(if (ok) at else 0L)
            }
        }
    }
}
