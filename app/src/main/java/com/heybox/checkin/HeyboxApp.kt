package com.heybox.checkin

import android.app.Application
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.Diagnostics
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.work.Notifications
import com.heybox.checkin.work.Scheduler
import com.heybox.checkin.work.Watchdog

class HeyboxApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Diagnostics.installCrashHandler(this)
        // 通知通道随进程建好：失败通知可能先于服务 onCreate 发出（首次闹钟就启动失败时）
        Notifications.ensureChannel(this)
        // 顺手清掉过期日志：日志只留 7 天，别让旧文件一直堆着
        AppLog.purgeOld(this)

        // 每次进程起来都确认值守兜底还在：JobScheduler 跨重启会恢复，
        // 但覆盖安装、清后台、部分 ROM 的省电策略会把它丢掉，这里幂等补一次。
        val store = SessionStore(this)
        if (store.scheduledEnabled()) {
            val slots = store.accountSlots().filter { SessionStore(this, it).hasCredentials() }
            if (slots.isNotEmpty()) {
                Watchdog.schedule(this)
                slots.forEach { Scheduler.armDeadline(this, it) }
            }
        }
    }
}