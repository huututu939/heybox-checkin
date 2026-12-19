package com.heybox.checkin.data

import android.content.Context
import java.util.Locale

/**
 * 可以在设备之间搬走的偏好设置：定时窗口、分享开关、最近任务隐藏、外观，
 * 以及各平台的账号级选项（贴吧签几个吧、米游社签哪几款游戏……）。
 *
 * 刻意不含 heybox_id / pkey / 设备标识——那些换了机器本来就要重新登录，
 * 也不该出现在剪贴板里。
 *
 * 平台选项按「平台 id + 槽位」存：槽位只是个序号（0/1），不是账号身份，
 * 换机后按同样的顺序登录同一批账号就能对上。
 */
data class SharedSettings(
    val scheduled: Boolean,
    val startHour: Int,
    val endHour: Int,
    val shares: Set<String>,
    val hideFromRecents: Boolean,
    val appearance: String,
    val successNotify: Boolean = true,
    val nightQuiet: Boolean = false,
    val pushDigest: Boolean = false,
    val windowBias: String = SessionStore.WINDOW_BIAS_UNIFORM,
    /** key 是 `平台id:槽位`，例如 `bilibili:0`。 */
    val platformOptions: Map<String, PlatformOptions> = emptyMap(),
)

object SettingsExport {

    private const val HEADER = "盒签配置 v1"
    private val SHARE_IDS = listOf("1", "19", "31")
    private val APPEARANCES = setOf("auto", "light", "dark")

    /** 平台选项行的前缀：`platform.bilibili:0={...}`。 */
    internal const val PLATFORM_PREFIX = "platform."

    fun read(context: Context, store: SessionStore): SharedSettings {
        // 只导出有账号的平台：没登录的平台导过去也没地方用
        val platformStore = PlatformStore(context)
        return SharedSettings(
            scheduled = store.scheduledEnabled(),
            startHour = store.windowStart(),
            endHour = store.windowEnd(),
            shares = store.enabledShares(),
            hideFromRecents = store.hideFromRecents(),
            appearance = store.appearance(),
            successNotify = store.successNotify(),
            nightQuiet = store.nightQuiet(),
            pushDigest = store.pushDigest(),
            windowBias = store.windowBias(),
            platformOptions = platformStore.accountSummaries().associate { summary ->
                summary.ref.id to platformStore.options(summary.ref)
            },
        )
    }

    /** 纯文本、一行一项，方便微信里发给自己再从另一台机器粘贴。 */
    fun encode(settings: SharedSettings): String = buildString {
        appendLine(HEADER)
        appendLine("daily=${if (settings.scheduled) "on" else "off"}")
        appendLine("window=${hour(settings.startHour)}-${hour(settings.endHour)}")
        appendLine("windowBias=${settings.windowBias}")
        appendLine("shares=${settings.shares.sorted().joinToString(",")}")
        appendLine("hideRecent=${if (settings.hideFromRecents) "on" else "off"}")
        appendLine("successNotify=${if (settings.successNotify) "on" else "off"}")
        appendLine("nightQuiet=${if (settings.nightQuiet) "on" else "off"}")
        appendLine("pushDigest=${if (settings.pushDigest) "on" else "off"}")
        // 平台选项直接用各自的 JSON 序列化，字段增减都跟着 PlatformOptions 走
        settings.platformOptions.toSortedMap().forEach { (key, options) ->
            appendLine("$PLATFORM_PREFIX$key=${options.toJson()}")
        }
        append("appearance=${settings.appearance}")
    }

    /** 解析失败返回 null；行内容缺省时退回默认值，能导入一部分也算成功。 */
    fun decode(text: String): SharedSettings? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.firstOrNull() != HEADER) return null
        val map = lines.drop(1)
            .mapNotNull { line ->
                val index = line.indexOf('=')
                if (index <= 0) null else line.substring(0, index).trim() to line.substring(index + 1).trim()
            }
            .toMap()

        val window = map["window"]?.split('-')?.mapNotNull { it.substringBefore(':').toIntOrNull() }
        // 调度器与 UI 都支持 23:00–24:00 这种贴零点的窗口，别在导入时静默缩水
        val start = (window?.getOrNull(0) ?: 8).coerceIn(0, 23)
        val end = (window?.getOrNull(1) ?: 20).coerceIn(start + 1, 24)
        return SharedSettings(
            scheduled = map["daily"] == "on",
            startHour = start,
            endHour = end,
            shares = map["shares"].orEmpty()
                .split(',')
                .map { it.trim() }
                .filter { it in SHARE_IDS }
                .toSet(),
            hideFromRecents = map["hideRecent"] == "on",
            appearance = map["appearance"]?.takeIf { it in APPEARANCES } ?: "auto",
            successNotify = map["successNotify"] != "off",
            nightQuiet = map["nightQuiet"] == "on",
            pushDigest = map["pushDigest"] == "on",
            windowBias = map["windowBias"].takeIf { it == SessionStore.WINDOW_BIAS_EARLY }
                ?: SessionStore.WINDOW_BIAS_UNIFORM,
            platformOptions = decodePlatformOptions(map),
        )
    }

    /**
     * 把 `platform.<平台id>:<槽位>` 这些行还原成选项。
     *
     * 认不出的平台 id、越界槽位、坏掉的 JSON 都直接跳过——
     * 换了版本或手改了文本时，宁可少导入几项，也别让整段配置作废。
     *
     * 坏 JSON 一定要跳过而不是交给 [PlatformOptions.fromJson]：那个函数解析失败会
     * 返回**默认选项**，等于把用户的签几个吧、签哪几款游戏静默重置成默认值。
     */
    private fun decodePlatformOptions(map: Map<String, String>): Map<String, PlatformOptions> =
        map.entries.mapNotNull { (key, value) ->
            if (!key.startsWith(PLATFORM_PREFIX)) return@mapNotNull null
            val id = key.removePrefix(PLATFORM_PREFIX)
            val parts = id.split(':')
            if (parts.size != 2) return@mapNotNull null
            val platform = Platform.entries.firstOrNull { it.id == parts[0] } ?: return@mapNotNull null
            val slot = parts[1].toIntOrNull()?.takeIf { it in 0 until MAX_ACCOUNTS_PER_PLATFORM }
                ?: return@mapNotNull null
            // 先确认是一段能解析的 JSON 对象，再交给 fromJson 取值
            if (runCatching { org.json.JSONObject(value) }.isFailure) return@mapNotNull null
            val options = PlatformOptions.fromJson(value).migratedFor(platform)
            "${platform.id}:$slot" to options
        }.toMap()

    fun save(context: Context, store: SessionStore, settings: SharedSettings) {
        store.setScheduled(settings.scheduled)
        store.setWindow(settings.startHour, settings.endHour)
        store.setWindowBias(settings.windowBias)
        SHARE_IDS.forEach { id -> store.setShareTaskEnabled(id, id in settings.shares) }
        store.setHideFromRecents(settings.hideFromRecents)
        store.setSuccessNotify(settings.successNotify)
        store.setNightQuiet(settings.nightQuiet)
        store.setPushDigest(settings.pushDigest)
        store.setAppearance(settings.appearance)
        // 只写回本机真实存在的账号：配置里带着别的机器的槽位时不该凭空造出账号
        val platformStore = PlatformStore(context)
        platformStore.accountSummaries().forEach { summary ->
            settings.platformOptions[summary.ref.id]?.let { platformStore.setOptions(summary.ref, it) }
        }
    }

    /**
     * 时段写成 `08:00`。
     *
     * 必须显式指定 Locale：`String.format` 默认跟随系统区域，阿拉伯语等区域的
     * 数字不是 ASCII，导出后再导入会解析失败，时段被静默退回默认值。
     */
    private fun hour(value: Int): String = String.format(Locale.CHINA, "%02d:00", value)
}
