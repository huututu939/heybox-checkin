package com.heybox.checkin.work

import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.heybox.checkin.core.BudgetTransport
import com.heybox.checkin.core.HeyboxClient
import com.heybox.checkin.core.LoggingTransport
import com.heybox.checkin.core.RetryingTransport
import com.heybox.checkin.core.RunBudget
import com.heybox.checkin.core.RunTimeoutException
import com.heybox.checkin.core.SessionExpiredException
import com.heybox.checkin.core.TaskParser
import com.heybox.checkin.core.TaskRunner
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.core.platform.Platforms
import com.heybox.checkin.core.platform.bilibili.BilibiliClient
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.AchievementCenter
import com.heybox.checkin.data.AchievementSignals
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.Failure
import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.HistoryBackup
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.PlatformStore
import com.heybox.checkin.data.PushDigest
import com.heybox.checkin.data.PushEntry
import com.heybox.checkin.data.PushMessage
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.TodayProgress
import com.heybox.checkin.data.classifyFailure
import com.heybox.checkin.data.canAutoRetry
import com.heybox.checkin.data.dayKey
import com.heybox.checkin.data.digestAccounts
import com.heybox.checkin.data.failureGuidance
import com.heybox.checkin.data.missStreak
import com.heybox.checkin.data.reconcileRecord
import com.heybox.checkin.data.resultMessage
import com.heybox.checkin.device.OfficialDeviceIdentity
import com.heybox.checkin.device.ShaderProvider
import com.heybox.checkin.widget.Widgets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.random.Random

/**
 * 前台服务承载真正的签到流程：整个流程要几十秒到两分钟（要轮询结算），
 * 放在 BroadcastReceiver 的 goAsync 里会被系统掐断，所以用 dataSync 前台服务。
 *
 * 小黑盒走原来的签名协议；B 站、贴吧走平台通道，凭据在 PlatformStore 里。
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
        // 汇总推送的兜底时刻到了：不跑账号，把攒着的结果推出去就停
        if (intent?.action == Scheduler.ACTION_DIGEST) {
            // 有账号正在跑：它的收尾会接着判断发不发，这里别抢，也别把进度提示刷掉；
            // 但要记下「有人要求冲刷」，等这次跑完立刻处理，不能把攒着的结果留到明天
            val busy = job?.isActive == true
            val stage = if (busy) RunState.stage.value.ifEmpty { "准备中…" } else "正在发汇总…"
            startForeground(SERVICE_ID, Notifications.serviceNotification(this, null, stage))
            if (busy) {
                SessionStore(this).requestDigestFlush()
                return START_NOT_STICKY
            }
            job = scope.launch {
                try {
                    recheckDigest()
                    // 发汇总的这几秒里可能有账号到点被排进了等待队列，顺手接着跑完
                    drainQueue()
                } finally {
                    // 汇总期间错过的当晚审计在这里补做
                    runCatching { MissedRun.checkDue(this@CheckInService) }
                    checkAchievementsSilently()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            return START_NOT_STICKY
        }
        // 当晚未执行审计：不跑账号，只核对今天有没有任何记录，然后提醒或安静退出
        if (intent?.action == Scheduler.ACTION_NIGHT_AUDIT) {
            val day = intent.getIntExtra(Scheduler.EXTRA_NIGHT_AUDIT_DAY, 0)
            val busy = job?.isActive == true
            if (busy) {
                // 有账号正在跑：不要在这里 startForeground（会把进度通知刷成审计文案），
                // 也不 stopForeground（会把进度通知撤掉）；交给正在跑的那次收尾时 checkDue 补做。
                return START_NOT_STICKY
            }
            startForeground(SERVICE_ID, Notifications.serviceNotification(this, null, "正在核对今晚执行…"))
            job = scope.launch {
                try {
                    MissedRun.checkAndNotify(this@CheckInService, day)
                } finally {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            return START_NOT_STICKY
        }
        // 从磁贴或「立即执行」快捷方式来的：把今天还没签的账号依次跑完。
        // 走的是同一套排队与执行逻辑，和 App 里的「执行 N」一致。
        if (intent?.action == ACTION_RUN_ALL) {
            val pending = AccountRegistry.pendingRefs(this)
            if (pending.isEmpty()) {
                // 今天都签完了：没什么可跑的，直接收掉
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            val busy = job?.isActive == true
            startForeground(
                SERVICE_ID,
                Notifications.serviceNotification(this, null, RunState.stage.value.ifEmpty { "准备执行…" }),
            )
            if (busy) {
                // 已经有任务在跑：全部排进队列，它跑完时 drainQueue 会把它们接上
                pending.forEach { RunLock.enqueue(it, force = true) }
                return START_NOT_STICKY
            }
            val first = pending.first()
            // 剩下的先排队：第一个跑完后由 drainQueue 接上，不用另写一遍串行循环
            pending.drop(1).forEach { RunLock.enqueue(it, force = true) }
            job = scope.launch {
                try {
                    // 队列里若已有同一个账号（上次残留），直接跑完不要再被 drainQueue 跑第二遍
                    RunLock.remove(first)
                    val acquired = RunLock.acquire(first)
                    if (acquired == null) {
                        // 锁被别的任务占着：这次也排队，等它跑完
                        RunLock.enqueue(first, force = true)
                    } else {
                        runDaily(first, force = true, System.currentTimeMillis(), acquired)
                        drainQueue()
                    }
                } finally {
                    runCatching { MissedRun.checkDue(this@CheckInService) }
                    checkAchievementsSilently()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            return START_NOT_STICKY
        }
        val ref = readRef(intent)
        val accountLabel = accountLabel(ref)
        // 同一实例重复收到 start 时，不要用「准备中」覆盖正在跑的那次进度。
        startForeground(SERVICE_ID, Notifications.serviceNotification(this, accountLabel, RunState.stage.value.ifEmpty { "准备中…" }))
        val force = intent?.getBooleanExtra(EXTRA_FORCE, false) == true
        // 多个账号串行：已经有任务在跑、或别的账号占着锁，就把这次排进等待队列，
        // 等前一个跑完再接上——既不打断别人，也不像直接 return 那样把今天的任务静默丢掉。
        if (job?.isActive == true) {
            defer(ref, force)
            return START_NOT_STICKY
        }
        // 这个账号可能还留在等待队列里（短闹钟叫醒的就是它自己）：直接启动前先摘掉，
        // 否则它跑完后 drainQueue 还会把它再取出来跑第二遍。
        RunLock.remove(ref)
        val acquired = RunLock.acquire(ref)
        if (acquired == null) {
            defer(ref, force)
            // 本实例没有任务在跑（上面的 job 不活跃），这一步排完就不会再有人来停服务：
            // 不 stop 的话前台通知会一直挂着。
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        // 触发时刻就是本次任务的归属时刻：23:58 排的任务跨到 00:02 结束，
        // 记录、已跑标记、增量合并都要算回 23:58 那一天，不能全按结束时的时间算
        job = scope.launch {
            try {
                runDaily(ref, force, System.currentTimeMillis(), acquired)
                // 队列里还有就接着跑完，不要等下一个闹钟
                drainQueue()
            } finally {
                // 忙时错过的当晚未执行审计在这里补做（执行锁已释放）
                runCatching { MissedRun.checkDue(this@CheckInService) }
                checkAchievementsSilently()
                // 等队列跑完再停服务。finish() 里停会把 drainQueue 一起取消，
                // 多账号同时到点时剩下的人只能各自绕一次短闹钟。
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /**
     * 把队列里剩下的账号依次跑完。
     *
     * 必须在同一个协程里接着跑：另起服务会撞上「本实例的 job 还活着」的判断，
     * 下一个账号又会被推回队列，转不出去了。
     */
    private suspend fun drainQueue() {
        while (true) {
            val next = RunLock.pollNextRequest() ?: return
            // 排队期间账号可能被暂停、删掉、登录过期，或用户关掉了自动签到：
            // 入队时检查过的条件要再核对一遍，不能凭旧队列继续发签到请求。
            if (!canRunQueued(next.ref, next.force)) {
                AppLog.info(this, "run", "跳过等待队列 账号=${next.ref.id} 手动=${next.force}")
                continue
            }
            // 锁可能刚被别人抢走（用户手动点了一次执行）：抢不到就放回队列，
            // 等下一个闹钟再试，不能把这个账号丢掉。
            val acquired = RunLock.acquire(next.ref)
            if (acquired == null) {
                RunLock.enqueue(next.ref, next.force)
                return
            }
            // 队首那个「过一会儿再问一次锁空没空」的短闹钟要清掉，不然会再触发一次
            Scheduler.cancelRunAlarm(this, next.ref)
            AppLog.info(this, "run", "接续等待队列 账号=${next.ref.id}")
            try {
                // force 要跟着队列一起走：手动补跑的账号失败后不该再自动排重试
                runDaily(next.ref, force = next.force, System.currentTimeMillis(), acquired)
            } catch (e: CancellationException) {
                // 服务被回收：队列里剩下的账号不能跟着消失，
                // 各自排一个短闹钟，等下次被叫醒时重新排队。
                requeueRest()
                throw e
            }
        }
    }

    /**
     * 等待队列里的账号现在还能不能跑。
     *
     * 手动执行（force）不受「每天自动签到」总开关影响；暂停、删除、无凭据、登录过期
     * 对两种来源都不该再跑。过期账号顺手把下一次排到明天，和闹钟入口的维持周期一致。
     */
    private fun canRunQueued(ref: AccountRef, force: Boolean): Boolean {
        val scheduled = SessionStore(this).scheduledEnabled()
        if (!force && !scheduled) return false
        val entry = AccountRegistry.all(this).firstOrNull { it.ref == ref } ?: return false
        if (entry.paused || !entry.hasCredentials) return false
        if (entry.expired) {
            if (!force && scheduled) Scheduler.scheduleNext(this, ref, skipToday = true)
            return false
        }
        return true
    }

    /** 执行被取消时给当前账号补一个短闹钟（只对仍有效且开着自动签到的账号）。 */
    private fun requeueCancelled(ref: AccountRef) {
        val store = SessionStore(this)
        if (!store.scheduledEnabled()) return
        val entry = AccountRegistry.all(this).firstOrNull { it.ref == ref } ?: return
        if (entry.paused || entry.expired || !entry.hasCredentials) return
        val at = System.currentTimeMillis() + Random.nextLong(60_000L, 120_000L)
        Scheduler.scheduleWithKind(this, at, ref, com.heybox.checkin.data.NextKind.DEFERRED)
    }

    /** 把队列里剩下的账号各自排一个短闹钟，等下次被叫醒时重新排队。 */
    private fun requeueRest() {
        // 自动签到关着时，短闹钟到点也会被接收器忽略：别留下一个不会再执行的时间
        if (!SessionStore(this).scheduledEnabled()) {
            RunLock.clearQueue()
            return
        }
        while (true) {
            val next = RunLock.pollNextRequest() ?: return
            if (!canRunQueued(next.ref, next.force)) continue
            val at = System.currentTimeMillis() + Random.nextLong(60_000L, 120_000L)
            Scheduler.scheduleWithKind(this, at, next.ref, com.heybox.checkin.data.NextKind.DEFERRED)
        }
    }

    /** 从 Intent 里读账号：新版带「平台:槽位」，旧闹钟只有槽位，落到小黑盒。 */
    private fun readRef(intent: Intent?): AccountRef {
        val raw = intent?.getStringExtra(Scheduler.EXTRA_ACCOUNT)
        AccountRef.parse(raw)?.let { return it }
        val slot = intent?.getIntExtra(Scheduler.EXTRA_SLOT, 0) ?: 0
        return AccountRef.heybox(slot)
    }

    /** 账号在通知里显示的名字。 */
    private fun accountLabel(ref: AccountRef): String {
        if (ref.platform == Platform.HEYBOX) {
            return SessionStore(this, ref.slot).accountAlias(ref.slot)
        }
        if (ref.platform == Platform.CUSTOM) {
            val account = com.heybox.checkin.data.CustomStore(this).account(ref)
            return account?.alias?.takeIf { it.isNotBlank() }
                ?: account?.name?.takeIf { it.isNotBlank() }
                ?: "${ref.platform.label} ${ref.slot + 1}"
        }
        return com.heybox.checkin.data.PlatformStore(this)
            .accountSummaries()
            .firstOrNull { it.ref == ref }
            ?.label
            ?: ref.platform.label
    }

    /** 另一个账号占用执行锁：把本账号排进等待队列，等前一个跑完就接上。 */
    private fun defer(ref: AccountRef, force: Boolean = false) {
        val queued = RunLock.enqueue(ref, force)
        // 自动签到开着才挂短闹钟；关着时短闹钟到点也会被接收器忽略，
        // 只会给卡片留下一个不会执行的「下次」时间。队列里的账号由当前服务 drainQueue 接续。
        if (SessionStore(this).scheduledEnabled()) {
            // 队列只在进程内：进程被杀就丢了，靠这个短闹钟把它叫醒。
            // 不是闹钟，而是「过一会儿再问一次锁空没空」。
            val at = System.currentTimeMillis() + Random.nextLong(60_000L, 120_000L)
            Scheduler.scheduleWithKind(this, at, ref, com.heybox.checkin.data.NextKind.DEFERRED)
        }
        AppLog.info(this, "run", "账号=${ref.id} 排进等待队列 新排=$queued 队列长度=${RunLock.waitingCount()}")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Android 15 起 `dataSync` 前台服务有配额：后台累计跑满 6 小时/24 小时会回调这里。
     *
     * 单次签到只跑几十秒到两分钟，正常永远撞不到；但多账号排队 + 重试 + 补签叠起来时
     * 理论上可能累积到。系统给了几秒钟的宽限，不在这段时间里 `stopSelf()` 就会抛
     * `RemoteServiceException` 把整个进程带崩——那会连带丢掉队列里还没跑的账号。
     * 所以这里主动收尾：取消协程、把队列里剩下的账号改排短闹钟，然后停服务。
     */
    override fun onTimeout(startId: Int) {
        onTimeout(startId, 0)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        AppLog.warn(this, "run", "前台服务超时被系统要求停止（fgsType=$fgsType），把队列改排短闹钟")
        runCatching { requeueRest() }
        job?.cancel()
        releaseWakeLock()
        stopSelf()
    }

    override fun onDestroy() {
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    private fun todayRun(ref: AccountRef, runDay: Long): RunRecord? =
        AccountRegistry.history(this, ref).firstOrNull { Scheduler.isSameLocalDay(it.at, runDay) }

    /**
     * 后台静默记录成就：只落解锁时刻，不弹任何东西；用户下次打开 App 由 HomeScreen 补展示。
     * 放在服务收尾的 finally 里，取消/失败也尽量跑完，且不能因为成就计算影响签到收尾。
     */
    private suspend fun checkAchievementsSilently() {
        withContext(NonCancellable + Dispatchers.IO) {
            runCatching { AchievementCenter.check(this@CheckInService) }
        }
    }

    /** 本次有真正执行：同一天多次执行时把增量累加。 */
    private fun mergeRun(ref: AccountRef, fresh: RunRecord, runDay: Long): RunRecord =
        todayRun(ref, runDay)?.withAnotherRun(fresh.copy(at = runDay)) ?: fresh.copy(at = runDay)

    /**
     * 失败也记一笔，记录页才能说清哪天为什么没签上。
     * 今天已经成功过就不再写入：别把一次手动重试的失败盖在成功记录上。
     */
    private fun recordFailure(ref: AccountRef, message: String, kind: FailureKind, runDay: Long) {
        val today = todayRun(ref, runDay)
        if (today?.signed == true) return
        val failure = RunRecord.failure(runDay, message, kind).copy(platform = ref.platform.id)
        AccountRegistry.saveRun(this, ref, today?.let { failure.withBalanceOf(it) } ?: failure)
    }

    /** 本次只是发现「今天已完成」：余额按最新刷新，增量沿用今天已记录的那次。 */
    private fun mergeBalance(ref: AccountRef, fresh: RunRecord, runDay: Long): RunRecord =
        todayRun(ref, runDay)?.withBalanceOnly(fresh.copy(at = runDay)) ?: fresh.copy(at = runDay)

    /**
     * 跑一个账号。
     *
     * @param lease 本次执行拿到的锁令牌。释放时必须交回同一个令牌：锁被抢占后
     *   （原持有者被系统冻结、租约过期被别人接管），原持有者恢复后若无条件释放，
     *   会把新持有者的锁也清掉，两个账号同时在跑。
     */
    private suspend fun runDaily(
        ref: AccountRef,
        force: Boolean,
        runDay: Long,
        lease: RunLock.Lease,
    ) {
        // 前台服务只保证进程不被回收，不保证 CPU 不休眠。屏幕熄灭后协程里的
        // 轮询可能停住，网络也会被挂起——这正是「有些手机偶尔签不上」的常见成因。
        acquireWakeLock()
        AccountRegistry.setLastResult(this, ref, "")
        RunState.start(ref, "检查今日状态…")
        // 读 prefs 理论上会失败（存储异常）；它要是抛在 try 外面，锁和运行态就永远不释放了
        val label = runCatching { accountLabel(ref) }.getOrElse { ref.platform.label }
        AppLog.info(this, "run", "开始执行 账号=$label 平台=${ref.platform.id} 手动=$force 归属日=${dayKey(runDay)}")
        // 空闲预算：被系统挂起时协程停在 delay 里出不来，没有预算就会一直挂着，
        // 连带把其它账号也堵死。卡住超过上限会在下一次网络往返时被察觉并干净退出。
        val budget = RunBudget(idleLimitMs = IDLE_LIMIT_MS)
        try {
            if (ref.platform == Platform.HEYBOX) {
                executeHeybox(ref, force, runDay, budget, lease)
            } else {
                executePlatform(ref, force, runDay, budget, lease)
            }
        } catch (e: CancellationException) {
            AppLog.warn(this, "run", "执行被取消 账号=$label")
            // 服务被系统回收/配额超时取消：当前账号既没落记录、next_trigger 也已过期，
            // 补一个短闹钟等下次叫醒重跑；账号被删/暂停/过期或关闭自动签到时不管。
            runCatching { requeueCancelled(ref) }
            throw e
        } catch (e: RunTimeoutException) {
            // 被挂起导致超时。先查一次真实状态：超时往往发生在请求已经送达之后，
            // 服务端可能已经签到了，直接判失败会让记录页凭空多一条「没签上」。
            AppLog.warn(this, "run", "执行超时 账号=$label ${budget.summary()} 步骤=${e.step}")
            val prevToday = todayRun(ref, runDay)
            val recovered = recoverFromTimeout(ref, runDay)
            if (recovered != null) {
                AchievementSignals.recordSuccess(this, ref, prevToday, force, runDay)
                finish(ref, true, recovered, runDay = runDay)
                return
            }
            val failure = classifyFailure(e)
            AccountRegistry.setLastResult(this, ref, "失败：${failure.message}")
            recordFailure(ref, failure.message, failure.kind, runDay)
            finish(ref, false, failure.message, retry = !force, failure = failure, runDay = runDay)
        } catch (e: Exception) {
            AppLog.error(this, "run", "执行失败 账号=$label", e)
            // 不能把异常抛给线程：服务会直接崩掉，既不写失败记录也不排下一次。
            // 统一转成一次失败结果，走正常的通知/重排/重试预算。
            val failure = classifyFailure(e)
            if (ref.platform == Platform.HEYBOX) {
                if (failure.kind == FailureKind.SESSION) SessionStore(this, ref.slot).markSessionExpired()
            } else if (failure.kind == FailureKind.SESSION) {
                AccountRegistry.markExpired(this, ref)
            }
            AccountRegistry.setLastResult(this, ref, "失败：${failure.message}")
            recordFailure(ref, failure.message, failure.kind, runDay)
            val retry = !force && failure.kind.canAutoRetry
            finish(ref, false, failure.message, retry = retry, failure = failure, runDay = runDay)
        } finally {
            RunLock.release(lease)
            RunState.finish(ref)
            releaseWakeLock()
        }
    }

    /**
     * 超时后回头看一眼服务端到底签上没有。
     *
     * 被冻结时停住的往往是一个已经发出去的请求——服务端那边该签的都签了，
     * 只是我们没收到响应。这时按成功记账才对，否则用户会看到「明明签到了却没记录」。
     *
     * @return 成功时给记录的一句话摘要；确认不了就返回 null，交给调用方记失败。
     */
    private suspend fun recoverFromTimeout(
        ref: AccountRef,
        runDay: Long,
    ): String? {
        if (ref.platform != Platform.HEYBOX) {
            // 新平台没有统一的「查今天签没签」接口，只能按失败记
            return null
        }
        return try {
            val store = SessionStore(this, ref.slot)
            val config = store.load() ?: return null
            // 复查也要过预算：超时本来就是进程被冻结造成的，这一次请求同样可能挂住。
            // 原来的预算已经判过超时，复用会在第一个请求前立刻再抛——这里另起一个计时，
            // 只负责兜住「复查期间又被冻结」。
            val recovery = RunBudget(idleLimitMs = IDLE_LIMIT_MS)
            val client = HeyboxClient(
                config,
                RetryingTransport(BudgetTransport(recovery, LoggingTransport(this))),
            )
            val state = TaskParser.signState(client.signStateResult())
            if (!TaskParser.signedToday(state, runDay)) return null
            val summary = "超时后确认已签到"
            store.markRanToday(dayKey(runDay))
            store.clearSessionExpired()
            val fresh = RunRecord.from(
                TaskParser.snapshot(client.tasksResult(), config.session.heyboxId, store.enabledShares()),
                true,
            )
            // 只是刷新了状态，没有真的执行任务：沿用当天已记录的增量，
            // 别把「上次执行拿到的奖励」冲成 0。
            store.saveRun(mergeBalance(ref, fresh, runDay))
            summary
        } catch (e: CancellationException) {
            // 服务被回收：取消不是「复查失败」，别让它落成一条失败记录
            throw e
        } catch (e: Exception) {
            AppLog.warn(this, "run", "超时后复查状态失败 账号=${ref.id} ${e.javaClass.simpleName}")
            null
        }
    }

    /* ------------------------------------------------------------------ 新平台 */

    private suspend fun executePlatform(
        ref: AccountRef,
        force: Boolean,
        runDay: Long,
        budget: RunBudget,
        lease: RunLock.Lease,
    ) {
        val cookies = AccountRegistry.cookies(this, ref)
        // 自定义配方可以完全不声明凭据（公开接口就能签到），此时没有 Cookie 不是未登录；
        // 就绪与否看配方声明的凭据键是否填齐。内置平台仍按有没有 Cookie 判断。
        val hasCredentials = AccountRegistry.hasCredentials(this, ref)
        if (!platformExecutionReady(ref.platform, cookies, hasCredentials)) {
            finish(
                ref,
                false,
                if (ref.platform == Platform.CUSTOM) {
                    "自定义配方或脚本凭据还没填完，打开 App 补全后再执行"
                } else {
                    "还没有登录${ref.platform.label}账号，打开 App 登录一次再开启定时"
                },
                runDay = runDay,
            )
            return
        }
        AccountRegistry.setLastResult(this, ref, "")
        if (!awaitNetwork(if (force) 5_000L else 15_000L)) {
            throw IOException("当前没有网络，稍后重试")
        }
        val label = accountLabel(ref)
        val options = AccountRegistry.options(this, ref)
        val store = PlatformStore(this)
        val skipShare = ref.platform == Platform.BILIBILI && !force && store.shareBlocked(ref)
        val result = Platforms.runDaily(
            context = this,
            platform = ref.platform,
            ref = ref,
            cookies = cookies.orEmpty(),
            options = options,
            transport = Platforms.budgetTransport(this, budget),
            skipShare = skipShare,
            onStage = { stage ->
                // 阶段回调是每次网络往返之后的天然检查点：被冻结后恢复，
                // 这里会立刻发现「已经很久没进展了」，不至于继续傻等。
                budget.check("${ref.platform.label} $stage")
                RunLock.heartbeat(lease)
                AccountRegistry.setLastStage(this, ref, stage)
                RunState.stage(ref, stage)
                Notifications.updateService(this, label, stage)
                AppLog.info(this, "stage", "阶段=$stage 账号=$label")
            },
        )
        budget.check("${ref.platform.label} 完成")
        applyPlatformResult(ref, result, force, runDay, label)
    }

    private suspend fun applyPlatformResult(
        ref: AccountRef,
        result: PlatformRunResult,
        force: Boolean,
        runDay: Long,
        label: String,
    ) {
        // 平台刷新过凭据就落盘：森空岛的 cred 只活两小时，不写回下次还得再刷一次。
        // 这次要是同时带回了到期时间，就一起写上，别让旧的那份留在存储里。
        val refreshedKeys = (result.refreshedCookies?.keys.orEmpty() + result.refreshedSecrets?.keys.orEmpty()).sorted()
        if (result.refreshedCookies != null || result.refreshedSecrets != null) {
            AccountRegistry.saveRefreshedCredentials(
                this,
                ref,
                result.refreshedCookies,
                result.refreshedSecrets,
                result.expiresAt,
            )
            AppLog.info(this, "run", "凭据已刷新 账号=$label 键=${refreshedKeys.joinToString(",")}")
        } else {
            // 凭据什么时候到期：网易云这类会话能提前几天提醒用户重新登录
            result.expiresAt?.let { at ->
                AccountRegistry.saveRefreshedCredentials(this, ref, null, null, at)
            }
        }
        // B 站分享被风控拦了：记下暂停期，接下来几天自动执行不再试；
        // 分享成功一次就说明账号恢复，把暂停清掉。
        val platformStore = PlatformStore(this)
        if (result.shareBlocked) {
            platformStore.setShareBlocked(
                ref,
                System.currentTimeMillis() + BilibiliClient.SHARE_BLOCK_DAYS * 24L * 3600_000L,
            )
            AppLog.info(this, "run", "B站分享被风控，暂停 ${BilibiliClient.SHARE_BLOCK_DAYS} 天 账号=$label")
        } else if (ref.platform == Platform.BILIBILI && result.tasks["share"] == "finish") {
            platformStore.clearShareBlocked(ref)
        }
        if (result.success) {
            // 写入新记录前先看一眼当天旧记录：手动重跑已签到的账号 / 失败后补签成功
            val prevToday = todayRun(ref, runDay)
            // 断网漏项：预算还在就在摘要里说一句，让用户知道漏掉的那部分会补回来，
            // 不用自己再点一次执行
            val partialRetry = result.networkIncomplete && partialRetryAvailable(ref)
            val summary = if (partialRetry) "${result.summary}（断网，稍后自动补跑）" else result.summary
            AccountRegistry.setLastResult(this, ref, summary)
            AccountRegistry.markRanToday(this, ref, dayKey(runDay))
            AccountRegistry.clearExpired(this, ref)
            val record = RunRecord.fromPlatform(
                at = runDay,
                platform = ref.platform,
                success = true,
                summary = summary,
                tasks = result.tasks,
                rewards = result.rewards,
                signUnpaid = result.signUnpaid,
                balance = result.balance,
            )
            // 天翼云盘/什么值得买没有流水接口，只能用签到响应里的余额快照和上一个签到日对账；
            // 有基线才下结论，没有就保持原样，避免把「读不到」误报成「没到账」。
            val audited = reconcileRecord(
                ref.platform,
                mergeRun(ref, record, runDay),
                AccountRegistry.history(this, ref),
                runDay,
            )
            AccountRegistry.saveRun(this, ref, audited)
            AchievementSignals.recordSuccess(this, ref, prevToday, force, runDay)
            finish(ref, true, summary, runDay = runDay, partialRetry = partialRetry)
            return
        }
        if (result.sessionExpired) {
            AccountRegistry.markExpired(this, ref)
            AccountRegistry.setLastResult(this, ref, "登录已过期：${result.summary}")
            recordFailure(ref, result.summary, result.errorKind ?: FailureKind.SESSION, runDay)
            finish(
                ref,
                false,
                result.summary,
                retry = false,
                failure = Failure(result.errorKind ?: FailureKind.SESSION, result.summary, "重新登录后就能继续签到"),
                runDay = runDay,
            )
            return
        }
        val kind = result.errorKind ?: FailureKind.OTHER
        AccountRegistry.setLastResult(this, ref, "失败：${result.summary}")
        recordFailure(ref, result.summary, kind, runDay)
        val retry = !force && kind.canAutoRetry
        finish(
            ref,
            false,
            result.summary,
            retry = retry,
            failure = Failure(kind, result.summary, failureGuidance(kind)),
            runDay = runDay,
        )
    }

    /* ------------------------------------------------------------------ 小黑盒 */

    private suspend fun executeHeybox(
        ref: AccountRef,
        force: Boolean,
        runDay: Long,
        budget: RunBudget,
        lease: RunLock.Lease,
    ) {
        val slot = ref.slot
        val store = SessionStore(this, slot)
        // 官方 App 在同一台手机上登录时，用它的真实 device_id 和数美原生令牌。
        // 只读 device_id / x_xhh_tokenid 两列，pkey 不碰；拿不到就继续用盒签自己的。
        OfficialDeviceIdentity(this).read()?.let { store.saveOfficialIdentity(it.deviceId, it.token) }
        val config = store.load()
        if (config == null) {
            finish(ref, false, "还没有登录小黑盒账号，打开 App 登录一次再开启定时", runDay = runDay)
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
            // 预算层在最内层：每个请求（含重试）都过它，卡死能被第一时间发现。
            // 日志层包在预算层外，日志层放在重试内层：每次尝试（含重试）都能在日志里看到一行
            client = HeyboxClient(
                activeConfig,
                RetryingTransport(BudgetTransport(budget, LoggingTransport(this))),
            ),
            account = activeConfig.session.heyboxId,
            onStage = { stage ->
                val text = stageText(stage)
                store.setLastStage(text)
                RunState.stage(ref, text)
                Notifications.updateService(this, label, text)
                RunLock.heartbeat(lease)
                AppLog.info(this, "stage", "阶段=$text 账号=$label")
            },
            onLog = { text ->
                RunLock.heartbeat(lease)
                AppLog.info(this, "task", "$text 账号=$label")
            },
            enabledShares = store.enabledShares(),
            budget = budget,
            // 跨零点的任务：签到轮询要按触发那天判断 signed_date，不然会把已签认成没签
            dayAnchorMs = runDay,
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
                store.saveRun(mergeBalance(ref, fresh, runDay))
                finish(ref, true, "今天已完成，跳过", runDay = runDay)
                return
            }
            val prevToday = todayRun(ref, runDay)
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
            store.saveRun(mergeRun(ref, RunRecord.from(report.snapshot, true, report), runDay))
            AchievementSignals.recordSuccess(this, ref, prevToday, force, runDay)
            finish(ref, true, text, runDay = runDay)
        } catch (e: CancellationException) {
            // 服务被系统回收 / 主动停止：把取消继续往上抛，不要报成签到失败。
            throw e
        } catch (e: RunTimeoutException) {
            // 超时要交给上层统一处理：那边会先回头查一次真实状态，
            // 确认服务端到底签上没有，再决定记成功还是记失败。
            throw e
        } catch (e: SessionExpiredException) {
            val failure = classifyFailure(e)
            store.markSessionExpired()
            store.setLastResult("登录已过期：${failure.message}")
            recordFailure(ref, failure.message, failure.kind, runDay)
            finish(ref, false, failure.message, retry = false, failure = failure, runDay = runDay)
        } catch (e: Exception) {
            val failure = classifyFailure(e)
            store.setLastResult("失败：${failure.message}")
            recordFailure(ref, failure.message, failure.kind, runDay)
            // 401 / 设备令牌失效也算登录过期：标记出来，别再 10 分钟一次空跑
            if (failure.kind == FailureKind.SESSION) store.markSessionExpired()
            // 手动点「立即重试」时不再自动重试，避免连点造成的循环；
            // 人机验证重试多少次都过不去，登录过期重试也没意义，都省掉预算。
            val retry = !force && failure.kind.canAutoRetry
            finish(ref, false, failure.message, retry = retry, failure = failure, runDay = runDay)
        }
    }

    /**
     * @param retry 失败时是否用当天重试预算再试一次（10–25 分钟后），预算用完就排到明天。
     * @param failure 失败分类；连续漏签天数会把今天这次算进去，≥2 天时通知会响一声。
     * @param runDay 本次任务的归属日：跨午夜完成的任务要拿它判断「今天」还该不该跳过。
     */
    private suspend fun finish(
        ref: AccountRef,
        success: Boolean,
        text: String,
        retry: Boolean = false,
        failure: Failure? = null,
        runDay: Long,
        partialRetry: Boolean = false,
    ) {
        // 执行期间账号被删掉：别再往这个槽位写记录、排闹钟，否则会污染同槽位的新账号
        if (AccountRegistry.all(this).none { it.ref == ref }) {
            AppLog.warn(this, "run", "账号已删除，丢弃本次结果 账号=${ref.id}")
            RunState.finish(ref)
            return
        }
        val label = accountLabel(ref)
        // 必须在 recordFailure 之后算，否则今天这次还没落库，连续天数会少一天
        val streak = if (success) 0 else missStreak(AccountRegistry.history(this, ref))
        // 成功通知可关、夜间静音只压成功：失败与连续漏签始终要能叫到人
        val postResult = !success ||
            (SessionStore(this).successNotify() && !SessionStore.inQuietHours(System.currentTimeMillis()))
        // 一次读取当天进度：成功汇总和下面的执行中通知都用它
        val progress = currentProgress()?.takeIf { it.total > 0 }
        // 之前失败留下的通知在成功时撤掉，别让通知栏一直劝用户「立即重试」
        if (success) Notifications.clearResult(this, ref)
        if (postResult) {
            if (success) {
                // 多账号时所有成功结果合并成一条通知，原地更新进度；单账号保持原来的奖励明细
                Notifications.successSummary(this, progress, label, text)
            } else {
                Notifications.result(
                    this,
                    ref = ref,
                    accountLabel = label,
                    success = false,
                    text = text,
                    hint = failure?.hint,
                    streak = streak,
                    kind = failure?.kind,
                )
            }
        }
        // 任务归属日还是「今天」时才跳过今天：23:58 的任务 00:02 跑完，markRanToday 标的是
        // 昨天与新的一天都不再排主闹钟，整天只剩一个截止闹钟兜底——ROM 把它清掉就漏一天
        val skipToday = Scheduler.isSameLocalDay(runDay, System.currentTimeMillis())
        // 自动签到关着时（或执行途中被关掉）不排下一次：闹钟到点也会被接收器忽略，
        // 留下 next_trigger 只会让卡片显示一个不会执行的「下次」时间，手动执行后
        // 也可能在关闭状态下重新把闹钟挂起来。
        val autoScheduled = SessionStore(this).scheduledEnabled()
        when {
            success -> {
                // 奖励对账：连续两天「签到成功但奖励没到账」时提醒一次
                RewardAuditNotifier.maybeNotify(this, ref, label)
                // 月报：每月 1 号的首个成功执行后生成本地通知/群推送（每月只做一次）
                try {
                    MonthlyReportPush.maybeAuto(this)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.warn(this, "report", "月报生成失败 ${e.javaClass.simpleName}")
                }
                if (ref.platform == Platform.HEYBOX) {
                    SessionStore(this, ref.slot).resetRetry()
                } else {
                    com.heybox.checkin.data.PlatformStore(this).resetRetry(ref)
                }
                // 断网漏项：这次算成功，但有的任务被断网打断，隔一会儿补跑一次把漏的补上。
                // 预算单独算（一天一次），用完就按正常节奏排到明天。
                when {
                    partialRetry && autoScheduled && takePartialRetry(ref) -> {
                        val at = System.currentTimeMillis() + Random.nextLong(600_000L, 1_500_000L)
                        Scheduler.scheduleWithKind(this, at, ref, com.heybox.checkin.data.NextKind.RETRY)
                        AppLog.info(this, "schedule", "断网漏项，稍后补跑 账号=${ref.id} 时间=$at")
                    }
                    autoScheduled -> Scheduler.scheduleNext(this, ref, skipToday = skipToday)
                    else -> Scheduler.cancel(this, ref)
                }
            }
            retry && autoScheduled && takeRetry(ref) -> {
                val at = System.currentTimeMillis() + Random.nextLong(600_000L, 1_500_000L)
                Scheduler.scheduleWithKind(this, at, ref, com.heybox.checkin.data.NextKind.RETRY)
            }
            else -> {
                if (autoScheduled) {
                    Scheduler.scheduleNext(this, ref, skipToday = skipToday)
                } else {
                    Scheduler.cancel(this, ref)
                }
            }
        }
        // 这里不停前台：队列里可能还有别的账号要跑，推送也还在后面。
        // 提前 stopForeground 会让服务退回后台态，系统随时可能把它收掉：
        // 12-14 的日志里就是这么丢掉了一次推送，还留下一条「执行被取消」。
        // 真正停服务统一放在队列跑完之后的 finally 里。
        Widgets.refresh(this)
        // 磁贴画在系统面板里，App 不在前台它不会自己变；执行完一个账号就让它重画一次
        CheckInTileService.requestRefresh(this)
        // 通知里带上当天进度：一个账号结束时重算一次，够准也不至于每个阶段都去翻记录
        progress?.let { progress ->
            Notifications.updateService(
                this,
                null,
                "今天已完成 ${progress.done}/${progress.total}",
                progress,
            )
        }
        AccountRegistry.setLastStage(this, ref, if (success) "完成" else "失败")
        if (ref.platform != Platform.HEYBOX) {
            AccountRegistry.setLastResult(this, ref, if (success) "完成" else "失败")
        }
        AppLog.info(
            this,
            "result",
            "账号=$label 结果=${if (success) "成功" else "失败"} 说明=$text 连续漏签=$streak " +
                "下次排定=${AccountRegistry.nextTrigger(this, ref)}",
        )
        // 每个账号的历史都写进自动备份：备份按「平台:账号 id」分组，换机后能各认各的
        if (ref.platform == Platform.HEYBOX) {
            HistoryBackup.write(this, ref.slot, AccountRegistry.history(this, ref))
        } else {
            val accountId = AccountRegistry.identity(this, ref)
            if (accountId != null) {
                HistoryBackup.writeAccount(this, ref.platform, accountId, AccountRegistry.history(this, ref))
            }
        }
        // 推送放最后：闹钟、小组件、备份都已经落定，墙外网络卡满 10 秒也拖不到它们。
        // 服务不在这里停：队列里可能还有别的账号要跑，停服务会把接续循环一起取消。
        val store = SessionStore(this)
        if (store.pushDigest()) {
            holdForDigest(
                PushEntry(
                    id = ref.id,
                    at = System.currentTimeMillis(),
                    // 任务归属日：23:58 排的任务 00:02 完成，不能并进次日的汇总
                    runDay = dayKey(runDay),
                    label = label,
                    success = success,
                    text = text,
                    hint = failure?.hint,
                    streak = streak,
                ),
            )
        } else {
            pushAll(resultMessage(success, text, failure?.hint, streak, label))
        }
        // 执行途中用户关掉了汇总开关、或兜底闹钟撞上正在执行：这里重新判断一次，
        // 该冲刷就冲刷，该继续等就重挂闸门，别让攒着的结果留到明天
        if (store.takeDigestFlush()) recheckDigest()
    }

    /**
     * 当天进度：已完成几个、总共几个。
     *
     * 算进度要读各账号的当天记录，放在后台做；
     * 读不到就返回 null（通知退回普通样式，不要显示假数字）。
     */
    private fun currentProgress(): TodayProgress? = runCatching {
        AccountRegistry.todayProgress(this)
    }.getOrNull()

    /** 当天重试预算；小黑盒用自己那份，新平台借同一套逻辑。 */
    private fun takeRetry(ref: AccountRef): Boolean {
        if (ref.platform == Platform.HEYBOX) return SessionStore(this, ref.slot).takeRetry()
        val day = dayKey(System.currentTimeMillis())
        val used = retryCount(ref, day)
        if (used >= SessionStore.MAX_RETRIES) return false
        setRetryCount(ref, day, used + 1)
        return true
    }

    /**
     * 断网漏项的补跑预算：一天一次，和「整次失败重试」分开算。
     *
     * 小黑盒用不上：它的任务链任何一环失败都会整次判失败，走常规重试。
     */
    private fun takePartialRetry(ref: AccountRef): Boolean {
        if (ref.platform == Platform.HEYBOX) return false
        val day = dayKey(System.currentTimeMillis())
        val store = com.heybox.checkin.data.PlatformStore(this)
        val used = store.partialRetryCount(ref, day)
        if (used >= 1) return false
        store.setPartialRetryCount(ref, day, used + 1)
        return true
    }

    /** 补跑预算还在不在：只判断、不占用，摘要里用它决定要不要提「稍后自动补跑」。 */
    private fun partialRetryAvailable(ref: AccountRef): Boolean {
        if (ref.platform == Platform.HEYBOX) return false
        val store = com.heybox.checkin.data.PlatformStore(this)
        return store.partialRetryCount(ref, dayKey(System.currentTimeMillis())) < 1
    }

    private fun retryCount(ref: AccountRef, day: Int): Int =
        com.heybox.checkin.data.PlatformStore(this).retryCount(ref, day)

    private fun setRetryCount(ref: AccountRef, day: Int, count: Int) {
        com.heybox.checkin.data.PlatformStore(this).setRetryCount(ref, day, count)
    }

    /**
     * 推送签到结果：对每个「已开启 + 配了地址」的渠道并行发一条。
     *
     * 独立于本地通知开关（成功通知/夜间静音只影响手机通知）。每个渠道各自失败互不影响，
     * 绝不影响签到、排程与备份。
     */
    private suspend fun pushAll(message: PushMessage): Int =
        com.heybox.checkin.data.PushSender.sendEnabled(this, message)

    /**
     * 汇总动作被触发时重新判断：还有人没结果就继续等，都齐了才发。
     *
     * 账号被暂停/删除、关闭开关、导入配置都会走到这里，不能只认最初那个兜底闸门。
     */
    private suspend fun recheckDigest() {
        val store = SessionStore(this)
        val now = System.currentTimeMillis()
        val today = dayKey(now)
        // 先把不是今天的旧结果按天发掉，避免跨午夜串账
        store.pushInbox().map { it.runDay }.filter { it != today }.distinct()
            .forEach { flushDigest(day = it, includeStuck = false) }
        if (!store.pushDigest()) {
            flushInboxWithoutStuck()
            return
        }
        val waiting = PushDigest.waiting(
            digestAccounts(
                this,
                now,
                settled = store.pushInbox().filter { it.runDay == today }.map { it.id }.toSet(),
            ),
        )
        val deadline = Scheduler.digestDeadline(this, now)
        if (waiting.isNotEmpty() && now < deadline && Scheduler.armDigest(this, deadline)) {
            AppLog.info(this, "push", "汇总推送：还有 ${waiting.size} 个账号没出结果，继续攒着")
            return
        }
        flushDigest(day = today, includeStuck = true)
    }

    /** 不管日期，把所有攒着的结果按天分别发掉，不附带「今天还没执行」。 */
    private suspend fun flushInboxWithoutStuck() {
        val days = SessionStore(this).pushInbox().map { it.runDay }.distinct()
        for (d in days) flushDigest(day = d, includeStuck = false)
    }

    /**
     * 开了汇总推送：这条结果先攒着，等当天该跑的账号都出了结果再合成一条推。
     *
     * 「还有人没出结果」看两件事：今天还有排定没到点的（主闹钟、重试、补跑），
     * 或者该跑的账号到现在还没有结果。有人等就挂一个兜底闹钟——闹钟被系统清掉、
     * 账号一直卡住时，不能让攒着的汇总永远发不出去。
     * 兜底闹钟排不上（没有精确闹钟权限）就不等了，立刻发。
     */
    private suspend fun holdForDigest(entry: PushEntry) {
        val store = SessionStore(this)
        val today = dayKey(System.currentTimeMillis())
        // 先把旧日期的残留发掉，保证 inbox 里只攒今天的结果
        store.pushInbox().map { it.runDay }.filter { it != today }.distinct()
            .forEach { flushDigest(day = it, includeStuck = false) }
        if (entry.runDay != today) {
            // 昨天/更早的任务刚跑完：单独发它这一条，不能并进今天的汇总
            pushAll(resultMessage(entry.success, entry.text, entry.hint, entry.streak, entry.label, entry.at))
            return
        }
        store.setPushInbox(PushDigest.merge(store.pushInbox(), entry))
        val now = System.currentTimeMillis()
        val deadline = Scheduler.digestDeadline(this, now)
        val waiting = PushDigest.waiting(
            digestAccounts(
                this,
                now,
                settled = store.pushInbox().filter { it.runDay == today }.map { it.id }.toSet(),
            ),
        )
        if (!PushDigest.shouldFlush(waiting, now, deadline) && Scheduler.armDigest(this, deadline)) {
            AppLog.info(this, "push", "汇总推送：还有 ${waiting.size} 个账号没出结果，先攒着")
            return
        }
        flushDigest(day = today, includeStuck = true)
    }

    /**
     * 把攒着的结果推出去。
     *
     * @param day 只发这一天的结果；null 表示所有日期（调用方通常按天分组调用）
     * @param includeStuck 过了兜底时刻还没出结果的账号，在汇总里各占一行「今天还没执行」
     *
     * 先清空再发：渠道失败不重发（回执会记下失败），不然同一条结果会推两遍。
     */
    private suspend fun flushDigest(day: Int? = null, includeStuck: Boolean = true) {
        Scheduler.cancelDigest(this)
        val store = SessionStore(this)
        // 账号在执行途中被删掉的，它的结果也不再推（也不留在 inbox 里占位/串号）
        val known = AccountRegistry.all(this).map { it.ref.id }.toSet()
        val all = store.pushInbox()
        val entries = all.filter { it.id in known && (day == null || it.runDay == day) }
        store.setPushInbox(all.filter { it.id in known && it !in entries })
        val now = System.currentTimeMillis()
        val today = dayKey(now)
        val stuck = if (includeStuck && (day == null || day == today)) {
            val taken = entries.map { it.id }.toSet()
            PushDigest.waiting(digestAccounts(this, now, settled = taken)).filter { it.id !in taken }
        } else {
            emptyList()
        }
        if (entries.isEmpty() && stuck.isEmpty()) return
        val message = if (entries.size == 1 && stuck.isEmpty()) {
            val only = entries.first()
            resultMessage(only.success, only.text, only.hint, only.streak, only.label, only.at)
        } else {
            PushDigest.message(entries, stuck, now)
        }
        AppLog.info(
            this,
            "push",
            "汇总推送 ${entries.size} 条${if (stuck.isNotEmpty()) " + ${stuck.size} 个未执行" else ""}：${message.title}",
        )
        val delivered = pushAll(message)
        // 只有真的推到至少一个渠道才算「汇总已带上未执行」；没有渠道或发送失败时
        // 别压掉晚点的本地未执行提醒，否则两条提醒路径全静默。
        if (stuck.isNotEmpty() && delivered > 0) store.markDigestStuck(day ?: today)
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

        /** 从磁贴或「立即执行」快捷方式来的：把今天还没签的账号依次跑完。 */
        const val ACTION_RUN_ALL = "com.heybox.checkin.RUN_ALL"
        const val EXTRA_FORCE = "force"
        private const val SERVICE_ID = 10
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60_000L

        /**
         * 多久没有任何进展就判定这次执行卡死了。
         *
         * 判据是「空闲」而不是总时长：一次正常执行最坏要六分钟左右
         * （签到轮询约 160 秒 + 三个分享的结算轮询），和「被冻结了五分钟」
         * 在总时长上根本分不开。
         *
         * 能分开的是空闲：正常流程里两次请求之间最多几十秒（B 站的「等待经验结算」
         * 约 40 秒最久），被冻结则是几分钟后、几小时后、甚至第二天才动。
         * 3 分钟留足了正常流程的余量，又比冻结常见的时长短得多。
         */
        private const val IDLE_LIMIT_MS = 3 * 60_000L

        fun start(context: Context, ref: AccountRef, force: Boolean = false) {
            val intent = Intent(context, CheckInService::class.java)
                .putExtra(Scheduler.EXTRA_ACCOUNT, ref.id)
                .putExtra(Scheduler.EXTRA_SLOT, ref.slot)
            if (force) intent.putExtra(EXTRA_FORCE, true)
            context.startForegroundService(intent)
        }

        /** 从磁贴或「立即执行」快捷方式发起：把今天还没签的账号依次跑完。 */
        fun startAll(context: Context) {
            context.startForegroundService(
                Intent(context, CheckInService::class.java).setAction(ACTION_RUN_ALL),
            )
        }

        /** 跑当前选中的账号；界面上的「立即执行一次」走这里。 */
        fun startCurrent(context: Context, force: Boolean = false) =
            start(context, Scheduler.currentRef(context), force)

        /** 把攒着的汇总推出去：兜底闹钟到点、关掉汇总开关时用。 */
        fun startDigest(context: Context) {
            runCatching {
                context.startForegroundService(
                    Intent(context, CheckInService::class.java).setAction(Scheduler.ACTION_DIGEST),
                )
            }.onFailure {
                AppLog.warn(context, "push", "汇总推送的服务起不来：${it.javaClass.simpleName}")
            }
        }

        /** 当晚未执行审计：精确闹钟到点后核对今天有没有任何记录。 */
        fun startNightAudit(context: Context, day: Int) {
            runCatching {
                context.startForegroundService(
                    Intent(context, CheckInService::class.java)
                        .setAction(Scheduler.ACTION_NIGHT_AUDIT)
                        .putExtra(Scheduler.EXTRA_NIGHT_AUDIT_DAY, day),
                )
            }.onFailure {
                AppLog.warn(context, "audit", "未执行审计的服务起不来：${it.javaClass.simpleName}")
            }
        }
    }
}

/**
 * 执行前是否具备凭据。
 *
 * 内置平台必须有凭据（Cookie）才算登录；自定义配方可以完全不声明凭据
 * （纯公开接口就能签到），这时凭据为空不代表未登录，以配方声明的凭据键
 * 是否填齐（[hasCredentials]）为准。
 */
internal fun platformExecutionReady(
    platform: Platform,
    cookies: Map<String, String>?,
    hasCredentials: Boolean,
): Boolean = if (platform == Platform.CUSTOM) hasCredentials else !cookies.isNullOrEmpty()
