package com.heybox.checkin.work

import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.PowerManager
import com.heybox.checkin.core.HeyboxClient
import com.heybox.checkin.core.RetryingTransport
import com.heybox.checkin.core.LoggingTransport
import com.heybox.checkin.core.SessionExpiredException
import com.heybox.checkin.core.TaskParser
import com.heybox.checkin.core.TaskRunner
import com.heybox.checkin.device.OfficialDeviceIdentity
import com.heybox.checkin.device.ShaderProvider
import com.heybox.checkin.widget.Widgets
import com.heybox.checkin.data.Failure
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.HistoryBackup
import com.heybox.checkin.data.PushMessage
import com.heybox.checkin.data.PushWebhooks
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.classifyFailure
import com.heybox.checkin.data.dayKey
import com.heybox.checkin.data.missStreak
import com.heybox.checkin.data.resultMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import kotlin.random.Random

/**
 * 前台服务承载真正的签到流程：整个流程要几十秒到两分钟（要轮询结算），
 * 放在 BroadcastReceiver 的 goAsync 里会被系统掐断，所以用 dataSync 前台服务。
 */
class CheckInService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val slot = intent?.getIntExtra(Scheduler.EXTRA_SLOT, 0) ?: 0
        val accountLabel = SessionStore(this, slot).accountAlias(slot)
        // 同一实例重复收到 start 时，不要用「准备中」覆盖正在跑的那次进度。
        startForeground(SERVICE_ID, Notifications.serviceNotification(this, accountLabel, RunState.stage.value.ifEmpty { "准备中…" }))
        val force = intent?.getBooleanExtra(EXTRA_FORCE, false) == true
        // 两个账号串行：另一个账号正在跑时，把这个账号推迟 2–5 分钟再来，
        // 既不打断别人，也不像直接 return 那样把今天的任务静默丢掉。
        if (job?.isActive == true || !RunLock.tryAcquire(slot)) {
            defer(slot)
            return START_NOT_STICKY
        }
        // 触发时刻就是本次任务的归属时刻：23:58 排的任务跨到 00:02 结束，
        // 记录、已跑标记、增量合并都要算回 23:58 那一天，不能全按结束时的时间算
        job = scope.launch { runDaily(slot, force, System.currentTimeMillis()) }
        return START_NOT_STICKY
    }

    /** 另一个账号占用执行锁：把本账号的闹钟往后挪，等那边跑完再试。 */
    private fun defer(slot: Int) {
        val at = System.currentTimeMillis() + Random.nextLong(120_000L, 300_000L)
        if (Scheduler.schedule(this, at, slot)) SessionStore(this, slot).setNextTrigger(at)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    private fun todayRun(store: SessionStore, runDay: Long): RunRecord? =
        store.loadRun()?.takeIf { Scheduler.isSameLocalDay(it.at, runDay) }

    /** 本次有真正执行：同一天多次执行时把增量累加。 */
    private fun mergeRun(store: SessionStore, fresh: RunRecord, runDay: Long): RunRecord =
        todayRun(store, runDay)?.withAnotherRun(fresh.copy(at = runDay)) ?: fresh.copy(at = runDay)

    /**
     * 失败也记一笔，记录页才能说清哪天为什么没签上。
     * 今天已经成功过就不再写入：别把一次手动重试的失败盖在成功记录上。
     */
    private fun recordFailure(store: SessionStore, message: String, kind: FailureKind, runDay: Long) {
        val today = todayRun(store, runDay)
        if (today?.signed == true) return
        val failure = RunRecord.failure(runDay, message, kind)
        store.saveRun(today?.let { failure.withBalanceOf(it) } ?: failure)
    }

    /** 本次只是发现「今天已完成」：余额按最新刷新，增量沿用今天已记录的那次。 */
    private fun mergeBalance(store: SessionStore, fresh: RunRecord, runDay: Long): RunRecord =
        todayRun(store, runDay)?.withBalanceOnly(fresh.copy(at = runDay)) ?: fresh.copy(at = runDay)

    private suspend fun runDaily(slot: Int, force: Boolean, runDay: Long) {
        val store = SessionStore(this, slot)
        // 前台服务只保证进程不被回收，不保证 CPU 不休眠。屏幕熄灭后协程里的
        // 轮询可能停住，网络也会被挂起——这正是「有些手机偶尔签不上」的常见成因。
        acquireWakeLock()
        store.setLastStage("准备中")
        RunState.start(slot, "检查今日状态…")
        val label = store.accountAlias(slot)
        AppLog.info(this, "run", "开始执行 账号=$label slot=$slot 手动=$force 归属日=${dayKey(runDay)}")
        try {
            execute(store, slot, force, runDay)
        } catch (e: CancellationException) {
            AppLog.warn(this, "run", "执行被取消 账号=$label")
            throw e
        } catch (e: Exception) {
            AppLog.error(this, "run", "执行失败 账号=$label", e)
            throw e
        } finally {
            RunLock.release()
            RunState.finish(slot)
            releaseWakeLock()
        }
    }

    private suspend fun execute(store: SessionStore, slot: Int, force: Boolean, runDay: Long) {
        // 官方 App 在同一台手机上登录时，用它的真实 device_id 和数美原生令牌。
        // 只读 device_id / x_xhh_tokenid 两列，pkey 不碰；拿不到就继续用盒签自己的。
        OfficialDeviceIdentity(this).read()?.let { store.saveOfficialIdentity(it.deviceId, it.token) }
        val config = store.load()
        if (config == null) {
            finish(store, slot, false, "还没有登录小黑盒账号，打开 App 登录一次再开启定时", runDay = runDay)
            return
        }
        // 闹钟把设备叫醒时网络可能还没恢复，先等一小会儿再发请求；
        // 直接失败会白扣一次重试预算，还要等十几分钟。
        store.setLastStage("等待网络")
        // 手动执行时用户就在屏幕前，没必要陪着等 15 秒；定时任务则多给网络一点恢复时间。
        if (!awaitNetwork(if (force) 5_000L else 15_000L)) {
            throw IOException("当前没有网络，稍后重试")
        }

        val label = store.accountAlias(slot)
        // 官方 App 启动时会拉 /account/getui/fix，_rnd 用服务端下发的 shader 版本。
        // 拿不到就继续用本地 14，不能因为这一步失败就耽误签到。
        val fetchedShader = ShaderProvider(this).refresh(store)
        val activeConfig = if (fetchedShader != null) store.load() ?: config else config
        AppLog.info(
            this,
            "run",
            "账号=$label 凭据=已加载 客户端=${activeConfig.app.version}/${activeConfig.app.build} " +
                "身份=${if (store.officialDeviceId() != null) "官方App" else "网页"} " +
                "shader=${activeConfig.app.shaderVersion}（服务端拉取=${fetchedShader ?: "失败"}）",
        )
        val runner = TaskRunner(
            // 日志层放在重试内层：每次尝试（含重试）都能在日志里看到一行
            client = HeyboxClient(activeConfig, RetryingTransport(LoggingTransport(this))),
            account = activeConfig.session.heyboxId,
            onStage = { stage ->
                val text = stageText(stage)
                store.setLastStage(text)
                RunState.stage(slot, text)
                Notifications.updateService(this, label, text)
                AppLog.info(this, "stage", "阶段=$text 账号=$label")
            },
            onLog = { text -> AppLog.info(this, "task", "$text 账号=$label") },
            enabledShares = store.enabledShares(),
        )

        try {
            // 今天已经全部完成就不重复请求：既省事，也少留一次可被统计的请求痕迹。
            val inspection = runner.inspect()
            val enabled = store.enabledShares()
            val done = inspection.signed &&
                TaskParser.SHARE_IDS.filter { it in enabled }.all { inspection.snapshot.stateOf(it) == "finish" }
            if (done) {
                store.setLastResult("今天已完成，跳过")
                store.markRanToday(dayKey(runDay))
                // 上一次可能已经签成功，只是核对超时留下 0 增量；这里把签到接口
                // 报的奖励补进记录，避免「已完成」却一直显示 H 币 +0。
                val fresh = RunRecord.from(inspection.snapshot, true).copy(
                    expDelta = inspection.sign?.exp,
                    coinDelta = inspection.sign?.totalCoin ?: 0L,
                )
                store.saveRun(mergeBalance(store, fresh, runDay))
                finish(store, slot, true, "今天已完成，跳过", runDay = runDay)
                return
            }
            val report = runner.runDaily(inspection)
            val text = buildString {
                append("经验 +${report.expDelta?.toString() ?: "?"}")
                append(" · H币 +${report.coinDelta}")
                report.batteryDelta?.let { append(" · 电池 +$it") }
                val executed = report.execution.filterValues { it == "executed" }.keys
                if (executed.isNotEmpty()) append("\n本次执行：${executed.joinToString("、") { name(it) }}")
                // 签到确认成功、接口也报了奖励，但流水没有这一笔：明确告诉用户是平台侧没记账，
                // 不是本机算错。这种情况通常是被账号级限制，继续自动签到也不会恢复。
                if (report.signUnpaid) append("\n签到奖励暂未入账（流水里还没有这笔），可稍后或到官方 App 核对")
            }
            store.setLastResult(text)
            store.markRanToday(dayKey(runDay))
            store.clearSessionExpired()
            store.saveRun(mergeRun(store, RunRecord.from(report.snapshot, true, report), runDay))
            finish(store, slot, true, text, runDay = runDay)
        } catch (e: CancellationException) {
            // 服务被系统回收 / 主动停止：把取消继续往上抛，不要报成签到失败。
            throw e
        } catch (e: SessionExpiredException) {
            val failure = classifyFailure(e)
            store.markSessionExpired()
            store.setLastResult("登录已过期：${failure.message}")
            recordFailure(store, failure.message, failure.kind, runDay)
            finish(store, slot, false, failure.message, retry = false, failure = failure, runDay = runDay)
        } catch (e: Exception) {
            val failure = classifyFailure(e)
            store.setLastResult("失败：${failure.message}")
            recordFailure(store, failure.message, failure.kind, runDay)
            // 手动点「立即重试」时不再自动重试，避免连点造成的循环；
            // 人机验证重试多少次都过不去，也直接省掉这次重试预算。
            val retry = !force && failure.kind != FailureKind.CAPTCHA
            finish(store, slot, false, failure.message, retry = retry, failure = failure, runDay = runDay)
        }
    }

    /**
     * @param retry 失败时是否用当天重试预算再试一次（10–25 分钟后），预算用完就排到明天。
     * @param failure 失败分类；连续漏签天数会把今天这次算进去，≥2 天时通知会响一声。
     * @param runDay 本次任务的归属日：跨午夜完成的任务要拿它判断「今天」还该不该跳过。
     */
    private suspend fun finish(
        store: SessionStore,
        slot: Int,
        success: Boolean,
        text: String,
        retry: Boolean = false,
        failure: Failure? = null,
        runDay: Long,
    ) {
        val label = store.accountAlias(slot)
        // 必须在 recordFailure 之后算，否则今天这次还没落库，连续天数会少一天
        val streak = if (success) 0 else missStreak(store.history())
        // 成功通知可关、夜间静音只压成功：失败与连续漏签始终要能叫到人
        val postResult = !success ||
            (store.successNotify() && !SessionStore.inQuietHours(System.currentTimeMillis()))
        if (postResult) {
            Notifications.result(
                this,
                slot = slot,
                accountLabel = label,
                success = success,
                text = text,
                hint = failure?.hint,
                streak = streak,
                kind = failure?.kind,
            )
        }
        // 任务归属日还是「今天」时才跳过今天：23:58 的任务 00:02 跑完，markRanToday 标的是
        // 昨天与新的一天都不再排主闹钟，整天只剩一个截止闹钟兜底——ROM 把它清掉就漏一天
        val skipToday = Scheduler.isSameLocalDay(runDay, System.currentTimeMillis())
        when {
            success -> {
                store.resetRetry()
                Scheduler.scheduleNext(this, slot, skipToday = skipToday)
            }
            retry && store.takeRetry() -> {
                val at = System.currentTimeMillis() + Random.nextLong(600_000L, 1_500_000L)
                val ok = Scheduler.schedule(this, at, slot)
                store.setNextTrigger(if (ok) at else 0L)
            }
            else -> Scheduler.scheduleNext(this, slot, skipToday = skipToday)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        Widgets.refresh(this)
        store.setLastStage(if (success) "完成" else "失败")
        AppLog.info(
            this,
            "result",
            "账号=$label 结果=${if (success) "成功" else "失败"} 说明=$text 连续漏签=$streak " +
                "下次排定=${store.nextTrigger()}",
        )
        // 历史刚落库，顺手把自动备份刷一遍；失败也不能影响签到流程本身
        HistoryBackup.write(this, slot, store.history())
        // 推送放最后：闹钟、小组件、备份都已经落定，墙外网络卡满 10 秒也拖不到它们。
        // finally 里 stopSelf：服务若在这一步被系统回收，也不能留着一个不走的服务
        try {
            pushAll(store, resultMessage(success, text, failure?.hint, streak, label))
        } finally {
            stopSelf()
        }
    }

    /**
     * 推送签到结果：对每个「已开启 + 配了地址」的渠道并行发一条。
     *
     * 独立于本地通知开关（成功通知/夜间静音只影响手机通知）。每个渠道各自 runCatching，
     * 任何一家失败都只当没发，绝不影响签到、排程与备份；并行是为了三家串行时最坏会多等 30 秒。
     */
    private suspend fun pushAll(store: SessionStore, message: PushMessage) {
        coroutineScope {
            PushWebhooks.all.mapNotNull { channel ->
                if (!store.pushEnabled(channel.kind)) return@mapNotNull null
                val url = store.pushUrl(channel.kind)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val secret = store.pushSecret(channel.kind).orEmpty()
                async {
                    try {
                        PushWebhooks.send(channel, url, secret, message).getOrThrow()
                        store.markPushSuccess(channel.kind)
                    } catch (e: CancellationException) {
                        // 服务被回收：别把取消当成「这家没发出去」吞掉
                        throw e
                    } catch (e: Throwable) {
                        // 单渠道失败只当没发，另外两家照常；回执留给配置页，用户能看到 token 失效
                        store.markPushFailure(
                            channel.kind,
                            e.message?.takeIf { it.isNotBlank() } ?: "发送失败",
                        )
                    }
                }
            }.awaitAll()
        }
    }

    /**
     * 拿一把有时限的 partial wake lock：签到流程含多次轮询，不能指望屏幕亮着。
     * 超时设得比正常流程长，进程被系统回收时也不会永久占着。
     */
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        runCatching {
            val manager = getSystemService(PowerManager::class.java) ?: return
            wakeLock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "盒签:签到").apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
        wakeLock = null
    }

    /** 等网络恢复；超时仍没有就按网络失败处理，交给已有的重试预算。 */
    private suspend fun awaitNetwork(timeoutMs: Long = 15_000L): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return true
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val network = manager.activeNetwork
            val caps = network?.let { manager.getNetworkCapabilities(it) }
            if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true) return true
            delay(500L)
        }
        return false
    }

    private fun stageText(stage: String): String = when {
        stage == "inspect" -> "检查今日状态…"
        stage == "sign" -> "正在签到…"
        stage == "verify" -> "核对结果…"
        stage.startsWith("share_") -> "正在做${name(stage.removePrefix("share_"))}…"
        else -> stage
    }

    private fun name(id: String): String = when (id) {
        "sign" -> "签到"
        "1" -> "分享帖子"
        "19" -> "分享游戏"
        "31" -> "分享游戏评价"
        else -> id
    }

    companion object {
        const val ACTION_RETRY = "com.heybox.checkin.RETRY"
        const val EXTRA_FORCE = "force"
        private const val SERVICE_ID = 10
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60_000L

        fun start(context: Context, slot: Int = SessionStore(context).currentSlot(), force: Boolean = false) {
            val intent = Intent(context, CheckInService::class.java)
                .putExtra(Scheduler.EXTRA_SLOT, slot)
            if (force) intent.putExtra(EXTRA_FORCE, true)
            context.startForegroundService(intent)
        }
    }
}
