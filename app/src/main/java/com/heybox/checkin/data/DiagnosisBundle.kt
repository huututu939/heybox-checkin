package com.heybox.checkin.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 一键诊断包：环境、自检、已脱敏日志、最近 14 天记录，打成一个 zip 交给系统分享。
 *
 * 排查一个「某天没跑 / 奖励没到」的问题，原来要在关于页、日志页、记录页之间来回复制；
 * 这一个文件就够。包内不写 heybox_id、pkey、token——记录只保留状态与增量。
 */
object DiagnosisBundle {

    private const val RECENT_DAYS = 14

    suspend fun create(context: Context): File = withContext(Dispatchers.IO) {
        val checks = runSelfCheck(context)
        val generatedAt = System.currentTimeMillis()
        val environment = buildString {
            appendLine("盒签诊断包 · 生成于 ${time(generatedAt)}")
            appendLine()
            appendLine(Diagnostics.report(context))
            appendLine()
            appendLine("────── 自检 ──────")
            appendLine(selfCheckText(checks))
        }
        val notes = buildString {
            appendLine("内容说明")
            appendLine("environment.txt：版本、机型、权限、调度、上次结果与逐项自检。")
            appendLine("log.txt：App 内最近 7 天日志，写入时已按字段脱敏。")
            appendLine("recent.json：全部账号最近 $RECENT_DAYS 天的状态与增量，不含账号 ID、pkey、token。")
        }
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "盒签诊断-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINA).format(Date(generatedAt))}.zip")
        // 包内文件名保持 ASCII：zip 的 UTF-8 标记不是每个解压工具都认，
        // 在 Windows 上解出一堆乱码文件名反而不好排查。内容与说明仍是中文。
        writeZip(
            file,
            listOf(
                "README.txt" to notes,
                // 环境与自检里可能残留日志式文本，统一再过一遍脱敏
                "environment.txt" to AppLog.redact(environment),
                "log.txt" to AppLog.redact(AppLog.read(context)),
                // 记录本身只有状态与增量，理论上没有凭据；还是统一过一遍脱敏，防止
                // 平台把账号 id 写进摘要/错误文案时跟着诊断包发出去
                "recent.json" to AppLog.redact(recentRecordsJson(context, generatedAt)),
            ),
        )
        file
    }

    /** zip 写入单独抽出来：文件名与内容都能在单测里读回核对。 */
    internal fun writeZip(file: File, entries: List<Pair<String, String>>) {
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            entries.forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }

    /**
     * 全部账号最近 14 天的记录，按平台 + 槽位分组；只有状态、余额与增量，没有凭据。
     *
     * 走 [AccountRegistry] 而不是只读小黑盒：多平台之后，用户报「B 站没跑」时
     * 包里如果只有小黑盒的记录，等于什么都没提供。
     */
    internal fun recentRecordsJson(context: Context, now: Long = System.currentTimeMillis()): String {
        val accounts = AccountRegistry.all(context).map { entry ->
            BundleAccount(
                platform = entry.platform.id,
                slot = entry.slot,
                label = entry.label,
                paused = entry.paused,
                expired = entry.expired,
                records = AccountRegistry.history(context, entry.ref).take(RECENT_DAYS),
            )
        }
        return bundleRecordsJson(accounts, now)
    }

    /** 诊断包里一个账号的分组。字段刻意只留「看得出是哪个号」的最小集合。 */
    internal data class BundleAccount(
        val platform: String,
        val slot: Int,
        val label: String,
        val paused: Boolean,
        val expired: Boolean,
        val records: List<RunRecord>,
    )

    /** 纯函数部分：方便单测确认「包里有记录、但没有任何账号 ID」。 */
    internal fun bundleRecordsJson(
        accounts: List<BundleAccount>,
        now: Long = System.currentTimeMillis(),
    ): String {
        val root = JSONObject()
        root.put("exported_at", now)
        val array = JSONArray()
        accounts.forEach { account ->
            val item = JSONObject()
            item.put("platform", account.platform)
            item.put("slot", account.slot)
            item.put("alias", account.label)
            item.put("paused", account.paused)
            item.put("expired", account.expired)
            val days = JSONArray()
            account.records.forEach { days.put(it.toJsonObject()) }
            item.put("days", days)
            array.put(item)
        }
        root.put("accounts", array)
        return root.toString(2)
    }

    private fun time(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date(millis))
}