package com.heybox.checkin.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.heybox.checkin.R
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.TodayProgress
import com.heybox.checkin.ui.MainActivity

object Notifications {

    const val CHANNEL_ID = "checkin"

    /**
     * 连续失败用的第二条通道：普通通道是 LOW（无声），
     * 「连着几天没签上」必须能响一次，否则仍然是静默失败。
     */
    private const val WARN_CHANNEL_ID = "checkin_warn"

    /**
     * 版本更新提醒单独一条通道：用户可能只想收签到结果、不想被更新打扰，
     * 分开才能在系统设置里单独关掉。
     */
    private const val UPDATE_CHANNEL_ID = "checkin_update"

    /**
     * 登录态体检提醒单独一条通道：它和「今天签没签上」无关，
     * 用户可能只想收签到结果、不想被打扰，分开才能单独关。
     */
    private const val SESSION_CHANNEL_ID = "checkin_session"

    /** 当晚该跑没跑单独一条通道：和时间段、后台清理有关，和单账号失败不是一回事。 */
    private const val MISSED_CHANNEL_ID = "checkin_missed"

    /** 奖励对账单独一条通道：签到成功但奖励没到账，和「没签上」是两件事。 */
    private const val REWARD_CHANNEL_ID = "checkin_reward"

    /** 月报单独一条通道：一个月一次，不该混进每日签到结果。 */
    private const val REPORT_CHANNEL_ID = "checkin_report"

    /**
     * 通知编号分段。
     *
     * 通知编号共用一个命名空间：撞了就是同一条通知，后发的把先发的盖掉。
     * 每账号一类的编号是「基址 + [com.heybox.checkin.data.AccountRef.lockCode]」，
     * lockCode = 平台序号 * 10 + 槽位，会随平台数量变长，
     * 所以固定编号要整段避开，不能只躲开眼下这几个账号。
     * NotificationIdsTest 会把全部分段算一遍重号。
     */
    internal const val SERVICE_ID = 10
    /** Agent 模式的前台通知固定一条：避开固定编号与账号段（内置 11~186、自定义 6821~7015）。 */
    internal const val AGENT_ID = 900
    internal const val RESULT_ID = 11
    /** 版本更新提醒固定一条：必须在账号段（11 ~ 176）之外。 */
    internal const val UPDATE_ALERT_ID = 400
    /** 登录态提醒的编号段：不能和结果通知撞，否则会覆盖当天的签到结果。 */
    internal const val SESSION_ID = 13
    /** 奖励对账提醒的编号段：每个账号独立，不能和结果/登录态通知撞。 */
    internal const val REWARD_ID = 15
    /** 未执行提醒固定一条，用独立段避开结果/登录态通知的编号。 */
    internal const val MISSED_ID = 300
    /** 月报固定一条，避开每日结果通知的编号段。 */
    internal const val REPORT_ID = 500
    /**
     * 成功汇总固定一条：多个账号的成功结果都更新这一条，不再每个账号各占一条。
     * 编号必须在账号段（RESULT_ID / SESSION_ID / REWARD_ID + lockCode）之外。
     */
    internal const val SUMMARY_ID = 450
    /**
     * PendingIntent 的 requestCode 分段。
     *
     * requestCode 撞了，两个 Intent 会被系统当成同一个（组件、action 都一样），
     * 后建的把前面的 extras 盖掉：「重新登录」会弹成更新页。
     * 账号段是 43 ~ 206，固定的那几条要避开。
     */
    internal const val LOGIN_REQUEST = 43
    /** 版本更新提醒固定一条：在账号段之外。 */
    internal const val UPDATE_REQUEST = 700
    internal const val REPAIR_REQUEST = 45
    internal const val STATUS_REQUEST = 60
    internal const val REWARD_REQUEST = 61
    internal const val REPORT_REQUEST = 62

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "自动签到", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "每日签到进度与结果"
                },
            )
        }
        if (manager.getNotificationChannel(WARN_CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(WARN_CHANNEL_ID, "连续失败提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "连续多天没签上时提醒一次"
                },
            )
        }
        if (manager.getNotificationChannel(UPDATE_CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(UPDATE_CHANNEL_ID, "版本更新", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "有新版本时提醒一次"
                },
            )
        }
        if (manager.getNotificationChannel(SESSION_CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(SESSION_CHANNEL_ID, "登录态提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "登录即将到期或已经失效时提醒一次"
                },
            )
        }
        if (manager.getNotificationChannel(MISSED_CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(MISSED_CHANNEL_ID, "未执行提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "执行时段结束后仍没有任何执行记录时提醒一次"
                },
            )
        }
        if (manager.getNotificationChannel(REWARD_CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(REWARD_CHANNEL_ID, "奖励对账", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "签到成功但奖励连续未到账时提醒一次"
                },
            )
        }
        if (manager.getNotificationChannel(REPORT_CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(REPORT_CHANNEL_ID, "月报", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "每月生成上月签到月报时提醒一次"
                },
            )
        }
    }

    /**
     * 有新版本。
     *
     * 用户不开 App 就看不到更新弹窗，这条通知是唯一能把消息送到他面前的方式。
     * 点开直接进 App，首页的更新弹窗会接着弹出来。
     */
    fun updateAvailable(context: Context, tag: String) {
        Notifications.ensureChannel(context)
        val open = PendingIntent.getActivity(
            context,
            UPDATE_REQUEST,
            Intent(context, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_OPEN_UPDATE, true)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, UPDATE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_checkin)
            .setContentTitle("盒签 $tag 已发布")
            .setContentText("点开更新，覆盖安装即可保留账号和记录")
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(open)
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java).notify(UPDATE_ALERT_ID, notification)
        }
    }

    fun serviceNotification(
        context: Context,
        accountLabel: String?,
        text: String,
        progress: TodayProgress? = null,
    ): Notification {
        val title = if (accountLabel.isNullOrBlank()) "盒签正在执行" else "盒签正在执行 · $accountLabel"
        // Android 16 起，进行中的通知可以提到状态栏最上方并画出进度；
        // 更早的机型没有这些 API，走原来的普通通知，外观与行为都不变。
        if (Build.VERSION.SDK_INT >= LiveNotification.API && progress != null) {
            return liveServiceNotification(context, title, text, progress)
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_checkin)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openApp(context))
            .build()
    }

    /**
     * Android 16 的实时更新通知：带进度条与一句短文案。
     *
     * 这里用平台的 [android.app.Notification.Builder] 而不是 NotificationCompat：
     * 进度样式是平台类型，兼容库里没有对应的挂载口。
     */
    @RequiresApi(LiveNotification.API)
    private fun liveServiceNotification(
        context: Context,
        title: String,
        text: String,
        progress: TodayProgress,
    ): Notification {
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_checkin)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(context))
        LiveNotification.decorate(builder, progress)
        LiveNotification.requestPromoted(context, builder)
        return builder.build()
    }

    fun updateService(
        context: Context,
        accountLabel: String?,
        text: String,
        progress: TodayProgress? = null,
    ) {
        context.getSystemService(NotificationManager::class.java)
            .notify(SERVICE_ID, serviceNotification(context, accountLabel, text, progress))
    }

    /**
     * 执行结果通知。
     *
     * @param ref 账号：每个账号的结果各占一条通知，不能互相覆盖。
     * @param accountLabel 账号备注名，放在标题后面，群里推送与通知一眼能分清是谁。
     * @param hint 失败时给用户的下一步（来自 [com.heybox.checkin.data.Failure.hint]）；
     * @param streak 连续没签上的天数，≥2 时换成会响的通道并直接把天数写进标题；
     * @param kind 失败分类。登录过期时不再给「重试」（一定失败），直接给「重新登录」。
     */
    fun result(
        context: Context,
        ref: AccountRef,
        accountLabel: String?,
        success: Boolean,
        text: String,
        hint: String? = null,
        streak: Int = 0,
        kind: FailureKind? = null,
    ) {
        // 通道多半已在进程启动时建好，但第一次闹钟就可能走到这里（服务还没 onCreate）；
        // 向不存在的通道发通知在 Android 8+ 会被静默丢弃，最需要提醒的失败场景反而没声
        ensureChannel(context)
        val session = kind == FailureKind.SESSION
        val warn = !success && !session && streak >= 2
        val title = when {
            success -> "今日签到完成"
            session -> "登录已过期"
            warn -> "连续 $streak 天没签上"
            else -> "签到失败"
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.notify(
            RESULT_ID + ref.lockCode,
            NotificationCompat.Builder(context, if (warn) WARN_CHANNEL_ID else CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_checkin)
                .setContentTitle(if (accountLabel.isNullOrBlank()) title else "$title · $accountLabel")
                .setContentText(text)
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        if (hint.isNullOrBlank()) text else "$text\n$hint",
                    ),
                )
                .setAutoCancel(true)
                .setContentIntent(
                    when {
                        session -> loginIntent(context, ref)
                        !success -> repairIntent(context, ref)
                        else -> openApp(context)
                    },
                )
                .apply {
                    when {
                        session -> addAction(0, "重新登录", loginIntent(context, ref))
                        // 人机验证自动重试一定过不去，给「查看处理」比给「重试」有用
                        !success && kind == FailureKind.CAPTCHA ->
                            addAction(0, "查看处理", repairIntent(context, ref))
                        !success -> addAction(0, "立即重试", retryIntent(context, ref))
                    }
                }
                .build(),
        )
    }

    /** 同一账号重试/补跑成功后撤掉之前的失败通知，别让通知栏一直挂着「签到失败」。 */
    fun clearResult(context: Context, ref: AccountRef) {
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(RESULT_ID + ref.lockCode)
        }
    }

    /**
     * 成功汇总：同一个通知编号原地更新「已完成 X/Y」。
     *
     * 多账号时成功结果合并成一条，避免 36 个账号各弹一条；失败仍走 [result] 单独提醒。
     * 只配了一个账号时保持原样：标题带账号名、正文是当次奖励明细，不显示进度。
     */
    fun successSummary(
        context: Context,
        progress: TodayProgress?,
        accountLabel: String? = null,
        text: String? = null,
    ) {
        ensureChannel(context)
        val copy = successSummaryCopy(progress, accountLabel, text)
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_checkin)
            .setContentTitle(copy.title)
            .setContentText(copy.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(copy.body))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openApp(context))
        copy.progress?.let { builder.setProgress(it.total, it.done, false) }
        runCatching {
            context.getSystemService(NotificationManager::class.java).notify(SUMMARY_ID, builder.build())
        }
    }

    /** 成功汇总的标题与正文；纯函数方便单测。 */
    internal fun successSummaryCopy(
        progress: TodayProgress?,
        accountLabel: String? = null,
        text: String? = null,
    ): SuccessSummary {
        val label = accountLabel?.takeIf { it.isNotBlank() }
        if (progress == null || progress.total <= 1) {
            return SuccessSummary(
                title = if (label == null) "今日签到完成" else "今日签到完成 · $label",
                body = text?.trim().orEmpty(),
                progress = null,
            )
        }
        return if (progress.done >= progress.total) {
            SuccessSummary(
                title = "今日签到全部完成",
                body = "${progress.total} 个账号都签好了 · 点开看今日收益",
                progress = null,
            )
        } else {
            SuccessSummary(
                title = "今日签到 · 已完成 ${progress.done}/${progress.total}",
                body = "点开看今日进度",
                progress = progress,
            )
        }
    }

    /** [successSummaryCopy] 的结果。 */
    internal data class SuccessSummary(
        val title: String,
        val body: String,
        /** 非空时通知上显示进度条。 */
        val progress: TodayProgress?,
    )

    /**
     * 登录态体检的提醒：凭据快到期、或者服务端明确说已经失效。
     *
     * 编号与签到结果通知分开：结果通知是「今天签没签上」，这条是「这个账号的登录快不行了」，
     * 两条要能同时存在。点开直接进这个账号的登录页。
     */
    fun sessionWarning(
        context: Context,
        ref: AccountRef,
        accountLabel: String,
        text: String,
        expired: Boolean,
    ) {
        ensureChannel(context)
        val title = if (expired) "登录可能已过期" else "登录即将到期"
        val notification = NotificationCompat.Builder(context, SESSION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_checkin)
            .setContentTitle(if (accountLabel.isBlank()) title else "$title · $accountLabel")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(loginIntent(context, ref))
            .addAction(0, "重新登录", loginIntent(context, ref))
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                .notify(SESSION_ID + ref.lockCode, notification)
        }
    }

    /** 登录过期时直接落到登录页，少一步「打开 App → 找横幅」；账号标识让重登只影响这个账号。 */
    private fun loginIntent(context: Context, ref: AccountRef): PendingIntent = PendingIntent.getActivity(
        context,
        LOGIN_REQUEST + ref.lockCode,
        Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN_LOGIN, true)
            .putExtra(MainActivity.EXTRA_OPEN_LOGIN_TOKEN, SessionStore(context).openLoginToken())
            .putExtra(Scheduler.EXTRA_ACCOUNT, ref.id)
            .putExtra(Scheduler.EXTRA_SLOT, ref.slot)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /**
     * 连续多天签到奖励未到账。
     *
     * 和「签到失败」分开：签到本身成功了，失败的是平台记账；
     * 点开直接进奖励对账页，用户能看到是哪个平台、哪几天。
     */
    fun rewardUnpaid(
        context: Context,
        ref: AccountRef,
        accountLabel: String,
        streak: Int,
    ) {
        ensureChannel(context)
        val title = "连续 $streak 天奖励未到账"
        val text = "平台显示签到成功，但账本/余额里没有这笔奖励。点开查看奖励对账。"
        val notification = NotificationCompat.Builder(context, REWARD_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_checkin)
            .setContentTitle(if (accountLabel.isBlank()) title else "$title · $accountLabel")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(rewardAuditIntent(context))
            .addAction(0, "查看对账", rewardAuditIntent(context))
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                .notify(REWARD_ID + ref.lockCode, notification)
        }
    }

    /** 每月月报已生成：点开直接看完整月报和分享长图。 */
    fun monthlyReport(context: Context, monthLabel: String, detail: String) {
        ensureChannel(context)
        val notification = NotificationCompat.Builder(context, REPORT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_checkin)
            .setContentTitle("盒签 · $monthLabel 月报")
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(reportIntent(context))
            .addAction(0, "查看月报", reportIntent(context))
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java).notify(REPORT_ID, notification)
        }
    }

    /** 当晚该跑没跑：一条汇总通知，列出没有执行记录的账号。
     *
     * 点击进入运行状态页，用户能直接看到下次排程、权限与最近记录。
     */
    fun missedRun(context: Context, labels: List<String>, staleDay: Boolean) {
        if (labels.isEmpty()) return
        ensureChannel(context)
        val dayWord = if (staleDay) "上一轮" else "今天"
        val title = if (labels.size == 1) {
            "${dayWord}还有 1 个账号没执行"
        } else {
            "${dayWord}还有 ${labels.size} 个账号没执行"
        }
        val text = labels.joinToString("、")
        val notification = NotificationCompat.Builder(context, MISSED_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_checkin)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText("执行时段已经结束，这些账号没有任何执行记录：$text"))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openStatusIntent(context))
            .addAction(0, "查看状态", openStatusIntent(context))
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java).notify(MISSED_ID, notification)
        }
    }

    /** 点失败通知的正文/「查看处理」：只导航到账号详情，不清凭据。 */
    private fun repairIntent(context: Context, ref: AccountRef): PendingIntent = PendingIntent.getActivity(
        context,
        REPAIR_REQUEST + ref.lockCode,
        Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN_REPAIR, true)
            .putExtra(Scheduler.EXTRA_ACCOUNT, ref.id)
            .putExtra(Scheduler.EXTRA_SLOT, ref.slot)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun openStatusIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        STATUS_REQUEST,
        Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN_STATUS, true)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun rewardAuditIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        REWARD_REQUEST,
        Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN_AUDIT, true)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun reportIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        REPORT_REQUEST,
        Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN_REPORT, true)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** 失败通知上的「立即重试」：直接拉起这个账号的前台服务，跳过「今天已完成」的拦截。 */
    private fun retryIntent(context: Context, ref: AccountRef): PendingIntent {
        val intent = Intent(context, CheckInService::class.java)
            .setAction(CheckInService.ACTION_RETRY)
            .putExtra(CheckInService.EXTRA_FORCE, true)
            .putExtra(Scheduler.EXTRA_ACCOUNT, ref.id)
            .putExtra(Scheduler.EXTRA_SLOT, ref.slot)
        return PendingIntent.getForegroundService(
            context,
            RequestCodes.notificationRetry(ref),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        RequestCodes.OPEN_APP,
        Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
