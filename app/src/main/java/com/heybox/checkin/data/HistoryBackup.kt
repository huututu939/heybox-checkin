package com.heybox.checkin.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File

/**
 * 每次执行后把历史自动备份到公共目录的 Documents/盒签/盒签备份.json。
 *
 * 为什么不做开关：备份文件不含账号凭据（那些本来就换不了机器），只有签到记录，
 * 默认开着收益远大于打扰；换机或清数据后这个文件是唯一的完整历史来源。
 *
 * Android 10+ 走 MediaStore 的 Documents 集合，应用给自己的文件不用存储权限；
 * 旧版本退回应用专属外部目录（卸载会被清，但至少留了层底）。
 */
object HistoryBackup {

    private const val DIRECTORY = "Documents/盒签"
    private const val FILE_NAME = "盒签备份.json"

    fun write(context: Context, history: List<RunRecord>) {
        val store = SessionStore(context)
        // 没内容可写时不碰备份文件：重装/清数据后第一次定时跑（多半还没登录），
        // 空历史会把设备里的完整备份抹成 0 条，恢复提示就成了空话。
        if (history.isEmpty()) return
        // 历史数据损坏待恢复时也别写：现在的 1 条会把长备份压掉
        if (store.historyCorrupted()) return
        // 用户明确说过「不用恢复」之后才允许全量覆盖；否则按天合并——
        // 只比条数不够（本机 10 天也可能比备份 8 天少 6 个旧日），合并天然不丢
        val merged = if (store.backupPrompted()) history else mergeWithBackup(context, history)
        val text = historyJson(merged)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                writeToMediaStore(context, text)
            } else {
                writeToFile(context, text)
            }
        }
    }

    /** 设备上已有备份与本机历史按天合并，同一天以本机为准（数据更新）。 */
    internal fun mergeWithBackup(context: Context, history: List<RunRecord>): List<RunRecord> =
        findBackup(context)?.let { mergeByDay(it, history) } ?: history

    /** 纯函数部分，JVM 单测用：备份里本机还没有的日子一律保留。 */
    internal fun mergeByDay(existing: List<RunRecord>, history: List<RunRecord>): List<RunRecord> {
        val byDay = existing.associateBy { dayKey(it.at) }.toMutableMap()
        history.forEach { byDay[dayKey(it.at)] = it }
        return byDay.values.sortedByDescending { it.at }.take(SessionStore.HISTORY_DAYS)
    }

    /**
     * 找设备上已有的自动备份：重装或换机后首次启动时用来提示恢复。
     * 内容校验在 [recordsFromJson]（app 标记不符 / JSON 坏掉都返回 null），不会把别的文件当备份。
     */
    fun findBackup(context: Context): List<RunRecord>? {
        val text = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                readFromMediaStore(context)
            } else {
                readFromFile(context)
            }
        }.getOrNull() ?: return null
        return recordsFromJson(text)?.takeIf { it.isNotEmpty() }
    }

    private fun readFromMediaStore(context: Context): String? {
        val resolver = context.contentResolver
        val uri = findExisting(context, MediaStore.Files.getContentUri("external")) ?: return null
        return resolver.openInputStream(uri)?.use { stream ->
            stream.readBytes().toString(Charsets.UTF_8)
        }
    }

    private fun readFromFile(context: Context): String? {
        val file = File(File(context.getExternalFilesDir(null), "backup"), FILE_NAME)
        return if (file.exists()) file.readText(Charsets.UTF_8) else null
    }

    /** 同名文件覆盖写，不每天堆一个新备份。 */
    private fun writeToMediaStore(context: Context, text: String) {
        val resolver = context.contentResolver
        val collection = MediaStore.Files.getContentUri("external")
        val existing = findExisting(context, collection)
        val uri = existing ?: resolver.insert(
            collection,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, FILE_NAME)
                put(MediaStore.MediaColumns.RELATIVE_PATH, DIRECTORY)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            },
        ) ?: return
        resolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
        }
    }

    private fun findExisting(context: Context, collection: Uri): Uri? {
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?"
        context.contentResolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID),
            selection,
            arrayOf("$DIRECTORY/", FILE_NAME),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                return ContentUris.withAppendedId(collection, cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)))
            }
        }
        return null
    }

    private fun writeToFile(context: Context, text: String) {
        val dir = File(context.getExternalFilesDir(null), "backup").apply { mkdirs() }
        File(dir, FILE_NAME).writeText(text, Charsets.UTF_8)
    }
}
