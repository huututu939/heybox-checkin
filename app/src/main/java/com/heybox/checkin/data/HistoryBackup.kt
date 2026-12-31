package com.heybox.checkin.data

import android.content.ContentUris
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.util.UUID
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
 *
 * MediaStore 的一条硬规矩：Android 11 起，普通应用只能看到「自己拥有」的行。
 * 卸载重装后系统会把旧行的归属标记清掉，那些文件从此既查不到也删不掉，
 * 只能当它们不存在（设备上那份旧的完整历史就是这么变成孤儿的）。
 * 所以这里的写法是：只碰自己拥有的行，目录里始终只留自己写的那一份。
 */
object HistoryBackup {

    private const val DIRECTORY = "Documents/盒签"
    private const val FILE_NAME = "盒签备份.json"
    /** 目录里所有备份文件都以这个前缀开头，查找与清理都按它来。 */
    private const val FILE_PREFIX = "盒签备份"

    /** schema 1 旧备份的占位账号：没有 id，等槽位 0 第一次写入时认领。 */
    private const val LEGACY = ""

    /** 备份文件的内容：按账号分组的记录 + 可选的自定义配方结构（不含凭据）。 */
    internal data class BackupContent(
        val groups: Map<String, List<RunRecord>>,
        val recipes: Map<String, String> = emptyMap(),
    )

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

    /** B 站 / 贴吧 / 自定义配方的每日备份：key 用「平台:账号 id」，换机后按同一个 id 认领。 */
    fun writeAccount(context: Context, platform: Platform, accountId: String, history: List<RunRecord>) {
        if (history.isEmpty() || accountId.isBlank()) return
        val recipeYaml: String?
        if (platform == Platform.CUSTOM) {
            val account = CustomStore(context).accounts().firstOrNull { it.recipeId == accountId }
            val ref = account?.let { AccountRef(Platform.CUSTOM, it.slot) }
            // 历史损坏待恢复时别写：现在这一条会把备份里的长期记录压掉
            if (ref != null && PlatformStore(context).historyCorrupted(ref)) return
            recipeYaml = account?.yaml
        } else {
            val ref = PlatformStore(context).accounts()
                .firstOrNull { it.platform == platform && it.accountId == accountId }?.ref
            if (ref != null && PlatformStore(context).historyCorrupted(ref)) return
            recipeYaml = null
        }
        writeGroup(context, accountKey(platform, accountId), history, claimLegacy = false, recipeYaml = recipeYaml)
    }

    private fun writeGroup(
        context: Context,
        key: String,
        history: List<RunRecord>,
        claimLegacy: Boolean,
        recipeYaml: String? = null,
    ) {
        // 读不到现有备份（MediaStore 查询/读行失败、文件损坏）时不能拿空 map 覆盖：
        // 那会把备份里别的平台/账号分组和 legacy 历史一起抹掉。放弃这次写入，下次再试。
        val existing = readGroupsForWrite(context)
        if (existing == null) {
            AppLog.warn(context, "backup", "现有备份读取失败，跳过本次写入以免覆盖其它账号的备份")
            return
        }
        val groups = existing.groups.toMutableMap()
        val recipes = existing.recipes.toMutableMap()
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
        if (!recipeYaml.isNullOrBlank()) recipes[key] = recipeYaml
        writeText(context, groupsJson(groups, recipes))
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

    /** schema 2：`{app, schema:2, accounts:[{id, records:[...], recipe?}], legacy?:[...]}`。 */
    internal fun groupsJson(
        groups: Map<String, List<RunRecord>>,
        recipes: Map<String, String> = emptyMap(),
    ): String = JSONObject().apply {
        put("app", "heybox-checkin")
        put("schema", 2)
        put("exported_at", System.currentTimeMillis())
        val accounts = JSONArray()
        groups.filterKeys { it.isNotEmpty() }.toSortedMap().forEach { (id, records) ->
            accounts.put(
                JSONObject().apply {
                    put("id", id)
                    put("records", JSONArray().apply { records.forEach { put(it.toJsonObject()) } })
                    recipes[id]?.takeIf { it.isNotBlank() }?.let { put("recipe", it) }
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
    internal fun parseGroups(text: String): Map<String, List<RunRecord>> =
        parseBackupContent(text)?.groups ?: emptyMap()

    /** 与 [parseGroups] 相同，但格式不对/损坏时返回 null（写入方据此决定不要覆盖）。 */
    internal fun parseBackupContent(text: String): BackupContent? = runCatching {
        val root = JSONObject(text)
        if (root.optString("app") != "heybox-checkin") return@runCatching null
        if (root.optInt("schema", 1) >= 2) {
            val array = root.optJSONArray("accounts") ?: return@runCatching null
            val groups = mutableMapOf<String, List<RunRecord>>()
            val recipes = mutableMapOf<String, String>()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val id = item.optString("id").trim()
                if (id.isEmpty()) continue
                val records = recordsOf(item.optJSONArray("records")) ?: return@runCatching null
                groups[id] = records
                item.optString("recipe").takeIf { it.isNotBlank() && it.length <= 256 * 1024 }?.let {
                    recipes[id] = it
                }
            }
            val legacyArray = root.optJSONArray("legacy")
            val legacy = if (legacyArray != null) {
                recordsOf(legacyArray) ?: return@runCatching null
            } else {
                emptyList()
            }
            if (legacy.isNotEmpty()) groups[LEGACY] = legacy
            BackupContent(groups, recipes)
        } else {
            val records = recordsOf(root.optJSONArray("records")) ?: return@runCatching null
            BackupContent(mapOf(LEGACY to records))
        }
    }.getOrNull()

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

    /**
     * 供合并写入读取现有备份；没有备份返回空 map，读取/解析失败返回 null。
     * 只要有一份自己的备份读不出来就返回 null——后面会删掉别的备份行，不能丢内容。
     */
    private fun readGroupsForWrite(context: Context): BackupContent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val file = File(File(context.getExternalFilesDir(null), "backup"), FILE_NAME)
            if (!file.exists()) return BackupContent(emptyMap())
            val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
            return parseBackupContent(raw)
        }
        val rows = runCatching { ownedBackups(context) }.getOrNull() ?: return null
        if (rows.isEmpty()) return BackupContent(emptyMap())
        val merged = linkedMapOf<String, List<RunRecord>>()
        val recipes = linkedMapOf<String, String>()
        rows.forEach { row ->
            val text = readRow(context, row) ?: return null
            val parsed = parseBackupContent(text) ?: return null
            parsed.groups.forEach { (key, records) ->
                merged[key] = mergeByDay(merged[key].orEmpty(), records)
            }
            recipes.putAll(parsed.recipes)
        }
        return BackupContent(merged, recipes)
    }

    /** 备份文件原文；恢复提示与导入都从这里读。 */
    internal fun readRaw(context: Context): String? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            readFromMediaStore(context)
        } else {
            readFromFile(context)
        }
    }.getOrNull()

    private fun writeText(context: Context, text: String) {
        val result = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                writeToMediaStore(context, text)
            } else {
                writeToFile(context, text)
                FILE_NAME
            }
        }
        val error = result.exceptionOrNull()
        if (error != null) {
            // 备份写不进去（公共目录写不了、同名文件被占满）不会影响签到，
            // 但要留痕：诊断包里能看出来「自动备份从哪天起停了」
            AppLog.warn(context, "backup", "自动备份写入失败 ${error.javaClass.simpleName}: ${error.message}")
        } else {
            AppLog.info(context, "backup", "自动备份已写入 ${result.getOrNull()}")
        }
    }

    /**
     * 读回备份。
     *
     * 目录里可能躺着好几份自己写的备份（早年每次执行都新建一份时会攒下），
     * 这里全读一遍再按天合并，合并结果才是这份备份真正的内容。
     */
    private fun readFromMediaStore(context: Context): String? {
        val rows = ownedBackups(context)
        if (rows.isEmpty()) return null
        val merged = linkedMapOf<String, List<RunRecord>>()
        rows.forEach { row ->
            readRow(context, row)?.let { text ->
                parseGroups(text).forEach { (key, records) ->
                    merged[key] = mergeByDay(merged[key].orEmpty(), records)
                }
            }
        }
        if (merged.isEmpty()) return null
        return groupsJson(merged)
    }

    /** 读一行的内容；这行不是自己的（归属标记被清掉）就当没有。 */
    private fun readRow(context: Context, row: BackupRow): String? = runCatching {
        context.contentResolver.openInputStream(row.uri)?.use { stream ->
            stream.readBytes().toString(Charsets.UTF_8)
        }
    }.getOrNull()

    /** Android 9 及更早没有分区存储，备份放在应用专属外部目录。 */
    private fun readFromFile(context: Context): String? {
        val file = File(File(context.getExternalFilesDir(null), "backup"), FILE_NAME)
        return if (file.exists()) file.readText(Charsets.UTF_8) else null
    }

    /**
     * 写备份：覆盖自己写的那一份，写完把目录里自己写的其它几份删掉。
     *
     * 关键是别再「查不到就新建」——查不到的那些旧文件（卸载重装留下的）
     * 物理上还在，新建同名文件会撞唯一名，撞满就整个写不进去。
     */
    private fun writeToMediaStore(context: Context, text: String): String {
        val resolver = context.contentResolver
        val owned = findOwnedBackup(context)
        if (owned != null && writeRow(resolver, owned, text)) {
            deleteOtherBackups(context, owned.id)
            return owned.name
        }
        // 那一行可能刚被系统清掉了：重新建一份，别让这一次的备份白写
        val fresh = insertBackup(context, resolver)
        if (!writeRow(resolver, fresh, text)) throw IllegalStateException("无法写入备份文件")
        deleteOtherBackups(context, fresh.id)
        return fresh.name
    }

    /** 覆盖写一行；写不进去（行已被清掉）返回 false，交给上层重来。 */
    private fun writeRow(resolver: ContentResolver, row: BackupRow, text: String): Boolean = runCatching {
        val out = resolver.openOutputStream(row.uri, "wt") ?: return false
        out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        true
    }.getOrDefault(false)

    /**
     * 新建一份备份文件。
     *
     * 固定名先试：目录空的时候用户看到的就是「盒签备份.json」。
     * 撞上已存在的同名文件时（Android 12 会造唯一名副本，撞满直接失败）
     * 换带随机后缀的名字重来一次，别在唯一名的候选空间里耗着。
     */
    private fun insertBackup(context: Context, resolver: ContentResolver): BackupRow {
        insertRow(resolver, FILE_NAME)?.let { row ->
            // 系统把名字改成唯一名（带 " (1)" 后缀）说明撞上了旧文件，
            // 这一份留着不好看，删掉换成带后缀的名字
            if (row.name != FILE_NAME) {
                deleteById(context, row.id)
                insertRow(resolver, uniqueName())?.let { return it }
                throw IllegalStateException("无法创建备份文件")
            }
            return row
        }
        insertRow(resolver, uniqueName())?.let { return it }
        throw IllegalStateException("无法创建备份文件")
    }

    /** 撞名时的备用名：带随机后缀，不会跟目录里已有的文件重名。 */
    internal fun uniqueName(): String = "$FILE_PREFIX-${UUID.randomUUID().toString().take(8)}.json"

    private fun insertRow(resolver: ContentResolver, name: String): BackupRow? = runCatching {
        val uri = resolver.insert(
            MediaStore.Files.getContentUri("external"),
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.RELATIVE_PATH, DIRECTORY)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            },
        ) ?: return null
        val id = ContentUris.parseId(uri)
        // 系统可能把名字改成唯一名，名字要按实际写下去的那个算
        val actual = displayName(resolver, id) ?: name
        BackupRow(
            id = id,
            name = actual,
            modified = System.currentTimeMillis(),
        )
    }.getOrNull()

    /** 目录里自己写的备份，按写入时间从早到晚。 */
    private fun ownedBackups(context: Context): List<BackupRow> {
        val rows = queryBackups(
            context,
            "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
            arrayOf("$DIRECTORY/", "$FILE_PREFIX%"),
        )
        return rows.sortedBy { it.modified }
    }

    /** 要写的那一份：精确名优先，没有精确名就取自己写的最新一份。 */
    private fun findOwnedBackup(context: Context): BackupRow? {
        val exact = queryBackups(
            context,
            "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
            arrayOf("$DIRECTORY/", FILE_NAME),
        ).firstOrNull()
        return pickBackup(exact, ownedBackups(context))
    }

    /** 纯函数：精确名优先，否则取最新的一份。 */
    internal fun pickBackup(exact: BackupRow?, others: List<BackupRow>): BackupRow? =
        exact ?: others.maxByOrNull { it.modified }

    private fun queryBackups(context: Context, selection: String, args: Array<String>): List<BackupRow> {
        val out = mutableListOf<BackupRow>()
        context.contentResolver.query(
            MediaStore.Files.getContentUri("external"),
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.DATE_MODIFIED,
            ),
            selection,
            args,
            null,
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val modifiedIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIndex)
                out += BackupRow(
                    id = id,
                    name = cursor.getString(nameIndex) ?: FILE_NAME,
                    modified = cursor.getLong(modifiedIndex),
                )
            }
        }
        return out
    }

    private fun displayName(resolver: ContentResolver, id: Long): String? = runCatching {
        resolver.query(
            ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), id),
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    /**
     * 删掉目录里自己写的其它备份，只留刚写的那一份。
     *
     * 归属条件是双保险：MediaProvider 本来就只让应用删自己的行，
     * 但卸载重装留下的旧文件归属标记已被清空，那些行里的历史
     * 是恢复提示唯一的来源，删了就再也回不来了。
     */
    private fun deleteOtherBackups(context: Context, keepId: Long) {
        runCatching {
            context.contentResolver.delete(
                MediaStore.Files.getContentUri("external"),
                otherBackupsSelection(),
                otherBackupsArgs(context.packageName, keepId),
            )
        }
    }

    /** 清理时的选择条件：目录里、自己拥有的、备份命名的、且不是刚写的那一份。 */
    internal fun otherBackupsSelection(): String =
        "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND " +
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND " +
            "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME}=? AND " +
            "${MediaStore.MediaColumns._ID}!=?"

    internal fun otherBackupsArgs(packageName: String, keepId: Long): Array<String> =
        arrayOf("$DIRECTORY/", "$FILE_PREFIX%", packageName, keepId.toString())


    private fun deleteById(context: Context, id: Long) {
        runCatching {
            context.contentResolver.delete(
                ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), id),
                null,
                null,
            )
        }
    }

    /** MediaStore 里的一份备份文件。 */
    internal data class BackupRow(
        val id: Long,
        val name: String,
        val modified: Long,
    ) {
        val uri: Uri
            get() = ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), id)
    }

    private fun writeToFile(context: Context, text: String) {
        val dir = File(context.getExternalFilesDir(null), "backup").apply { mkdirs() }
        File(dir, FILE_NAME).writeText(text, Charsets.UTF_8)
    }
}