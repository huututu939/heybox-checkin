package com.heybox.checkin.data

import android.content.Context
import android.os.Build
import com.heybox.checkin.BuildConfig
import com.heybox.checkin.core.HeyboxSign
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 诊断信息：把「版本 / 机型 / 权限 / 调度 / 上次结果 / 最近崩溃」拼成一段可复制的文本。
 * 只放排查必需的环境与状态，不带 heybox_id、pkey、token 等凭据。
 */
object Diagnostics {

    private const val CRASH_FILE = "last_crash.txt"

    fun report(context: Context): String {
        val store = SessionStore(context)
        val config = store.load()
        val sb = StringBuilder()
        sb.appendLine("盒签 v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        sb.appendLine(
            "小黑盒客户端: ${HeyboxSign.APP_VERSION}/${HeyboxSign.APP_BUILD} · " +
                "shader ${store.shaderVersion()}（本地兜底 ${HeyboxSign.SHADER_VERSION}）",
        )
        sb.appendLine(
            "设备身份: " + when {
                store.officialDeviceId() != null -> "官方 App（同设备）"
                store.deviceToken() != null -> "网页 SDK"
                else -> "未知"
            },
        )
        sb.appendLine("包名: ${context.packageName}")
        sb.appendLine("系统: ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        sb.appendLine("小黑盒登录态: " + when {
            config == null -> "未登录"
            store.sessionExpired() -> "已过期，待重新登录"
            else -> "已登录"
        })
        // 全部平台的账号：只报小黑盒的话，用户反馈「B 站没跑」时包里什么都看不出来
        val entries = AccountRegistry.all(context)
        if (entries.isEmpty()) {
            sb.appendLine("账号: 无")
        } else {
            sb.appendLine("账号: ${entries.size} 个")
            entries.forEach { entry ->
                sb.append("  - ${entry.platform.label}·${entry.label}")
                sb.append("：登录")
                sb.append(if (entry.hasCredentials) "有" else "无")
                if (entry.expired) sb.append("·已过期")
                if (entry.paused) sb.append("·已暂停")
                // 凭据有效期：网易云这类会话会过期，掉了登录用户只觉得「莫名其妙」
                entry.expiresAt?.let { at ->
                    val days = ((at - System.currentTimeMillis()) / 86_400_000L).toInt()
                    sb.append("·" + if (days > 0) "$days 天后到期" else "已到期")
                }
                // 上次结果与停在哪个阶段：所有平台都要有，卡住的时候全靠这两行
                AccountRegistry.lastResult(context, entry.ref)?.takeIf { it.isNotBlank() }?.let {
                    sb.append("·上次 $it")
                }
                AccountRegistry.lastStage(context, entry.ref)?.takeIf { it.isNotBlank() }?.let {
                    sb.append("·阶段 $it")
                }
                sb.appendLine()
            }
        }
        sb.appendLine("定时: " + if (store.scheduledEnabled()) {
            // 逐账号看排程：全局只有一个 next_trigger 时，第二个账号有没有排上看不出来。
            // 只统计「真的会跑」的账号——过期账号也会被排到明天，算进 armed 会把
            // 真正没排上的账号盖掉。
            val now = System.currentTimeMillis()
            val idle = entries.filter { !it.paused && !it.expired && it.hasCredentials }
            val armed = idle.filter { AccountRegistry.nextTrigger(context, it.ref) > now }
            when {
                idle.isEmpty() -> "开启，没有可执行的账号"
                armed.isEmpty() -> "开启，所有账号都未排定"
                armed.size < idle.size -> "开启，${armed.size}/${idle.size} 个账号已排定"
                else -> "开启，${armed.size} 个账号已排定"
            }
        } else "关闭")
        sb.appendLine(
            "通知权限: " +
                (PermissionState.notificationBlockedReason(context)?.let { "不可用（$it）" } ?: "已允许"),
        )
        sb.appendLine(
            "精确闹钟: " + when {
                Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> "无需（API < 31）"
                PermissionState.exactAlarmAllowed(context) -> "已授权"
                else -> "未授权"
            },
        )
        sb.appendLine("电池优化: " + if (PermissionState.batteryAllowed(context)) "已忽略限制" else "未忽略")
        // 保活向导的同一份口径：机型、后台限制、手动确认项。用户报「后台不跑」时先看这里。
        runCatching { keepAliveSnapshot(context, store) }.getOrNull()?.let { snapshot ->
            sb.appendLine("保活: ${snapshot.guide.label} · ${keepAliveSummary(snapshot)}")
        }
        sb.appendLine(
            "后台限制: " + if (PermissionState.backgroundRestricted(context)) "已限制后台活动" else "未限制",
        )
        sb.appendLine("自启动确认: " + if (store.startupConfirmed()) "已确认" else "未确认")
        sb.appendLine(
            "最近任务锁定: " +
                if (store.keepAliveConfirmedAt(RECENT_TASK_ID) > 0L) "已确认" else "未确认",
        )
        sb.appendLine(
            "看门狗上次: " +
                if (store.watchdogLastAt() > 0L) time(store.watchdogLastAt()) else "还没有记录",
        )
        // 奖励对账：用户反馈「签到成功但奖励没到」时，这一行先说明平台有没有可核对账本
        runCatching {
            val histories = entries.associate { it.ref to AccountRegistry.history(context, it.ref) }
            val audit = rewardAuditReport(entries, histories)
            sb.appendLine("奖励对账: 本月签到 ${audit.signedDays} 天 · 未到账 ${audit.unpaidDays} 天")
        }.onFailure {
            sb.appendLine("奖励对账: 读取失败（${it.javaClass.simpleName}）")
        }
        // 系统兜底：周期 Job 被 ROM 清掉的话，闹钟丢了就再也没人补，
        // 表现就是「只有点开 App 才会执行」。这一行能直接看出来。
        sb.appendLine(
            "值守兜底: " + runCatching {
                val jobs = context.getSystemService(android.content.Context.JOB_SCHEDULER_SERVICE)
                    as android.app.job.JobScheduler
                if (jobs.getPendingJob(com.heybox.checkin.work.Watchdog.JOB_ID) != null) {
                    "已排定"
                } else {
                    "缺失（闹钟丢了就只能点开 App 补）"
                }
            }.getOrElse { "读不到（${it.javaClass.simpleName}）" },
        )
        // 今日状态与上次结果按账号列一遍：只报小黑盒的话，新平台的问题看不出来
        if (entries.isNotEmpty()) {
            sb.appendLine("各账号今日状态:")
            entries.forEach { entry ->
                val record = AccountRegistry.todayRecord(context, entry.ref)
                sb.append("  - ${entry.platform.label}·${entry.label}")
                sb.append("：")
                sb.append(
                    when {
                        record == null -> "今天没跑"
                        record.error != null -> "失败（${record.error.take(60)}）"
                        record.signed -> "已签"
                        else -> "已执行未确认"
                    },
                )
                if (record != null && (record.signed || record.signUnpaid)) {
                    sb.append(" · 奖励").append(rewardAuditText(record))
                }
                val next = AccountRegistry.nextTrigger(context, entry.ref)
                if (next > 0L) sb.append(" · 下次 ${time(next)}")
                // 上次留在哪个阶段：卡住不动时这是最直接的一条线索
                if (entry.platform == Platform.HEYBOX) {
                    SessionStore(context, entry.slot).lastStage()?.let { sb.append(" · 上次阶段 $it") }
                }
                sb.appendLine()
            }
        }
        val crash = readCrash(context)
        sb.appendLine("最近崩溃: " + (crash?.take(600)?.replace("\n", " | ") ?: "无"))
        return sb.toString().trim()
    }

    fun readCrash(context: Context): String? = runCatching {
        val f = File(context.filesDir, CRASH_FILE)
        if (f.exists()) f.readText() else null
    }.getOrNull()

    /** 全局异常兜底：把崩溃写进 filesDir，再交给系统默认处理器，不吞异常。 */
    fun installCrashHandler(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val text = buildString {
                    appendLine("时间: ${time(System.currentTimeMillis())}")
                    appendLine("线程: ${thread.name}")
                    appendLine(error.stackTraceToString())
                }
                File(app.filesDir, CRASH_FILE).writeText(text)
                // 崩溃也进日志：用户抓日志时不用再单独找崩溃文件
                AppLog.error(app, "crash", "未捕获异常 thread=${thread.name}", error)
                // 进程马上要退了，等队列排空，别把这条丢了
                AppLog.flush(1_000)
            }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun time(ms: Long): String =
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
}
