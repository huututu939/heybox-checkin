package com.heybox.checkin.work

import android.app.job.JobParameters
import android.app.job.JobService
import com.heybox.checkin.data.SessionHealth
import com.heybox.checkin.data.UpdateAlerter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 周期任务做四件事：
 * 1. 补做错过的当晚未执行审计（[MissedRun.checkDue]）
 * 2. 发现今天的闹钟丢了就重新排一次（[Watchdog.repairAlarm]）
 * 3. 顺手查一次新版本——用户不开 App 时，这是唯一能把更新告诉他的路径
 * 4. 按天做一次登录态体检
 *
 * 不在 JobService 里直接 startForegroundService：Android 12+ 的后台启动限制不豁免
 * JobScheduler，直接起会抛 ForegroundServiceStartNotAllowedException。
 */
class WatchdogJobService : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters?): Boolean {
        // 审计要读多个账号的历史，不能放在 onStartJob 主线程；repairAlarm 也一起放进来，
        // 顺序必须先审计再重排——重排会把「错过」的审计计划改成下一天。
        scope.launch {
            runCatching { MissedRun.checkDue(applicationContext) }
            runCatching { Watchdog.repairAlarm(applicationContext) }
            // 检查更新要联网；跑完必须告诉系统任务结束
            runCatching { UpdateAlerter.checkAndNotify(applicationContext) }
            // 登录态体检：用户不开 App 时，这是唯一能提前发现「凭据已经失效」的时机
            runCatching { SessionHealth.runIfDue(applicationContext) }
            if (params != null) jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}
