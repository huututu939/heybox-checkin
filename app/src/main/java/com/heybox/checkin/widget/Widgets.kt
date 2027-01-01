package com.heybox.checkin.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.heybox.checkin.R
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.ui.MainActivity
import com.heybox.checkin.work.CheckInService
import com.heybox.checkin.work.RequestCodes
import com.heybox.checkin.work.Scheduler

/**
 * 桌面小组件。用 RemoteViews 而不是 Glance：不引新依赖，系统桌面直接托管绘制，
 * 也顺带把进程重要性往上抬一档（有 widget 的包被回收得更晚）。
 *
 * 多平台后不再跟随某一账号：所有账号聚合成「已完成 N/M」。按钮在只有一个待执行账号时
 * 直接签它，多个账号时打开 App 的看板由用户一键执行。
 *
 * 视觉对齐 App 内 Native：26dp 玻璃面板、大数字进度 + 琥珀进度带、glow 主按钮，
 * 浅色 / 深色跟随系统（色值在 values/values-night 的 widget_* 资源里）。
 */
object Widgets {

    fun refresh(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val targets = listOf(
            Widget4x1Provider::class.java to R.layout.widget_4x1,
            Widget2x2Provider::class.java to R.layout.widget_2x2,
        )
        // 先查有哪些组件实例挂在桌面上：一个都没有就不用读账号与历史
        val pending = targets.mapNotNull { (provider, layout) ->
            val ids = manager.getAppWidgetIds(ComponentName(context, provider))
            if (ids.isEmpty()) null else layout to ids
        }
        if (pending.isEmpty()) return
        val data = read(context)
        for ((layout, ids) in pending) {
            val views = build(context, layout, data)
            for (id in ids) manager.updateAppWidget(id, views)
        }
    }

    /** 所有账号的今日状态 + 最早的下次时间；不区分平台。 */
    internal fun read(context: Context): WidgetBoard {
        val now = System.currentTimeMillis()
        val accounts = AccountRegistry.all(context).map { entry ->
            val record = AccountRegistry.todayRecord(context, entry.ref, now)
            WidgetAccount(
                refId = entry.ref.id,
                signed = record?.signed == true && record.error == null,
                failed = record != null && record.error != null,
                hasCredentials = entry.hasCredentials,
                expired = entry.expired,
                paused = entry.paused,
                nextAt = AccountRegistry.nextTrigger(context, entry.ref),
                nextKind = AccountRegistry.nextKind(context, entry.ref),
            )
        }
        return describeBoard(accounts, SessionStore(context).scheduledEnabled(), now)
    }

    internal fun build(context: Context, layout: Int, data: WidgetBoard): RemoteViews {
        val views = RemoteViews(context.packageName, layout)
        val hasProgress = data.needsLogin == 0 && data.total > 0
        val allDone = hasProgress && data.done >= data.total && data.failed == 0
        val bad = data.tone == WidgetTone.BAD
        // 颜色全部交给布局里的资源引用（跟随系统深浅）；代码只切显隐，
        // 避免夜间切换后缓存的旧色值留在桌面上。
        if (layout == R.layout.widget_4x1) {
            views.setTextViewText(R.id.widget_status, data.status)
            // 有失败时第二行说原因；其余时候说下次时间
            val failedOnly = data.needsLogin == 0 && data.failed > 0
            val sub = if (failedOnly) data.delta else data.schedule
            views.setTextViewText(R.id.widget_schedule, sub)
            views.setTextViewText(R.id.widget_schedule_error, sub)
            views.setViewVisibility(R.id.widget_schedule, if (bad) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widget_schedule_error, if (bad) View.VISIBLE else View.GONE)
            if (hasProgress) {
                views.setViewVisibility(R.id.widget_progress, View.VISIBLE)
                views.setProgressBar(R.id.widget_progress, data.total, data.done, false)
            } else {
                views.setViewVisibility(R.id.widget_progress, View.GONE)
            }
        } else {
            if (data.total == 0 && data.needsLogin == 0) {
                // 没有账号 / 全部暂停时，右上角文案与正文重复，收起
                views.setViewVisibility(R.id.widget_next, View.GONE)
            } else {
                views.setViewVisibility(R.id.widget_next, View.VISIBLE)
                views.setTextViewText(R.id.widget_next, data.brief)
            }
            if (hasProgress) {
                views.setViewVisibility(R.id.widget_number_row, View.VISIBLE)
                views.setViewVisibility(R.id.widget_headline, View.GONE)
                views.setViewVisibility(R.id.widget_progress, View.VISIBLE)
                views.setTextViewText(R.id.widget_done, data.done.toString())
                views.setTextViewText(R.id.widget_total, "/${data.total}")
                views.setTextViewText(R.id.widget_delta, if (allDone) data.status else data.delta)
                views.setTextViewText(R.id.widget_delta_error, data.delta)
                views.setProgressBar(R.id.widget_progress, data.total, data.done, false)
            } else {
                views.setViewVisibility(R.id.widget_number_row, View.GONE)
                views.setViewVisibility(R.id.widget_headline, View.VISIBLE)
                views.setViewVisibility(R.id.widget_progress, View.GONE)
                views.setTextViewText(R.id.widget_headline, data.status)
                views.setTextViewText(R.id.widget_delta, data.delta)
                views.setTextViewText(R.id.widget_delta_error, data.delta)
            }
            views.setViewVisibility(R.id.widget_delta, if (bad) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widget_delta_error, if (bad) View.VISIBLE else View.GONE)
        }
        views.setTextViewText(R.id.widget_action, data.action)
        views.setTextViewText(R.id.widget_action_soft, data.action)
        // 全部完成时不再用 glow 催着点，换成安静的 well 胶囊；其余状态一律回到 glow
        views.setViewVisibility(R.id.widget_action, if (allDone) View.GONE else View.VISIBLE)
        views.setViewVisibility(R.id.widget_action_soft, if (allDone) View.VISIBLE else View.GONE)
        val runRef = data.runRefId?.let { AccountRef.parse(it) }
        val actionIntent = if (runRef != null) runIntent(context, runRef) else openIntent(context)
        views.setOnClickPendingIntent(R.id.widget_action, actionIntent)
        views.setOnClickPendingIntent(R.id.widget_action_soft, actionIntent)
        views.setOnClickPendingIntent(R.id.widget_open, openIntent(context))
        return views
    }

    private fun openIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(context, RequestCodes.WIDGET_OPEN, intent, flags())
    }

    /** 只有一个待执行账号时，组件上的按钮直接拉起它的签到。 */
    private fun runIntent(context: Context, ref: AccountRef): PendingIntent {
        val intent = Intent(context, CheckInService::class.java)
            .setAction(CheckInService.ACTION_RETRY)
            .putExtra(CheckInService.EXTRA_FORCE, true)
            .putExtra(Scheduler.EXTRA_ACCOUNT, ref.id)
        return PendingIntent.getForegroundService(context, RequestCodes.widgetRun(ref), intent, flags())
    }

    private fun flags(): Int = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
}

class Widget4x1Provider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty()) return
        val views = Widgets.build(context, R.layout.widget_4x1, Widgets.read(context))
        for (id in ids) manager.updateAppWidget(id, views)
    }
}

class Widget2x2Provider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty()) return
        val views = Widgets.build(context, R.layout.widget_2x2, Widgets.read(context))
        for (id in ids) manager.updateAppWidget(id, views)
    }
}
