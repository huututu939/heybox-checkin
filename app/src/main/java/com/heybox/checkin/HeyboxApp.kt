package com.heybox.checkin

import android.app.Application
import com.heybox.checkin.data.AccountRegistry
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
        // 顺手清掉过期日志：日志只留 7 天，别让旧文件一直堆着。
        // 读+重写最多 256 KB，别占着主线程——冷启动卡在主线程上很明显。
        AppLog.purgeOldAsync(this)

        // 每次进程起来都确认值守兜底还在：JobScheduler 跨重启会恢复，
        // 但覆盖安装、清后台、部分 ROM 的省电策略会把它丢掉，这里幂等补一次。
        val store = SessionStore(this)
        if (!store.legacyAlarmsCleared()) {
            Scheduler.cancelLegacy(this)
            store.markLegacyAlarmsCleared()
        }
        if (store.scheduledEnabled()) {
            val accounts = AccountRegistry.all(this)
                .filter { AccountRegistry.hasCredentials(this, it.ref) }
            if (accounts.isNotEmpty()) {
                Watchdog.schedule(this)
                // 冷启动顺手把主闹钟也补回来：旧版清理、ROM 清后台都可能把主闹钟弄丢
                accounts.forEach { entry ->
                    val at = AccountRegistry.nextTrigger(this, entry.ref)
                    if (at > System.currentTimeMillis()) {
                        Scheduler.rearm(this, at, entry.ref)
                    } else {
                        Scheduler.armDeadline(this, entry.ref)
                    }
                }
            }
        }
    }
}