package com.heybox.checkin.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.heybox.checkin.BuildConfig
import com.heybox.checkin.data.NextKindText
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.sanitizeFeedbackEmail
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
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
            ToastCenter.show(
                context,
                if (url.startsWith("mailto:")) "没有可用的邮件应用" else "没有可用的浏览器",
                ToastKind.Error,
            )
        }
}

/**
 * 反馈邮件的链接。
 *
 * 邮箱由仓库 docs/inbox.json 下发（见 InboxFeed），不写死在 APK 里：换邮箱只改仓库。
 * 主题带上版本号，正文预填版本与机型——排查最常问的就是这两句。
 * 正文刻意不放完整诊断信息：它有几 KB，`mailto:` 编码后容易被邮件客户端截断，
 * 完整日志走「生成诊断包」单独发。
 */
internal fun feedbackMailto(email: String, device: String = deviceLabel()): String {
    val to = sanitizeFeedbackEmail(email) ?: return ""
    val body = buildString {
        append("版本：").append(BuildConfig.VERSION_NAME)
        append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
        append("机型：").append(device).append("\n\n")
        append("问题描述：\n")
    }
    return "mailto:$to" +
        "?subject=" + urlEncode("盒签 ${BuildConfig.VERSION_NAME} 反馈") +
        "&body=" + urlEncode(body)
}

/** 机型与系统版本：排查最常问的两句。 */
private fun deviceLabel(): String =
    "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} / Android ${android.os.Build.VERSION.RELEASE}"

/** 链接里的参数编码：空格用 %20 而不是 +，部分邮件客户端只认前者。 */
private fun urlEncode(value: String): String =
    java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

/**
 * 拉起邮件 App 写一封反馈。
 *
 * 手机没装邮件 App 时拉不起来，就把地址复制到剪贴板，让用户粘到别处。
 */
internal fun writeFeedbackEmail(context: Context, email: String) {
    val to = sanitizeFeedbackEmail(email) ?: return
    val ok = runCatching {
        MainActivity.skipHideOnLeave = true
        context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(feedbackMailto(to))))
    }.isSuccess
    if (!ok) {
        MainActivity.skipHideOnLeave = false
        copyToClipboard(context, to)
        ToastCenter.show(context, "没有可用的邮件应用，邮箱地址已复制", ToastKind.Error)
    }
}

/** 复制一段文字到剪贴板，并提示一句。 */
internal fun copyToClipboard(context: Context, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    manager.setPrimaryClip(ClipData.newPlainText("盒签", text))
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

/**
 * 日期格式化走 `java.time`。
 *
 * 以前用 `SimpleDateFormat`：每调一次就 new 一个，解析一遍格式还要查一次 locale。
 * 卡片状态在执行阶段跳变时会重算，一轮签到下来要调用上百次——
 * 这是 Android 上经典的「不知道为什么会卡一下」。
 *
 * `DateTimeFormatter` 是不可变的，构造一次全局复用；线程安全。
 */
private val Zone = ZoneId.systemDefault()

internal val LocalZone: ZoneId get() = Zone

internal val FmtClock: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)
internal val FmtMonthDay: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d", Locale.CHINA)
internal val FmtMonth: DateTimeFormatter = DateTimeFormatter.ofPattern("M月", Locale.CHINA)
internal val FmtWeekday: DateTimeFormatter = DateTimeFormatter.ofPattern("E", Locale.CHINA)

private val TimeFormatter = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.CHINA)
private val DayFormatter = DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.CHINA)
private val MonthDayFormatter = DateTimeFormatter.ofPattern("M/d", Locale.CHINA)
private val ClockFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)
private val ClockDateFormatter = DateTimeFormatter.ofPattern("M/d HH:mm", Locale.CHINA)

private fun localDateTime(millis: Long): LocalDateTime =
    LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), Zone)

internal fun formatTime(millis: Long): String = TimeFormatter.format(localDateTime(millis))

/**
 * 排班时刻：同一天只写时分，跨天带上日期。
 *
 * 跨天多半是「今天的窗口已经过了，排到明天」，带上日期才不会让人以为今天还有一次。
 * 规则与小组件的 `WidgetLogic.shortTime` 一致，两处不要各写一套。
 */
internal fun formatClock(millis: Long, now: Long): String =
    if (isSameLocalDay(millis, now)) {
        ClockFormatter.format(localDateTime(millis))
    } else {
        ClockDateFormatter.format(localDateTime(millis))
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

internal fun formatDay(millis: Long): String = DayFormatter.format(localDateTime(millis))

/**
 * 距到期还有几天：不足一天按 1 天算，已到期返回 0。
 *
 * 直接用「毫秒差 / 一天的毫秒数」会截成 0：还剩 12 小时会被当成「0 天后到期」
 * 甚至「已过期」。这里向上取整，界面上的「N 天后到期」才和真实有效期对得上。
 */
internal fun daysUntilExpiry(expiresAt: Long, now: Long): Int {
    val diff = expiresAt - now
    if (diff <= 0L) return 0
    return ((diff + 86_399_999L) / 86_400_000L).toInt()
}

internal fun formatMonthDay(millis: Long): String = MonthDayFormatter.format(localDateTime(millis))

internal fun hourLabel(hour: Int): String = String.format(Locale.CHINA, "%02d:00", hour)

// LocalDate.ofInstant 要 API 34，太新；atZone(ZoneId) 从 API 26 就有，用它换算。
internal fun isSameLocalDay(a: Long, b: Long): Boolean =
    Instant.ofEpochMilli(a).atZone(Zone).toLocalDate() ==
        Instant.ofEpochMilli(b).atZone(Zone).toLocalDate()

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
