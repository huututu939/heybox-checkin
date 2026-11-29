package com.heybox.checkin.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.heybox.checkin.R
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.signStreak
import com.heybox.checkin.ui.MainActivity
import com.heybox.checkin.work.CheckInService
import org.json.JSONObject

/**
 * 桌面小组件。用 RemoteViews 而不是 Glance：不引新依赖，系统桌面直接托管绘制，
 * 也顺带把进程重要性往上抬一档（有 widget 的包被回收得更晚）。
 */
object Widgets {

    fun refresh(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val targets = listOf(
            Widget4x1Provider::class.java to R.layout.widget_4x1,
            Widget2x2Provider::class.java to R.layout.widget_2x2,
        )
        // 先查有哪些组件实例挂在桌面上：一个都没有就不用读历史——
        // 否则每次 resume 都白解析一遍最多 365 条 JSON
        val pending = targets.mapNotNull { (provider, layout) ->
            val ids = manager.getAppWidgetIds(ComponentName(context, provider))
            if (ids.isEmpty()) null else layout to ids
        }
        if (pending.isEmpty()) return
        // 历史只读一次：每个组件实例各解析一遍是纯浪费
        val history = SessionStore(context).history()
        for ((layout, ids) in pending) {
            val views = build(context, layout, history)
            for (id in ids) manager.updateAppWidget(id, views)
        }
    }

    fun build(context: Context, layout: Int, history: List<RunRecord> = SessionStore(context).history()): RemoteViews {
        val data = read(context, history)
        val views = RemoteViews(context.packageName, layout)
        if (layout == R.layout.widget_4x1) {
            views.setTextViewText(R.id.widget_status, data.status)
            views.setTextViewText(R.id.widget_schedule, data.schedule)
            if (data.tone != WidgetTone.NORMAL) {
                views.setTextColor(R.id.widget_status, toneColor(data.tone))
            }
        } else {
            views.setTextViewText(R.id.widget_badge, data.badge)
            if (data.tone != WidgetTone.NORMAL) {
                views.setTextColor(R.id.widget_badge, toneColor(data.tone))
            }
            views.setTextViewText(R.id.widget_delta, data.delta)
            views.setTextViewText(R.id.widget_next, data.next)
        }
        if (data.loginRequired) {
            // 登录态没了，按钮不能再拉起签到服务：改成「去登录」，点开 App。
            views.setTextViewText(R.id.widget_action, "去登录")
            views.setOnClickPendingIntent(R.id.widget_action, openIntent(context))
        } else {
            views.setOnClickPendingIntent(R.id.widget_action, runIntent(context))
        }
        views.setOnClickPendingIntent(R.id.widget_open, openIntent(context))
        return views
    }

    private fun toneColor(tone: WidgetTone): Int = when (tone) {
        WidgetTone.GOOD -> 0xFF2E7D52.toInt()
        WidgetTone.BAD -> 0xFFC2473F.toInt()
        WidgetTone.NORMAL -> 0
    }

    private fun read(context: Context, history: List<RunRecord>): WidgetData {
        val prefs = context.getSharedPreferences(SessionStore.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(SessionStore.KEY_RUN_RECORD, null)
        val record = runCatching { raw?.let { JSONObject(it) } }.getOrNull()
        val hasLogin = prefs.getString(SessionStore.KEY_HEYBOX_ID, null) != null
        val expired = prefs.getBoolean(SessionStore.KEY_EXPIRED, false)
        val enabledShares = SessionStore.SHARE_TASK_IDS
            .filter { prefs.getBoolean(SessionStore.shareTaskKey(it), false) }
            .toSet()
        return describeWidget(
            record = record,
            scheduled = prefs.getBoolean(SessionStore.KEY_SCHEDULED, false),
            nextAt = prefs.getLong(SessionStore.KEY_NEXT_TRIGGER, 0L),
            now = System.currentTimeMillis(),
            loginRequired = !hasLogin || expired,
            enabledShares = enabledShares,
            streak = signStreak(history),
        )
    }

    private fun openIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(context, 1, intent, flags())
    }

    /** 组件上的按钮直接拉起前台服务，走「立即重试」同一条路径，带 force 标记。 */
    private fun runIntent(context: Context): PendingIntent {
        val intent = Intent(context, CheckInService::class.java)
            .setAction(CheckInService.ACTION_RETRY)
            .putExtra(CheckInService.EXTRA_FORCE, true)
        return PendingIntent.getForegroundService(context, 2, intent, flags())
    }

    private fun flags(): Int = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
}

class Widget4x1Provider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty()) return
        val views = Widgets.build(context, R.layout.widget_4x1)
        for (id in ids) manager.updateAppWidget(id, views)
    }
}

class Widget2x2Provider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty()) return
        val views = Widgets.build(context, R.layout.widget_2x2)
        for (id in ids) manager.updateAppWidget(id, views)
    }
}
