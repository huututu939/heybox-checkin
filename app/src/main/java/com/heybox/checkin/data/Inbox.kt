package com.heybox.checkin.data

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.OffsetDateTime
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * 收件箱：放在 docs/inbox.json 的公告，不随 App 发版。
 *
 * 只做「拉取、缓存、已读」三件事，不执行任何远端脚本、不打开非 https 链接。
 * 格式见仓库里的 docs/inbox.json；解析失败只会退回上次缓存，不会清空公告。
 */
internal enum class InboxLevel(val key: String) {
    INFO("info"),
    IMPORTANT("important"),
    WARNING("warning");

    companion object {
        fun of(value: String?): InboxLevel = entries.firstOrNull { it.key == value } ?: INFO
    }
}

internal data class InboxMessage(
    val id: String,
    val title: String,
    val body: String,
    val publishedAt: Long,
    val level: InboxLevel = InboxLevel.INFO,
    val pinned: Boolean = false,
    val link: String? = null,
    /** 可选配图；只接受 https，正文下面按卡片宽度显示。 */
    val image: String? = null,
    val expiresAt: Long? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("body", body)
        put("published_at", publishedAt)
        put("level", level.key)
        put("pinned", pinned)
        link?.let { put("link", it) }
        image?.let { put("image", it) }
        expiresAt?.let { put("expires_at", it) }
    }

    companion object {
        fun fromJson(json: JSONObject): InboxMessage? {
            val id = json.optString("id").trim().takeIf { it.isNotEmpty() && it.length <= 64 } ?: return null
            val title = json.optString("title").trim().takeIf { it.isNotEmpty() && it.length <= 80 } ?: return null
            val body = json.optString("body").replace("\r\n", "\n").trim().take(2_000)
            // 链接只放行 https 与 mailto：前者是公告里的详情页，
            // 后者让「反馈邮箱」那条公告能直接拉起邮件 App；mailto 后必须是纯邮箱地址。
            val link = json.optString("link").trim()
                .takeIf {
                    it.length <= 300 && (
                        it.startsWith("https://") ||
                            (it.startsWith("mailto:") && sanitizeFeedbackEmail(it.removePrefix("mailto:")) != null)
                        )
                }
            val image = json.optString("image").trim()
                .takeIf { it.startsWith("https://") && it.length <= 500 }
            return InboxMessage(
                id = id,
                title = title,
                body = body,
                publishedAt = parseTime(json.opt("published_at")) ?: 0L,
                level = InboxLevel.of(json.optString("level")),
                pinned = json.optBoolean("pinned", false),
                link = link,
                image = image,
                expiresAt = parseTime(json.opt("expires_at")),
            )
        }
    }
}

internal data class InboxFeedData(
    val messages: List<InboxMessage>,
    /** 远端下发的反馈邮箱；字段缺失或格式非法时为 null。 */
    val feedbackEmail: String?,
)

internal object InboxFeed {

    /** 成功拉取后 10 分钟内不重复请求；失败 5 分钟后重试。 */
    const val CHECK_INTERVAL_MS = 10 * 60_000L
    const val RETRY_INTERVAL_MS = 5 * 60_000L

    private const val MAX_BYTES = 128 * 1024
    private const val MAX_MESSAGES = 50

    /**
     * 直连 GitHub 在国内时通时不通，所以按「新鲜度 / 可达性」排：
     * Gitee 镜像与 API 在国内最稳；API 最新但受 60 次/小时限制；
     * jsDelivr 国内通常能通但可能慢几小时；
     * raw 与下载镜像复用 [UpdateSources] 的那套线路，少维护一份列表。
     */
    private const val GITEE =
        "https://gitee.com/hututu00/heybox-checkin/raw/master/docs/inbox.json"
    private const val API =
        "https://api.github.com/repos/huututu939/heybox-checkin/contents/docs/inbox.json?ref=main"
    private const val RAW =
        "https://raw.githubusercontent.com/huututu939/heybox-checkin/main/docs/inbox.json"
    private val SOURCES = listOf(
        GITEE,
        API,
        "https://cdn.jsdelivr.net/gh/huututu939/heybox-checkin@main/docs/inbox.json",
    ) + UpdateSources.candidates(RAW)

    fun shouldCheck(
        lastCheckedAt: Long,
        lastOk: Boolean,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        if (lastCheckedAt <= 0L) return true
        if (lastCheckedAt > now) return true
        return now - lastCheckedAt >= if (lastOk) CHECK_INTERVAL_MS else RETRY_INTERVAL_MS
    }

    suspend fun fetch(sources: List<String> = SOURCES): Result<InboxFeedData> = withContext(Dispatchers.IO) {
        coroutineScope {
            // 并发探所有线路，谁先回数据用谁：串行时一个被墙的域名就要等满 12 秒，
            // 用户打开收件箱一直看到「同步中」。并发后最坏也只等最慢的一条。
            val results = Channel<Result<InboxFeedData>>(sources.size)
            sources.forEach { url ->
                launch { results.trySend(runCatching { read(url) }) }
            }
            var failure: Throwable? = null
            repeat(sources.size) {
                val result = results.receive()
                result.getOrNull()?.let {
                    return@coroutineScope Result.success(it)
                }
                failure = result.exceptionOrNull() ?: failure
            }
            Result.failure(failure ?: IllegalStateException("公告拉取失败"))
        }
    }

    private fun read(url: String): InboxFeedData {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "heybox-checkin")
            // GitHub 的 contents API 只有带 raw Accept 才直接返回文件内容
            setRequestProperty("Accept", "application/vnd.github.raw, application/json")
        }
        return try {
            val code = connection.responseCode
            require(code in 200..299) { "HTTP $code" }
            val text = connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    require(total <= MAX_BYTES) { "公告文件过大" }
                    out.write(buffer, 0, read)
                }
                out.toString("UTF-8")
            }
            parseData(text)
        } finally {
            connection.disconnect()
        }
    }

    internal fun parse(text: String, now: Long = System.currentTimeMillis()): List<InboxMessage> =
        parseData(text, now).messages

    internal fun parseData(text: String, now: Long = System.currentTimeMillis()): InboxFeedData {
        val root = JSONObject(text)
        val array = root.optJSONArray("messages") ?: throw IllegalArgumentException("缺少 messages")
        val messages = ArrayList<InboxMessage>()
        for (index in 0 until minOf(array.length(), MAX_MESSAGES)) {
            val item = array.optJSONObject(index) ?: continue
            val message = InboxMessage.fromJson(item) ?: continue
            // published_at 在未来 = 预约公告：到点之后才出现，避免提前发布。
            if (message.publishedAt > now) continue
            if (message.expiresAt != null && message.expiresAt <= now) continue
            messages += message
        }
        val sorted = sorted(messages)
        val email = sanitizeFeedbackEmail(root.optString("feedback_email"))
            ?: feedbackEmailFrom(sorted)
        return InboxFeedData(sorted, email)
    }

    /** 从收件箱公告里找反馈邮箱（旧版仓库没有顶层字段时的兼容兜底）。 */
    internal fun feedbackEmailFrom(messages: List<InboxMessage>): String? {
        val candidates = buildList {
            messages.firstOrNull { it.id == "feedback-channel" }?.link?.let { add(it) }
            messages.forEach { message -> message.link?.let { add(it) } }
        }
        return candidates.asSequence()
            .filter { it.startsWith("mailto:") }
            .mapNotNull { sanitizeFeedbackEmail(it.removePrefix("mailto:")) }
            .firstOrNull()
    }

    internal fun decodeCache(raw: String?, now: Long = System.currentTimeMillis()): List<InboxMessage> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            sorted(
                (0 until array.length()).mapNotNull { index ->
                    array.optJSONObject(index)?.let(InboxMessage::fromJson)
                        ?.takeIf { it.publishedAt <= now && (it.expiresAt == null || it.expiresAt > now) }
                },
            )
        }.getOrDefault(emptyList())
    }

    internal fun encodeCache(messages: List<InboxMessage>): String = JSONArray().apply {
        messages.forEach { put(it.toJson()) }
    }.toString()

    private fun sorted(messages: List<InboxMessage>): List<InboxMessage> =
        messages.sortedWith(compareByDescending<InboxMessage> { it.pinned }.thenByDescending { it.publishedAt })
}

/**
 * 列表里的一行摘要：正文第一段，太长截断。
 *
 * 公告正文直接贴更新日志（`### 标题` / `- 条目`）时，摘要要跳过小节标题、
 * 去掉条目符号——否则列表上只会显示一个「### 移除」。
 */
internal fun inboxPreview(message: InboxMessage, maxChars: Int = 80): String {
    val text = message.body.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { if (it.startsWith("- ")) it.removePrefix("- ") else it }
        .firstOrNull()
        .orEmpty()
    return if (text.length <= maxChars) text else text.take(maxChars - 1) + "…"
}

/** 今天 / 昨天 / 具体日期；公告列表只显示到分钟。 */
internal fun inboxTimeLabel(at: Long, now: Long = System.currentTimeMillis()): String {
    if (at <= 0L) return ""
    val target = Calendar.getInstance().apply { timeInMillis = at }
    val today = Calendar.getInstance().apply { timeInMillis = now }
    val hm = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(at))
    if (sameDay(target, today)) return "今天 $hm"
    val yesterday = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    if (sameDay(target, yesterday)) return "昨天 $hm"
    return SimpleDateFormat("M月d日", Locale.CHINA).format(Date(at))
}

private fun sameDay(a: Calendar, b: Calendar): Boolean =
    a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
        a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)

private fun parseTime(value: Any?): Long? {
    if (value == null) return null
    if (value is Number) return value.toLong().takeIf { it > 0L }
    val text = value.toString().trim()
    if (text.isEmpty()) return null
    text.toLongOrNull()?.let { return it.takeIf { millis -> millis > 0L } }
    return runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }
        .recoverCatching { Instant.parse(text).toEpochMilli() }
        .getOrNull()
}

/**
 * 校验并规整远端下发的反馈邮箱。
 *
 * 只接受纯邮箱地址（ASCII、单个 @、域名带点、无空格/引号/查询串），
 * 避免把远端内容拼进 mailto: 时注入额外参数，也避免坏数据被存进缓存。
 */
internal fun sanitizeFeedbackEmail(raw: String?): String? {
    val email = raw?.trim().orEmpty()
    if (email.length !in 6..254) return null
    if (email.any { it.code !in 33..126 }) return null
    if (email.count { it == '@' } != 1) return null
    val local = email.substringBefore('@')
    val domain = email.substringAfter('@')
    if (local.isEmpty() || local.length > 64) return null
    if (local.startsWith('.') || local.endsWith('.') || ".." in local) return null
    if (!local.all { it.isLetterOrDigit() || it in "._%+-" }) return null
    if (domain.isEmpty() || domain.length > 253) return null
    if (domain.startsWith('.') || domain.endsWith('.') || ".." in domain) return null
    val labels = domain.split('.')
    if (labels.size < 2) return null
    if (labels.any { label ->
            label.isEmpty() || label.length > 63 || label.startsWith('-') || label.endsWith('-') ||
                label.any { !it.isLetterOrDigit() && it != '-' }
        }
    ) return null
    val tld = labels.last()
    if (tld.length < 2 || tld.any { !it.isLetter() }) return null
    return email
}