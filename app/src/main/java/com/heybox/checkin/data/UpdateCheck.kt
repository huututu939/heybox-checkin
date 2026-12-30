package com.heybox.checkin.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** 更新日志里的一条改动：[section] 是「新增 / 修复 / 优化 / 安全」，[text] 是条目正文。 */
data class NoteItem(val section: String, val text: String)

/**
 * 远端最新版本信息。
 *
 * [url] 是 Release 页面；[apkUrl]/[apkSize]/[shaUrl] 来自 Release 附件，
 * 有直链才能应用内更新；[changes] 是按分节拆好的改动条目，弹窗按条展示；
 * [notes] 是解析失败时的兜底纯文本。
 */
data class UpdateInfo(
    val tag: String,
    val url: String,
    val apkUrl: String? = null,
    val apkSize: Long? = null,
    val shaUrl: String? = null,
    val notes: String? = null,
    val changes: List<NoteItem> = emptyList(),
)

/**
 * 把「已知新版本」存进本地：进程被系统杀掉后，重新打开 App 还能接着预下载，
 * 已经下好的包也能直接提示安装，不用再等一次 6 小时的检查。
 */
internal fun UpdateInfo.encode(): String = JSONObject().apply {
    put("tag", tag)
    put("url", url)
    apkUrl?.let { put("apk_url", it) }
    apkSize?.let { put("apk_size", it) }
    shaUrl?.let { put("sha_url", it) }
    notes?.let { put("notes", it) }
    put("changes", JSONArray().apply {
        changes.forEach { item ->
            put(JSONObject().put("section", item.section).put("text", item.text))
        }
    })
}.toString()

/** [encode] 的逆过程；内容不完整或被改坏时返回 null，当作没有缓存。 */
internal fun decodeUpdateInfo(raw: String?): UpdateInfo? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        val json = JSONObject(raw)
        val tag = json.optString("tag").trim()
        if (tag.isEmpty()) return@runCatching null
        val changes = json.optJSONArray("changes")?.let { array ->
            (0 until minOf(array.length(), 20)).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val text = item.optString("text").trim()
                if (text.isEmpty()) {
                    null
                } else {
                    NoteItem(item.optString("section").trim().ifEmpty { "新增" }, text)
                }
            }
        }.orEmpty()
        UpdateInfo(
            tag = tag,
            url = json.optString("url").trim().ifEmpty { UpdateCheck.RELEASES_URL },
            apkUrl = json.optString("apk_url").trim().takeIf { it.isNotEmpty() },
            apkSize = json.optLong("apk_size", 0L).takeIf { it > 0L },
            shaUrl = json.optString("sha_url").trim().takeIf { it.isNotEmpty() },
            notes = json.optString("notes").takeIf { it.isNotEmpty() },
            changes = changes,
        )
    }.getOrNull()
}

/**
 * 版本自检：每次打开 App 查一次，外加「关于 → 检查更新」手动查；不后台轮询。
 *
 * 存在的理由：官方设备指纹 SDK 或 APP 版本一变，本程序就会在登录时主动失败，
 * 用户需要知道「不是账号的问题，是包太旧了」以及去哪里拿新包。
 */
object UpdateCheck {

    /** Releases 最新页：检查失败（墙、限流）时也让用户能手动打开。 */
    const val RELEASES_URL = "https://github.com/huututu939/heybox-checkin/releases/latest"

    /** 同一份安装包在国内的镜像页；Gitee 的接口与直链都不经过 GitHub。 */
    internal const val GITEE_RELEASES_URL = "https://gitee.com/hututu00/heybox-checkin/releases/latest"

    /**
     * 自动检查的最小间隔。
     *
     * 每 6 小时：一次检查打 3 个 GitHub API 请求（直连 + 两条镜像），
     * 一天最多 12 个，离未认证接口的 60 次/小时还很远。再密收益不大——
     * 签到工具大多一天只开一两次，回到 App 时也按这个间隔节流。
     * 手动检查不受这个限制。
     */
    const val AUTO_INTERVAL_MS = 6L * 3600 * 1000

    /** 上次没查成功时早一点再试（断网、被墙都是暂时的），但别每分钟都打。 */
    const val AUTO_RETRY_MS = 3600 * 1000L

    internal fun shouldAutoCheck(
        lastCheckedAt: Long,
        lastOk: Boolean = true,
        now: Long = System.currentTimeMillis(),
        checkedVersion: Int = 0,
        currentVersion: Int = 0,
    ): Boolean {
        // 刚覆盖安装完：旧时间戳属于上一个包，不能拿它挡住新版本的第一次检查
        if (currentVersion > 0 && checkedVersion != currentVersion) return true
        if (lastCheckedAt <= 0L) return true
        // 时钟回拨 / 改过系统时间：别把用户永久卡在「不检查」
        if (lastCheckedAt > now) return true
        return now - lastCheckedAt >= if (lastOk) AUTO_INTERVAL_MS else AUTO_RETRY_MS
    }

    private const val API =
        "https://api.github.com/repos/huututu939/heybox-checkin/releases/latest"

    /** Gitee 的 Release 接口，公开仓库可匿名读；国内直连比 GitHub 稳。 */
    private const val GITEE_API =
        "https://gitee.com/api/v5/repos/hututu00/heybox-checkin/releases/latest"

    /**
     * 更新检查的备用线路。直连 api.github.com 在国内时通时不通，
     * 而这些下载镜像只代理公开 Release，检查本身不含任何账号信息。
     */
    private val API_MIRRORS = listOf(
        "https://gh-proxy.com/",
        "https://ghproxy.net/",
    )

    /** 每个来源带自己的「Release 页面」兜底：Gitee 的接口响应里没有 html_url。 */
    private data class Source(val url: String, val page: String)

    /**
     * 并发查所有来源，取版本号最高的那条。
     *
     * 发布时先建 GitHub Release、再同步 Gitee，两边可能有几分钟不同步；
     * 「先到先用」会在这段时间里把旧版本当成最新，所以这里按版本号取最大。
     * 同版本时优先排在前面的 Gitee：下载直链在国内更快。
     */
    private val SOURCES = listOf(
        Source(GITEE_API, GITEE_RELEASES_URL),
        Source(API, RELEASES_URL),
    ) + API_MIRRORS.map { Source(it + API, RELEASES_URL) }

    suspend fun latest(): Result<UpdateInfo> = withContext(Dispatchers.IO) {
        coroutineScope {
            val results = Channel<Pair<Int, Result<UpdateInfo>>>(SOURCES.size)
            SOURCES.forEachIndexed { index, source ->
                launch {
                    // 单条 6 秒：并发后最坏也只等这么久，比串行 8+6+6 快
                    results.trySend(index to runCatching { parse(read(source.url, 6_000), source.page) })
                }
            }
            var failure: Throwable? = null
            val parsed = ArrayList<Pair<Int, UpdateInfo>>(SOURCES.size)
            repeat(SOURCES.size) {
                val (index, result) = results.receive()
                val info = result.getOrNull()
                if (info == null) {
                    failure = result.exceptionOrNull() ?: failure
                    return@repeat
                }
                parsed += index to info
            }
            pickNewest(parsed)?.let { Result.success(it) }
                ?: Result.failure(failure ?: IllegalStateException("检查更新失败"))
        }
    }

    /** 版本最高者胜；同版本时保留来源序号更小的那条（Gitee 排在 GitHub 前面）。 */
    internal fun pickNewest(items: List<Pair<Int, UpdateInfo>>): UpdateInfo? {
        var best: UpdateInfo? = null
        var bestIndex = Int.MAX_VALUE
        for ((index, info) in items) {
            val order = best?.let { compare(info.tag, it.tag) } ?: 1
            if (order > 0 || (order == 0 && index < bestIndex)) {
                best = info
                bestIndex = index
            }
        }
        return best
    }

    private fun read(url: String, timeoutMs: Int = 8_000): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            requestMethod = "GET"
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "heybox-checkin")
        }
        try {
            val code = conn.responseCode
            require(code == HttpURLConnection.HTTP_OK) { "HTTP $code" }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    internal fun parse(body: String, pageFallback: String = RELEASES_URL): UpdateInfo {
        val json = JSONObject(body)
        val tag = json.optString("tag_name").trim()
        require(tag.isNotEmpty()) { "响应里没有 tag_name" }
        val url = json.optString("html_url").trim().ifEmpty { pageFallback }
        val assets = json.optJSONArray("assets")
            ?.let { array -> (0 until array.length()).mapNotNull { array.optJSONObject(it) } }
            .orEmpty()
        fun assetUrl(predicate: (String) -> Boolean): String? = assets
            .firstOrNull { predicate(it.optString("name")) }
            ?.optString("browser_download_url")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        val apk = assets.firstOrNull { it.optString("name").endsWith(".apk", ignoreCase = true) }
        // JSON null 用 optString 读出来会是字符串 "null"，弹窗会显示成一行 null
        val body = if (json.isNull("body")) "" else json.optString("body")
        return UpdateInfo(
            tag = tag,
            url = url,
            apkUrl = apk?.optString("browser_download_url")?.trim()?.takeIf { it.isNotEmpty() },
            apkSize = apk?.optLong("size")?.takeIf { it > 0L },
            shaUrl = assetUrl { it.endsWith(".apk.sha256", ignoreCase = true) },
            notes = body.let(::summarizeNotes),
            changes = parseChanges(body),
        )
    }

    /** 只认用户关心的分节；「工程」「安装」「校验」这些不进弹窗。 */
    private val SECTIONS = setOf("新增", "优化", "修复", "安全")

    /**
     * 把 Release 正文拆成「分节 + 条目」。
     *
     * 更新日志固定按 `### 新增 / 修复 / 优化` 分条写，弹窗据此逐条显示，
     * 用户不用在弹窗里读一整段。正文没有分节（老版本日志）时返回空，
     * 由 [summarizeNotes] 兜底。
     */
    internal fun parseChanges(body: String, limit: Int = Int.MAX_VALUE): List<NoteItem> {
        val items = ArrayList<NoteItem>()
        var section: String? = null
        for (raw in body.replace("\r\n", "\n").lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("#")) {
                section = line.trimStart('#').trim().takeIf { it in SECTIONS }
                continue
            }
            val current = section ?: continue
            if (!line.startsWith("- ") && !line.startsWith("* ")) continue
            val text = line.removePrefix("- ").removePrefix("* ")
                .replace("**", "")
                .replace("`", "")
                .trim()
            if (text.isEmpty()) continue
            items += NoteItem(current, text)
            if (items.size >= limit) break
        }
        return items
    }

    /** [latest] 是否比 [current] 新。两边的 `v` 前缀、缺省段、`-beta` 后缀都能处理。 */
    internal fun isNewer(latest: String, current: String): Boolean = compare(latest, current) > 0

    internal fun compare(a: String, b: String): Int {
        val left = segments(a)
        val right = segments(b)
        for (i in 0 until maxOf(left.size, right.size)) {
            val diff = left.getOrElse(i) { 0 }.compareTo(right.getOrElse(i) { 0 })
            if (diff != 0) return diff
        }
        return 0
    }

    /**
     * 发版说明取第一段正文的第一条，给弹窗当「这版有什么」的一行预览。
     *
     * 更新日志按 `新增 / 修复 / 优化` 分条写，一条一行，所以取第一条就是最想让人看到的那条；
     * 把整段拼起来会在弹窗里堆成一面墙。完整清单去 Release 页面看。
     */
    internal fun summarizeNotes(body: String, maxChars: Int = 160): String? {
        val item = body.replace("\r\n", "\n")
            .split(Regex("\n\\s*\n"))
            // 标题行（## 盒签 vX、### 新增）对用户没有信息量
            .filter { it.isNotBlank() && !it.trimStart().startsWith("#") }
            .flatMap { paragraph -> paragraph.lineSequence() }
            .map { line ->
                line.trim().trimStart('#').trim()
                    .removePrefix("- ").removePrefix("* ").trim()
            }
            .firstOrNull { it.isNotEmpty() }
            ?.replace("**", "")
            ?.replace("`", "")
            ?: return null

        val cut = item.take(maxChars).trim()
        if (cut.isEmpty()) return null
        // 截断时补省略号，否则弹窗里像是排版坏了
        return if (item.length > maxChars) "$cut…" else cut
    }

    private fun segments(v: String): List<Int> =
        v.trim().removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }

    /**
     * 登录失败文案里出现这些词，基本就是包太旧，而不是网络或验证码的问题。
     * 要求同时带「失败」，否则「正在获取设备令牌…」这类进度文案也会被误判。
     */
    internal fun looksOutdated(message: String): Boolean =
        message.contains("失败") &&
            listOf("设备令牌", "版本", "更新程序", "更新盒签", "签名").any { message.contains(it) }
}
