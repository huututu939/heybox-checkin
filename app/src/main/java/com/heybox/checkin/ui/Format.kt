package com.heybox.checkin.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.heybox.checkin.data.NextKindText
import com.heybox.checkin.data.RunRecord
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

internal fun describe(error: Throwable): String =
    error.message?.takeIf { it.isNotBlank() }
        ?: error.cause?.message?.takeIf { it.isNotBlank() }
        ?: error.javaClass.simpleName

/** 打开外部链接；没有可用的浏览器时用 Toast 兜底，不让调用方崩。 */
internal fun openUrl(context: Context, url: String) {
    // 跳浏览器不算「用户离开」，否则「最近任务隐藏」会把 App 的任务一起结束掉。
    MainActivity.skipHideOnLeave = true
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        .onFailure {
            MainActivity.skipHideOnLeave = false
            Toast.makeText(context, "没有可用的浏览器", Toast.LENGTH_SHORT).show()
        }
}

/**
 * 跳去系统的界面（设置页 / 文件选择器 / 分享面板 / 安装器）。
 * 「最近任务隐藏」开启时，离开瞬间任务可能被结束掉，授权页、导入回调和下载流程都会断——
 * 所以所有离开入口都要置位 skipHideOnLeave，回来 onResume 会自动复位。
 */
internal fun startActivityKept(context: Context, intent: Intent): Boolean =
    runCatching {
        MainActivity.skipHideOnLeave = true
        context.startActivity(intent)
        true
    }.onFailure {
        MainActivity.skipHideOnLeave = false
    }.isSuccess

internal fun formatTime(millis: Long): String =
    SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(millis))

/**
 * 排班时刻：同一天只写时分，跨天带上日期。
 *
 * 跨天多半是「今天的窗口已经过了，排到明天」，带上日期才不会让人以为今天还有一次。
 * 规则与小组件的 `WidgetLogic.shortTime` 一致，两处不要各写一套。
 */
internal fun formatClock(millis: Long, now: Long): String {
    val pattern = if (isSameLocalDay(millis, now)) "HH:mm" else "M/d HH:mm"
    return SimpleDateFormat(pattern, Locale.CHINA).format(Date(millis))
}

/**
 * 待执行的账号，卡片右侧写什么。
 *
 * @param nextAt 排定好的下次执行时刻；0 表示没排上（多半是精确闹钟权限被关了）。
 */
internal fun pendingTimeText(nextAt: Long, now: Long): String = when {
    nextAt <= 0L -> "未排定"
    // 该响没响：闹钟多半被系统清掉了。它紧接着会被补签，所以不说「已过期」让人空等。
    NextKindText.isExpired(nextAt, now) -> "待补"
    else -> formatClock(nextAt, now)
}

internal fun formatDay(millis: Long): String =
    SimpleDateFormat("M月d日 EEEE", Locale.CHINA).format(Date(millis))

internal fun formatMonthDay(millis: Long): String =
    SimpleDateFormat("M/d", Locale.CHINA).format(Date(millis))

internal fun hourLabel(hour: Int): String = String.format(Locale.CHINA, "%02d:00", hour)

internal fun isSameLocalDay(a: Long, b: Long): Boolean {
    val ca = Calendar.getInstance().apply { timeInMillis = a }
    val cb = Calendar.getInstance().apply { timeInMillis = b }
    return ca.get(Calendar.YEAR) == cb.get(Calendar.YEAR) &&
        ca.get(Calendar.DAY_OF_YEAR) == cb.get(Calendar.DAY_OF_YEAR)
}

/**
 * 只有同一天的快照才能当「今天」用。
 * 不这么过滤，跨天之后首页会把昨天的完成态、任务勾选和增量都当成今天的。
 */
internal fun RunRecord?.todayOrNull(now: Long): RunRecord? =
    this?.takeIf { isSameLocalDay(it.at, now) }

internal fun copyText(context: android.content.Context, label: String, text: String) {
    val manager = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
        as android.content.ClipboardManager
    manager.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
}

internal fun readClipText(context: android.content.Context): String? {
    val manager = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
        as android.content.ClipboardManager
    val clip = manager.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()?.takeIf { it.isNotBlank() }
}
