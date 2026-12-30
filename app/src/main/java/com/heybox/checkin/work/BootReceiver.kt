package com.heybox.checkin.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.widget.Widgets

/**
 * 精确闹钟权限变化广播的 action。
 *
 * `AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED` 是 API 31 才有的常量，
 * 直接引用会让字节码在低版本上解析失败；这里的值自 API 31 起没变过，写成字面量最稳。
 */
internal const val ACTION_EXACT_ALARM_PERMISSION_CHANGED =
    "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"

/**
 * 重启、应用更新、改时间 / 换时区、精确闹钟权限被改动后，闹钟都要重新落一次。
 *
 * 时间变更单独处理：随机时刻是按旧时区的窗口抽的，原样重落可能落到窗口外，
 * 所以这里重新抽一次（窗口已经过则按补签逻辑排到 1–3 分钟后）。
 *
 * 每个账号各有自己的主闹钟与 next_trigger，这里逐个账号处理。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = SessionStore(context)
        val timeChanged = intent.action == Intent.ACTION_TIME_CHANGED ||
            intent.action == Intent.ACTION_TIMEZONE_CHANGED
        // 用户在系统里开关「闹钟和提醒」后系统会发这个广播。权限刚给回时，
        // 之前因「精确闹钟被拒」而没排上的账号必须立刻补排，
        // 不能等他下次主动打开 App——备用机上很多人一周都不开一次。
        val alarmPermissionChanged = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            intent.action == ACTION_EXACT_ALARM_PERMISSION_CHANGED

        if (store.scheduledEnabled()) {
            AccountRegistry.all(context).forEach { entry ->
                val ref = entry.ref
                if (!AccountRegistry.hasCredentials(context, ref)) return@forEach
                val stored = AccountRegistry.nextTrigger(context, ref)
                when {
                    // 改时间/换时区：原时刻按旧窗口抽的，重新抽签。窗口要是已经过完，
                    // catchUp 会排到 1–3 分钟后——和开机、打开 App 的补签逻辑一致，
                    // 不能只排到明天把今天静默丢掉。
                    timeChanged -> Scheduler.scheduleNext(context, ref)
                    // 权限刚给回：现在没有未来闹钟的账号立刻排一次（有的话下面的 rearm 不动它）
                    alarmPermissionChanged && stored <= System.currentTimeMillis() ->
                        Scheduler.scheduleNext(context, ref)
                    // 重启 / 覆盖安装会取消闹钟，但计划时间还在未来时不要重新抽签。
                    stored > System.currentTimeMillis() -> Scheduler.rearm(context, stored, ref)
                    else -> Scheduler.scheduleNext(context, ref)
                }
            }
            if (alarmPermissionChanged) {
                AppLog.info(context, "schedule", "精确闹钟权限变化，已重排所有账号")
            }
        }
        // 攒着等汇总的结果：重启会清闹钟。旧日期的残留不等今天的兜底时刻，立刻补排；
        // 否则昨天的结果会一直压到今天晚上 22 点的兜底时刻才发出去。
        if (store.pushDigest() && store.pushInbox().isNotEmpty()) {
            val now = System.currentTimeMillis()
            val today = AccountRegistry.todayKey(now)
            val hasOldDay = store.pushInbox().any { it.runDay != today }
            val at = if (hasOldDay) {
                now + 60_000L
            } else {
                maxOf(Scheduler.digestDeadline(context, now), now + 60_000L)
            }
            Scheduler.armDigest(context, at)
        }
        Widgets.refresh(context)
    }
}
