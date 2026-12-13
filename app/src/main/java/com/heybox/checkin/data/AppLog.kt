package com.heybox.checkin.data

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * App 内日志：用户遇到问题时抓一份发出来，比让他描述现象有用得多。
 *
 * 记什么：每个 HTTP 请求与响应（路径、状态、耗时、响应体摘要）、每个执行阶段、
 * 失败时的完整堆栈。只记 App 自己的事，不采集 logcat。
 *
 * 绝不记什么：账号凭据。手机号、pkey、token、heybox_id、签名参数一律脱敏——
 * 日志会通过微信发出去，等同于公开发布。
 *
 * 落在 filesDir（应用私有目录），不进备份、不进配置导出。保留 7 天、单个文件上限 256 KB。
 */
object AppLog {

    private const val DIR = "logs"
    private const val FILE = "heybox.log"
    private const val MAX_BYTES = 256L * 1024
    private const val KEEP_DAYS = 7

    /** 单条响应体最多留这么多字符：够看清结构，又不会把日志撑爆。 */
    private const val MAX_BODY_CHARS = 2_000

    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.CHINA)
    private val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)

    @Volatile
    private var file: File? = null

    private fun file(context: Context): File =
        file ?: synchronized(this) {
            file ?: File(File(context.filesDir, DIR), FILE).also {
                it.parentFile?.mkdirs()
                file = it
            }
        }

    /** 所有写入都从这里过一道脱敏：调用方传什么进来都不会把凭据漏出去。 */
    fun write(context: Context, level: String, tag: String, message: String) {
        val safe = redact(message)
        val line = buildString {
            append(timeFormat.format(Date()))
            append(' ')
            append(level)
            append(' ')
            append(tag)
            append(": ")
            append(safe.replace('\n', ' '))
        }
        runCatching {
            synchronized(this) {
                val target = file(context)
                target.appendText(line + "\n")
                trim(target)
            }
        }
    }

    fun info(context: Context, tag: String, message: String) = write(context, "I", tag, message)

    fun warn(context: Context, tag: String, message: String) = write(context, "W", tag, message)

    fun error(context: Context, tag: String, message: String, throwable: Throwable? = null) {
        val detail = throwable?.let {
            // 堆栈里可能有请求 URL（带签名参数），统一脱敏后再写
            " | " + it.stackTraceToString().take(MAX_BODY_CHARS)
        }.orEmpty()
        write(context, "E", tag, message + detail)
    }

    /** 整个日志文件的内容；没有日志时返回空串。 */
    fun read(context: Context): String = runCatching {
        val target = file(context)
        if (!target.exists()) "" else target.readText(Charsets.UTF_8)
    }.getOrDefault("")

    /** 日志是否为空：界面据此决定要不要显示「暂无日志」。 */
    fun isEmpty(context: Context): Boolean = read(context).isBlank()

    fun sizeBytes(context: Context): Long = runCatching { file(context).length() }.getOrDefault(0L)

    fun clear(context: Context) {
        runCatching { file(context).delete() }
        file = null
    }

    /** 超过上限就砍掉前半段：保留最近的日志才是有用的。 */
    private fun trim(target: File) {
        if (target.length() <= MAX_BYTES) return
        val lines = target.readLines(Charsets.UTF_8)
        // 按 UTF-8 字节算，中文一个字三字节，不能按字符数估
        var bytes = 0L
        var keepFrom = lines.size
        while (keepFrom > 0) {
            val lineBytes = lines[keepFrom - 1].toByteArray(Charsets.UTF_8).size + 1L
            if (bytes + lineBytes > MAX_BYTES * 8 / 10) break
            bytes += lineBytes
            keepFrom--
        }
        target.writeText(
            lines.subList(keepFrom, lines.size).joinToString("\n", postfix = "\n"),
            Charsets.UTF_8,
        )
    }

    /** 清掉过期日志：只在进程起来时顺手做一次。 */
    fun purgeOld(context: Context) {
        runCatching {
            val target = file(context)
            if (!target.exists()) return
            val cutoff = dayFormat.format(Date(System.currentTimeMillis() - KEEP_DAYS * 24 * 3600_000L))
            val lines = target.readLines(Charsets.UTF_8)
            val kept = lines.filter { line -> line.length < 10 || line.take(10) >= cutoff }
            if (kept.size < lines.size) {
                target.writeText(kept.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
            }
        }
    }

    /* ------------------------------------------------------------ 脱敏 */

    /**
     * 把凭据类字段换成占位符。
     *
     * 请求 URL 的 query 里带 hkey / nonce / _time 之类签名参数，响应体里可能带
     * pkey、token、heybox_id、手机号。这里按「键名」匹配，比按值匹配可靠：
     * 值可能变，键不会。
     */
    internal fun redact(text: String): String {
        var result = text
        // query 参数形式：pkey=xxx、heybox_id=xxx
        SECRET_QUERY_KEYS.forEach { key ->
            result = Regex("(?i)(\\b$key=)[^&\\s\"']+").replace(result) { "${it.groupValues[1]}<脱敏>" }
        }
        // JSON 字段形式："pkey":"xxx"
        SECRET_JSON_KEYS.forEach { key ->
            result = Regex("(?i)(\"\\s*$key\"\\s*:\\s*)\"[^\"]*\"").replace(result) { "${it.groupValues[1]}\"<脱敏>\"" }
        }
        // 数字形态的 id（接口里的 userid 就是纯数字）
        SECRET_NUMERIC_KEYS.forEach { key ->
            result = Regex("(?i)(\"\\s*$key\"\\s*:\\s*)\\d+").replace(result) { "${it.groupValues[1]}\"<脱敏>\"" }
        }
        // Cookie 头整体替换：pkey 与 token 都在里面
        result = Regex("(?i)(Cookie:\\s*)([^\\r\\n]*)").replace(result) { "${it.groupValues[1]}<脱敏>" }
        // 裸的 11 位手机号
        result = Regex("(?<!\\d)(1[3-9]\\d{9})(?!\\d)").replace(result, "<脱敏>")
        return result
    }

    private val SECRET_QUERY_KEYS = listOf(
        "pkey", "x_pkey", "heybox_id", "x_heybox_id", "x_xhh_tokenid",
        "hkey", "nonce", "_time", "_rnd", "imei", "device_id", "phone_num", "code",
        "login_ticket", "ticket", "stoken",
    )

    private val SECRET_JSON_KEYS = listOf(
        "pkey", "x_pkey", "heybox_id", "x_heybox_id", "x_xhh_tokenid",
        // userid 就是账号 id：小黑盒的 userid 与 heybox_id 相同
        "userid", "user_id",
        "token", "token_id", "tokenid", "hkey", "nonce", "imei", "device_id",
        "phone", "phone_num", "mobile", "code", "password",
        // 米游社的社区票据 / 扫码票据
        "stoken", "stoken_v2", "login_ticket", "ticket",
        // 其他平台的会话凭据：不少响应体里直接带这些键，按精确键名匹配会漏掉
        "access_token", "accessToken", "refresh_token", "refreshToken",
        "oauth_token", "cred", "cred_token", "cookie_token", "cookie_token_v2",
        "ltoken", "ltoken_v2", "sessdata", "bili_jct", "bduss",
        "music_u", "musickey", "unikey", "device_token", "deviceToken",
    )

    /** 这些键在接口里可能是纯数字，字符串正则盖不住。 */
    private val SECRET_NUMERIC_KEYS = listOf(
        "userid", "user_id", "heybox_id", "x_heybox_id", "imei", "device_id",
        "phone", "phone_num", "mobile",
        // 其他平台的账号 id：日志会被用户发出来，别带真实 id
        "mid", "uid", "open_uid", "stuid", "ltuid", "account_id",
    )

    /**
     * 响应体太长时截断，但保留头尾：JSON 的结构信息通常在两头。
     *
     * 先整体脱敏再截断：反过来的话截断点正好劈开某个凭据值，缺了收尾引号
     * 正则就匹配不上，密钥前缀会原样留在日志里。
     */
    internal fun summarizeBody(body: String): String {
        val safe = redact(body)
        if (safe.length <= MAX_BODY_CHARS) return safe
        val head = safe.take(MAX_BODY_CHARS * 2 / 3)
        val tail = safe.takeLast(MAX_BODY_CHARS / 3)
        return "$head\n…（已省略 ${safe.length - MAX_BODY_CHARS} 字）…\n$tail"
    }
}
