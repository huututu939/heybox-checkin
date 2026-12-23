package com.heybox.checkin.data

import android.app.job.JobScheduler
import android.content.Context
import android.os.Build
import com.heybox.checkin.core.HeyboxSign
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.device.OfficialDeviceIdentity
import com.heybox.checkin.device.ShaderProvider
import com.heybox.checkin.work.Watchdog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 自检里的一条：说清「查的是什么、过没过、没过该怎么办」。 */
data class CheckItem(
    val label: String,
    val ok: Boolean,
    val detail: String,
)

/**
 * 把「某天没跑」这类问题拆成可自查的几项：登录、通知、省电、精确闹钟、定时、看门狗、
 * 设备令牌、接口连通。权限判定统一走 [PermissionState]，全部只读本地状态 + 一次匿名 GET。
 *
 * 账号相关的项一律走 [AccountRegistry]：多平台之后只看小黑盒槽位 0，
 * 会让 B 站/贴吧/米游社等账号的「登录过期」「没排上闹钟」在自检里完全隐形。
 */
suspend fun runSelfCheck(
    context: Context,
    now: Long = System.currentTimeMillis(),
    probe: suspend (AccountEntry) -> SessionProbeResult = { SessionHealth.probeAccount(context, it) },
): List<CheckItem> = withContext(Dispatchers.IO) {
    val store = SessionStore(context)
    // 先读官方 App 的真实设备身份，再 load：这样下面的令牌/签名检查看的就是实际会发出去的值
    runCatching { OfficialDeviceIdentity(context).read() }.getOrNull()
        ?.let { store.saveOfficialIdentity(it.deviceId, it.token) }
    val config = store.load()
    // 每个谓词只算一次，ok 与 detail 用同一个结果，避免两次探测结果不一致
    val notifyBlocked = PermissionState.notificationBlockedReason(context)
    val battery = PermissionState.batteryAllowed(context)
    val exact = PermissionState.exactAlarmAllowed(context)
    val scheduled = store.scheduledEnabled()
    val watchdog = watchdogScheduled(context)
    val token = !config?.session?.tokenId.isNullOrBlank()
    // 自检顺便拉一次服务端 shader 版本：这既是诊断，也是官方 App 启动时做的事。
    val shaderFetched = if (config != null) {
        runCatching { ShaderProvider(context).refresh(store) }.getOrNull()
    } else {
        null
    }
    val shader = store.shaderVersion()
    val shaderChecked = store.shaderCheckedAt() > 0
        // 所有平台的账号：登录态、排程都要按账号分别看
        val accounts = AccountRegistry.all(context)
        // 逐账号探一次登录态：多平台之后，「接口连通」不能只看小黑盒一个域名
        val health = SessionHealth.probeAll(
            accounts.filter { it.hasCredentials && !it.paused },
            now,
            probe,
        )

    buildList {
        add(summarizeAccounts(accounts))
        add(summarizeHealth(health))
        add(
            CheckItem(
                label = "通知权限",
                ok = notifyBlocked == null,
                detail = notifyBlocked ?: "已允许",
            ),
        )
        add(
            CheckItem(
                label = "忽略电池优化",
                ok = battery,
                detail = if (battery) "已忽略" else "未忽略，夜间容易被系统清理",
            ),
        )
        add(
            CheckItem(
                label = "精确闹钟",
                ok = exact,
                detail = when {
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> "系统版本无需该权限"
                    exact -> "已允许"
                    else -> "未允许，触发时间可能推迟"
                },
            ),
        )
        add(
            summarizeSchedule(accounts, scheduled, System.currentTimeMillis()) { ref ->
                AccountRegistry.nextTrigger(context, ref)
            },
        )
        add(
            CheckItem(
                label = "值守看门狗",
                ok = watchdog,
                detail = if (watchdog) "已注册" else "未注册，闹钟被清后没人补",
            ),
        )
        // 历史解析失败时原文被抢救到 run_history_broken，备份写入同时暂停：
        // 让用户在自检里看见，指引去导入备份恢复
        val corrupted = store.historyCorrupted()
        add(
            CheckItem(
                label = "签到历史",
                ok = !corrupted,
                detail = if (corrupted) {
                    "本地历史数据损坏，自动备份已暂停；到设置 → 导入备份恢复（可先导出备份留底）"
                } else {
                    "正常（${accounts.sumOf { AccountRegistry.history(context, it.ref).size }} 条记录）"
                },
            ),
        )
        // 下面两项只跟小黑盒的设备指纹有关：没有小黑盒账号时不该显示成「失败」
        val hasHeybox = accounts.any { it.platform == Platform.HEYBOX }
        if (hasHeybox) {
            add(
                CheckItem(
                    label = "设备令牌",
                    ok = token,
                    detail = when {
                        store.officialToken() != null -> "官方 App 原生令牌（同设备）"
                        token -> "网页 SDK 令牌"
                        else -> "缺少设备令牌，重新登录可修复"
                    },
                ),
            )
            add(
                CheckItem(
                    label = "签名组件",
                    ok = config == null || shaderFetched != null || shaderChecked,
                    detail = buildString {
                        append("客户端 ${HeyboxSign.APP_VERSION}/${HeyboxSign.APP_BUILD} · shader $shader")
                        if (shader != HeyboxSign.SHADER_VERSION) append("（本地兜底 ${HeyboxSign.SHADER_VERSION}）")
                        when {
                            config == null -> append(" · 未登录，无法拉取")
                            shaderFetched != null -> append(" · 已从服务端拉取")
                            shaderChecked -> append(" · 本次拉取失败，沿用上次")
                            else -> append(" · 拉取失败，使用本地 ${HeyboxSign.SHADER_VERSION}")
                        }
                    },
                ),
            )
        }
        add(summarizeHealth(health))
    }
}

/**
 * 账号总览：几个账号、几个正常、几个过期、几个暂停。
 *
 * 只有一两个账号时把平台名念出来；账号多了就只报数字，
 * 免得自检弹窗被一串名字撑开。
 */
internal fun summarizeAccounts(accounts: List<AccountEntry>): CheckItem {
    if (accounts.isEmpty()) {
        return CheckItem("登录状态", false, "还没有账号，先添加一个平台")
    }
    val expired = accounts.filter { it.expired }
    val missing = accounts.filter { !it.hasCredentials }
    val paused = accounts.filter { it.paused }
    // 直接数健康的，而不是「总数 - 各种异常」：一个既过期又缺凭据的账号会被减两次
    val healthy = accounts.count { it.hasCredentials && !it.expired }
    val who = if (accounts.size <= 3) {
        accounts.joinToString("、") { "${it.platform.label}·${it.label}" }
    } else {
        "${accounts.size} 个账号"
    }
    return CheckItem(
        label = "登录状态",
        ok = expired.isEmpty() && missing.isEmpty(),
        detail = buildString {
            append(who)
            append("：正常 $healthy")
            if (expired.isNotEmpty()) {
                append("，过期 ${expired.size}（")
                append(expired.joinToString("、") { it.platform.label })
                append("）")
            }
            if (missing.isNotEmpty()) append("，缺凭据 ${missing.size}")
            if (paused.isNotEmpty()) append("，已暂停 ${paused.size}")
        },
    )
}

/**
 * 逐平台登录态体检的总结。
 *
 * 分开说四种情况：正常、明确失效、问不到、没做探测。
 * 「问不到」不是失败：断网时把账号说成掉登录，用户会被平白要求重登。
 */
internal fun summarizeHealth(health: List<AccountHealth>): CheckItem {
    if (health.isEmpty()) return CheckItem("平台登录态", true, "没有可检查的账号")
    val expired = health.filter { it.state == HealthState.EXPIRED }
    val unknown = health.filter { it.state == HealthState.UNKNOWN }
    val expiring = health.filter { it.state == HealthState.EXPIRING }
    val unsupported = health.filter { it.state == HealthState.UNSUPPORTED }
    val ok = health.size - expired.size - unknown.size - expiring.size - unsupported.size
    fun names(list: List<AccountHealth>) = list.joinToString("、") { it.platform.label }
    return CheckItem(
        label = "平台登录态",
        ok = expired.isEmpty(),
        detail = buildString {
            append("正常 $ok")
            if (expired.isNotEmpty()) append("，登录失效 ${expired.size}（${names(expired)}）")
            if (expiring.isNotEmpty()) append("，即将到期 ${expiring.size}（${names(expiring)}）")
            if (unknown.isNotEmpty()) append("，暂时无法确认 ${unknown.size}（${names(unknown)}）")
            if (unsupported.isNotEmpty()) append("，不支持探测 ${unsupported.size}")
        },
    )
}

/**
 * 排程总览：真去看每个账号有没有排在未来的闹钟。
 *
 * 以前只读小黑盒槽位 0 的 next_trigger，第二个小黑盒账号和所有新平台都没被检查过——
 * 闹钟被 ROM 清掉时自检照样报「已排定下一次」。
 *
 * @param nextAt 取某个账号下一次触发时刻；0 表示没排上。抽成参数是为了能单测，
 *   不必造一个真的 Context。
 */
internal fun summarizeSchedule(
    accounts: List<AccountEntry>,
    scheduled: Boolean,
    now: Long,
    nextAt: (AccountRef) -> Long,
): CheckItem {
    if (!scheduled) return CheckItem("自动签到", false, "已关闭")
    if (accounts.isEmpty()) return CheckItem("自动签到", true, "已开启，还没有账号")
    // 暂停和过期的账号本来就不排程，不该算作「没排上」
    val expected = accounts.filter { !it.paused && !it.expired && it.hasCredentials }
    if (expected.isEmpty()) return CheckItem("自动签到", true, "已开启，可执行账号都已暂停或过期")
    val armed = expected.filter { nextAt(it.ref) > now }
    val broken = expected.filter { nextAt(it.ref) <= now }
    return CheckItem(
        label = "自动签到",
        ok = broken.isEmpty(),
        detail = buildString {
            append("已开启，")
            append("${armed.size}/${expected.size} 个账号已排定")
            if (broken.isNotEmpty()) {
                append("；没排上：")
                append(broken.joinToString("、") { "${it.platform.label}·${it.label}" })
                append("（打开 App 会自动重排，仍有问题查精确闹钟权限）")
            }
        },
    )
}


private fun watchdogScheduled(context: Context): Boolean {
    val jobs = (context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler)
        ?.allPendingJobs
        .orEmpty()
    return jobs.any { it.id == Watchdog.JOB_ID }
}

/** 只求「能不能连上」，不读内容；4xx 也算通，5xx 与异常算不通。 */
/** 复制到剪贴板时的文本。 */
fun selfCheckText(items: List<CheckItem>): String = buildString {
    appendLine("盒签自检")
    items.forEach { item ->
        appendLine("${if (item.ok) "✓" else "✕"} ${item.label}：${item.detail}")
    }
}