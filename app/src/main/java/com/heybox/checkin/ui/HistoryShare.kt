package com.heybox.checkin.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.heybox.checkin.data.AccountHistory
import com.heybox.checkin.data.historyCsvByAccount
import com.heybox.checkin.data.historyJsonByAccount
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 把历史写成 cacheDir/exports 下的文件，再走系统分享。
 *
 * 用分享而不是直接写公共目录：免存储权限，也能发到微信/邮件/网盘，用户自己决定去哪。
 * CSV 是人看的版本，JSON 是换机恢复用的备份，两个入口共用同一条分享链路。
 * 多平台后两份文件都覆盖全部账号：CSV 多一列「账号」，JSON 按账号分组。
 */
internal fun shareHistoryCsvByAccount(
    context: Context,
    accounts: List<AccountHistory>,
    accountTail: String? = null,
) {
    shareHistoryFile(
        context = context,
        accounts = accounts,
        accountTail = accountTail,
        filePrefix = "盒签记录",
        extension = "csv",
        mime = "text/csv",
        chooserTitle = "导出签到记录",
        subject = "盒签签到记录",
        render = ::historyCsvByAccount,
    )
}

/** JSON 备份走同一套分享：收进微信/网盘，或者直接发到电脑上。 */
internal fun shareHistoryJsonByAccount(
    context: Context,
    accounts: List<AccountHistory>,
    accountTail: String? = null,
) {
    shareHistoryFile(
        context = context,
        accounts = accounts,
        accountTail = accountTail,
        filePrefix = "盒签备份",
        extension = "json",
        mime = "application/json",
        chooserTitle = "导出备份",
        subject = "盒签签到记录备份",
        render = ::historyJsonByAccount,
    )
}

private fun shareHistoryFile(
    context: Context,
    accounts: List<AccountHistory>,
    accountTail: String?,
    filePrefix: String,
    extension: String,
    mime: String,
    chooserTitle: String,
    subject: String,
    render: (List<AccountHistory>) -> String,
) {
    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
    // 多次导出不互相覆盖
    val suffix = accountTail?.takeLast(4)?.takeIf { it.isNotEmpty() }?.let { "-$it" }.orEmpty()
    val name = "$filePrefix$suffix-${SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(Date())}.$extension"
    val file = File(dir, name)
    file.writeText(render(accounts), Charsets.UTF_8)

    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    // 部分精简 ROM / 模拟器没有注册目标 MIME，退回 text/plain 至少还能发到短信、邮件或网盘
    val type = if (context.hasSendTarget(mime)) mime else "text/plain"
    val intent = Intent(Intent.ACTION_SEND).apply {
        this.type = type
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, subject)
        // 分享面板跑在另一个进程里，只有 setClipData 才能把 URI 读权限带过去；
        // 只加 FLAG_GRANT_READ_URI_PERMISSION 时 chooser 会报 Permission Denial。
        clipData = ClipData.newRawUri(subject, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(intent, chooserTitle).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startActivityKept(context, chooser)
}

/** 诊断包走同一条系统分享；部分分享目标不认 zip 时退回通用二进制流。 */
internal fun shareDiagnosisBundle(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val type = if (context.hasSendTarget("application/zip")) "application/zip" else "application/octet-stream"
    val intent = Intent(Intent.ACTION_SEND).apply {
        this.type = type
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "盒签诊断包")
        clipData = ClipData.newRawUri("盒签诊断包", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(intent, "发送诊断包").apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startActivityKept(context, chooser)
}

/** 月报长图等图片文件走系统分享，和 CSV/JSON 一样不申请存储权限。 */
internal fun shareImage(context: Context, file: File, subject: String, chooserTitle: String) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val type = if (context.hasSendTarget("image/png")) "image/png" else "application/octet-stream"
    val intent = Intent(Intent.ACTION_SEND).apply {
        this.type = type
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, subject)
        clipData = ClipData.newRawUri(subject, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(intent, chooserTitle).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startActivityKept(context, chooser)
}

private fun Context.hasSendTarget(type: String): Boolean =
    packageManager.queryIntentActivities(
        Intent(Intent.ACTION_SEND).setType(type),
        0,
    ).isNotEmpty()
