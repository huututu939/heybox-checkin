package com.heybox.checkin.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * 每次执行后把历史自动备份到公共目录的 Documents/盒签/盒签备份.json。
 *
 * 为什么不做开关：备份文件不含账号凭据（那些本来就换不了机器），只有签到记录，
 * 默认开着收益远大于打扰；换机或清数据后这个文件是唯一的完整历史来源。
 *
 * 多账号后文件升级为 schema 2：按 heybox_id 分组，两个账号的记录互不覆盖。
 * 旧版 schema 1 没有账号字段，只由槽位 0（升级前唯一的账号）认领。
 *
 * Android 10+ 走 MediaStore 的 Documents 集合，应用给自己的文件不用存储权限；
 * 旧版本退回应用专属外部目录（卸载会被清，但至少留了层底）。
 */
object HistoryBackup {

    private const val DIRECTORY = "Documents/盒签"
    private const val FILE_NAME = "盒签备份.json"

    /** schema 1 旧备份的占位账号：没有 id，等槽位 0 第一次写入时认领。 */
    private const val LEGACY = ""

    fun write(context: Context, slot: Int, history: List<RunRecord>) {
        val store = SessionStore(context, slot)
        // 没内容可写时不碰备份文件：重装/清数据后第一次定时跑（多半还没登录），
        // 空历史会把设备里的完整备份抹成 0 条，恢复提示就成了空话。
        if (history.isEmpty()) return
        // 历史数据损坏待恢复时也别写：现在的 1 条会把长备份压掉
        if (store.historyCorrupted()) return
        val heyboxId = store.accounts().firstOrNull { it.slot == slot }?.heyboxId ?: return
        writeGroup(context, accountKey(Platform.HEYBOX, heyboxId), history, slot == 0)
    }

    /** B 站 / 贴吧的每日备份：key 用「平台:账号 id」，换机后按同一个 id 认领。 */
    fun writeAccount(context: Context, platform: Platform, accountId: String, history: List<RunRecord>) {
        if (history.isEmpty() || accountId.isBlank()) return
        writeGroup(context, accountKey(platform, accountId), history, claimLegacy = false)
    }

    private fun writeGroup(
        context: Context,
        key: String,
        history: List<RunRecord>,
        claimLegacy: Boolean,
    ) {
        val groups = readGroups(context).toMutableMap()
        val legacy = if (claimLegacy) groups.remove(LEGACY).orEmpty() else emptyList()
        // v2 早期格式用裸 heyboxId 当 key：迁移到带平台前缀的新 key，别留两份
        val bareId = key.substringAfter(':', "")
        val oldBare = if (key.startsWith("heybox:") && bareId.isNotEmpty()) {
            groups.remove(bareId).orEmpty()
        } else {
            emptyList()
        }
        val mine = groups[key].orEmpty()
        var base = mergeByDay(oldBare, mine)
        if (claimLegacy) base = mergeByDay(base, legacy)
        groups[key] = mergeByDay(base, history)
        writeText(context, groupsJson(groups))
    }

    /**
     * 找设备上属于这个账号的备份：重装或换机后登录时用来提示恢复。
     * 内容校验在 [recordsOf]（app 标记不符 / JSON 坏掉都返回 null），不会把别的文件当备份。
     */
    fun findBackup(context: Context, heyboxId: String): List<RunRecord>? {
        val groups = readGroups(context)
        val exact = groups[accountKey(Platform.HEYBOX, heyboxId)] ?: groups[heyboxId]
        val legacy = groups[LEGACY]
        val records = when {
            exact != null -> exact
            // 旧版备份没有账号字段：只有槽位 0（升级前那个账号）可以认领
            legacy != null && SessionStore(context).findSlotByHeyboxId(heyboxId) == 0 -> legacy
            else -> null
        }
        return records?.takeIf { it.isNotEmpty() }
    }

    /** 纯函数部分，JVM 单测用：备份里本机还没有的日子一律保留。 */
    internal fun mergeByDay(existing: List<RunRecord>, history: List<RunRecord>): List<RunRecord> {
        val byDay = existing.associateBy { dayKey(it.at) }.toMutableMap()
        history.forEach { byDay[dayKey(it.at)] = it }
        return byDay.values.sortedByDescending { it.at }.take(SessionStore.HISTORY_DAYS)
    }

    /* ------------------------------------------------------------ 文件格式 */

    /** schema 2：`{app, schema:2, accounts:[{id, records:[...]}], legacy?:[...]}`。 */
    internal fun groupsJson(groups: Map<String, List<RunRecord>>): String = JSONObject().apply {
        put("app", "heybox-checkin")
        put("schema", 2)
        put("exported_at", System.currentTimeMillis())
        val accounts = JSONArray()
        groups.filterKeys { it.isNotEmpty() }.toSortedMap().forEach { (id, records) ->
            accounts.put(
                JSONObject().apply {
                    put("id", id)
                    put("records", JSONArray().apply { records.forEach { put(it.toJsonObject()) } })
                },
            )
        }
        put("accounts", accounts)
        // 旧版 schema 1 的记录还没被槽位 0 认领。别的账号（或槽位 1）先写备份时
        // 必须原样保留，否则这一幕之后旧历史就永久消失了。
        groups[LEGACY]?.takeIf { it.isNotEmpty() }?.let { records ->
            put("legacy", JSONArray().apply { records.forEach { put(it.toJsonObject()) } })
        }
    }.toString(2)

    /** 解析备份文件；schema 1（以及 schema 2 里暂存的 `legacy`）归到 [LEGACY]，等槽位 0 认领。 */
    internal fun parseGroups(text: String): Map<String, List<RunRecord>> = runCatching {
        val root = JSONObject(text)
        if (root.optString("app") != "heybox-checkin") return emptyMap()
        if (root.optInt("schema", 1) >= 2) {
            val array = root.optJSONArray("accounts") ?: return emptyMap()
            val groups = (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id").trim()
                if (id.isEmpty()) return@mapNotNull null
                val records = recordsOf(item.optJSONArray("records")) ?: return@mapNotNull null
                id to records
            }.toMap().toMutableMap()
            val legacy = root.optJSONArray("legacy")?.let { recordsOf(it) }.orEmpty()
            if (legacy.isNotEmpty()) groups[LEGACY] = legacy
            groups
        } else {
            val records = recordsOf(root.optJSONArray("records")) ?: return emptyMap()
            mapOf(LEGACY to records)
        }
    }.getOrDefault(emptyMap())

    private fun recordsOf(array: JSONArray?): List<RunRecord>? {
        if (array == null || array.length() > MAX_IMPORT_RECORDS) return null
        val byDay = LinkedHashMap<Int, RunRecord>()
        for (index in 0 until array.length()) {
            array.optJSONObject(index)?.let { runRecordFromJson(it, rejectFuture = true) }
                ?.let { byDay[dayKey(it.at)] = it }
        }
        return byDay.values.sortedBy { it.at }
    }

    /* ------------------------------------------------------------ 读写 */

    private fun readGroups(context: Context): Map<String, List<RunRecord>> =
        parseGroups(readRaw(context).orEmpty())

    /** 备份文件原文；恢复提示与导入都从这里读。 */
    internal fun readRaw(context: Context): String? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            readFromMediaStore(context)
        } else {
            readFromFile(context)
        }
    }.getOrNull()

    private fun writeText(context: Context, text: String) {
        val error = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                writeToMediaStore(context, text)
            } else {
                writeToFile(context, text)
            }
        }.exceptionOrNull()
        if (error != null) {
            // 备份写不进去（重装后没了公共目录的写权限、同名文件被占用）不会影响签到，
            // 但要留痕：诊断包里能看出来「自动备份从哪天起停了」
            AppLog.warn(context, "backup", "自动备份写入失败 ${error.javaClass.simpleName}: ${error.message}")
        }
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
        ) ?: throw IllegalStateException("无法创建备份文件")
        val out = resolver.openOutputStream(uri, "wt")
            ?: throw IllegalStateException("无法写入备份文件")
        out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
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