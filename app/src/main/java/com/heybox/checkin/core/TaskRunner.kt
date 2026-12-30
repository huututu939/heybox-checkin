package com.heybox.checkin.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.random.Random

data class RunReport(
    val expDelta: Long?,
    val coinDelta: Long,
    val batteryDelta: Long?,
    val execution: Map<String, String>,
    val snapshot: TaskSnapshot,
    /** 签到确认成功且接口报了奖励，但当天 H 币流水里没有这一笔：服务端没记账（通常是被平台限制）。 */
    val signUnpaid: Boolean = false,
)

/**
 * 每日任务编排，对齐上游 runDaily：
 * 检查 → 签到（未确认到账就中止）→ 三个分享任务（show / tap / success）→ 最终校验。
 * 任一环节失败都抛出，失败信息给界面直接展示。
 */
class TaskRunner(
    private val client: HeyboxClient,
    private val account: String,
    private val onStage: (String) -> Unit = {},
    private val onLog: (String) -> Unit = {},
    /** 允许执行的分享任务 id；不在集合里的直接跳过，签到不受影响。 */
    private val enabledShares: Set<String> = TaskParser.SHARE_IDS.toSet(),
    /** 等待策略。单测传空实现跳过真实停顿，线上仍是 [delay]。 */
    private val pause: suspend (Long) -> Unit = { delay(it) },
    /**
     * 空闲预算。卡太久就中止本次执行。
     *
     * 见 [RunBudget]：有些 ROM 会把后台进程整体冻结，`delay` 和 socket 超时一起停摆，
     * 不设预算的话这次执行会一直挂着，连带把其它账号也堵死。
     */
    private val budget: RunBudget? = null,
    /**
     * 判断「今天签没签」以哪个时刻为准，默认构造时。
     *
     * `signed_date` 是服务端的北京时间天号。23:58 排的任务在零点后才轮询到结果时，
     * 服务端记的还是前一天，拿当前时间比会误判成「没签到」，
     * 于是把已经签上的结果记成失败。调用方传本次任务的归属时刻。
     */
    private val dayAnchorMs: Long = System.currentTimeMillis(),
) {

    /**
     * 官方 1.3.402 的签到状态轮询：前 6 次 2/2/3/3/5/5 秒，之后每 10 秒一次，
     * 最多 20 次、约 160 秒。盒签以前只有 55 秒，奖励结算稍慢就会先记成 +0。
     */
    private val signDelays = longArrayOf(2000, 2000, 3000, 3000, 5000, 5000) + LongArray(14) { 10_000L }
    /** 分享任务沿用原来的节奏，别让三个分享把整次执行拖太久。 */
    private val shareDelays = longArrayOf(2000, 3000, 5000, 10000, 15000, 20000)

    /**
     * 对账：确认没有卡死。
     *
     * 网络往返由 [BudgetTransport] 兜住（它套在传输层内层，每个请求都过）。
     * 这里的检查点补的是另一头：非网络的停顿卡住时，下一次停顿开始前就要发现。
     */
    private fun checkpoint(step: String) {
        budget?.check(step)
    }


    suspend fun inspect(): Inspection = withContext(Dispatchers.IO) {
        val snapshot = TaskParser.snapshot(client.tasksResult(), account, enabledShares)
        val sign = TaskParser.signState(client.signStateResult())
        Inspection(snapshot, TaskParser.signedToday(sign, dayAnchorMs), sign)
    }

    suspend fun runDaily(initial: Inspection? = null): RunReport = withContext(Dispatchers.IO) {
        val execution = LinkedHashMap<String, String>()
        fun record(id: String, action: String) {
            execution[id] = action
        }

        onStage("inspect")
        // 定时任务进来时已经查过一次，复用这次结果，少打一整轮接口。
        val before = initial ?: inspect()
        var current = before.snapshot
        var expDelta: Long? = 0L
        fun absorb(value: TaskSnapshot) {
            val gain = experienceDelta(current, value)
            expDelta = if (expDelta == null || gain == null) null else expDelta!! + gain
            current = value
        }
        var signReward: Long? = null
        var signExp: Long? = null
        var signExecuted = false

        if (!before.signed) {
            record("sign", "executed")
            signExecuted = true
            onStage("sign")
            // 签到接口自己会带本次奖励（有时在 popup.data 里）。余额结算可能比
            // 签到状态晚，先把它记下来，最后算增量时兜底，别让首页显示 +0。
            val submitted = submitSign()
            TaskParser.signState(submitted).let { reward ->
                signReward = keepReward(signReward, reward.totalCoin)
                signExp = keepReward(signExp, reward.exp)
                logSign("签到响应", reward)
            }
            var verified = false
            var verifiedState: SignState? = null
            for (wait in signDelays) {
                // 停顿之前先对账：被冻结时协程就停在上一轮 pause 里出不来，
                // 这一轮能跑到这里，说明已经恢复了很久，得赶紧收手。
                checkpoint("签到状态轮询")
                pause(wait + Random.nextLong(0, 1000))
                val state = TaskParser.signState(client.signStateResult())
                signReward = keepReward(signReward, state.totalCoin)
                signExp = keepReward(signExp, state.exp)
                if (TaskParser.signedToday(state, dayAnchorMs)) {
                    verified = true
                    verifiedState = state
                    break
                }
            }
            if (!verified) throw IllegalStateException("签到未确认到账，任务已停止")
            verifiedState?.let { logSign("签到确认", it) }
            onLog("签到完成")
            absorb(TaskParser.snapshot(client.tasksResult(), account, enabledShares))
        } else {
            record("sign", "skipped")
            onLog("今天已签到")
        }

        for (id in TaskParser.SHARE_IDS) {
            val name = TaskParser.SHARE_NAMES[id] ?: id
            if (id !in enabledShares) {
                record(id, "disabled")
                onLog("$name 已关闭，跳过")
                continue
            }
            onStage("share_$id")
            if (current.stateOf(id) == "finish") {
                record(id, "skipped")
                onLog("$name 已完成，跳过")
                continue
            }
            val content = selectShare(id)
            checkpoint("分享 $name 取素材")
            val sessionId = UUID.randomUUID().toString()
            for (action in listOf("show", "tap", "success")) {
                if (action == "show") record(id, "executed")
                checkpoint("分享 $name 上报")
                client.reportResult(
                    sessionId,
                    TaskParser.shareEventJson(action, content, sessionId, System.currentTimeMillis() / 1000),
                )
                // 三步之间插入随机停顿：固定 2 秒的节奏本身就是可识别特征。
                when (action) {
                    "show" -> pause(1200L + Random.nextLong(0, 2500))
                    "tap" -> pause(3000L + Random.nextLong(0, 4000))
                }
            }
            var settled = false
            for (wait in shareDelays) {
                checkpoint("分享 $name 结算轮询")
                pause(wait + Random.nextLong(0, 1000))
                absorb(TaskParser.snapshot(client.tasksResult(), account, enabledShares))
                if (current.stateOf(id) == "finish") {
                    settled = true
                    break
                }
            }
            if (!settled) throw IllegalStateException("$name 上报后未结算，请稍后重新检查")
            onLog("$name 完成")
        }

        onStage("verify")
        // 收尾只补查签到状态，**不再重查任务列表**：上面每个分享的结算轮询
        // 都已经把最新快照 absorb 进 current 了，再查一次只是在同一个接口上多打一发。
        // 真机诊断里一轮执行打了 3 次 task/list_v2（隔 0.4 秒连着两次），
        // 小黑盒会回「请求过于频繁」。
        val afterSign = runCatching { TaskParser.signState(client.signStateResult()) }.getOrNull()
        checkpoint("最终校验")
        afterSign?.let { sign ->
            signReward = keepReward(signReward, sign.totalCoin)
            signExp = keepReward(signExp, sign.exp)
        }
        // 收尾复查请求失败（网络/限流抖动）不能把已完成的签到判成失败：
        // 签到步骤和分享步骤在各自轮询里都已经确认完成过，这里沿用过程结论。
        val finalSigned = afterSign?.let { TaskParser.signedToday(it, dayAnchorMs) } ?: true
        if (afterSign == null) onLog("最终校验请求失败，沿用过程中已确认的签到状态")
        val after = Inspection(
            snapshot = current,
            signed = finalSigned,
            sign = afterSign,
        )
        if (!after.signed || TaskParser.SHARE_IDS.any { it in enabledShares && after.snapshot.stateOf(it) != "finish" }) {
            throw IllegalStateException("最终状态未通过检查，可能跨日或任务状态已变化")
        }

        // 余额差是净变化，通常最准；但奖励结算晚于签到状态时它会等于 0，
        // 这时用签到接口自己报的奖励，其次查 H 币流水，避免「签到了但显示 +0」。
        val balanceDelta = after.snapshot.coin - before.snapshot.coin
        val ledger = if (signExecuted) readLedger() else null
        // 签到确认成功、接口也报了奖励，但流水里没有这一笔 —— 服务端没记账。
        // 账号被平台限制时就是这个表现；记录下来让用户一眼看出不是本机算错。
        val signUnpaid = signExecuted && (signReward ?: 0L) > 0L && ledger != null && !ledger.hasSignEntry
        val coinDelta = when {
            balanceDelta > 0 -> balanceDelta
            signReward != null && signReward > 0 -> signReward
            signExecuted -> ledger?.total ?: 0L
            else -> 0L
        }
        // 诊断：把当天 H 币流水里的签到入账单独打一行，区分「服务端没发」和「余额读错」。
        onLog("H币流水 ${ledger?.summary ?: "未查询"}")
        // 升级跨级时 experienceDelta 会返回 null，签到接口的 exp 至少能补上签到这一份。
        val finalExpDelta = if (signExp != null && signExp > 0 && (expDelta == null || expDelta == 0L)) {
            signExp
        } else {
            expDelta
        }

        RunReport(
            expDelta = finalExpDelta,
            coinDelta = coinDelta,
            signUnpaid = signUnpaid,
            batteryDelta = if (before.snapshot.battery == null || after.snapshot.battery == null) {
                null
            } else {
                after.snapshot.battery - before.snapshot.battery
            },
            execution = execution,
            snapshot = after.snapshot,
        )
    }

    /**
     * 奖励字段可能先给正数、后面的状态轮询又给 0（结算未完成或字段灰度）。
     * 取观测到的最大值，别让后到的 0 把已经拿到的奖励覆盖掉。
     */
    private fun keepReward(current: Long?, next: Long?): Long? = when {
        next == null -> current
        current == null -> next
        else -> maxOf(current, next)
    }

    /** 签到响应只记一行摘要，方便真机日志里直接看出服务端到底发了多少。 */
    private fun logSign(prefix: String, state: SignState) {
        onLog(
            "$prefix state=${state.state} coin=${state.coin ?: "-"} member=${state.memberCoin ?: "-"} " +
                "exp=${state.exp ?: "-"} streak=${state.streak ?: "-"} " +
                "plus=${state.plusHcoin ?: "-"}/${state.plusExp ?: "-"} " +
                "desc=${state.description ?: "-"} notify=${state.notifyDescription ?: "-"} " +
                "popup=${state.popupType ?: "-"}:${state.popupProtocol ?: "-"}",
        )
    }

    /**
     * 签到请求失败时不要立刻判失败：请求可能已经到服务器，只是响应超时或断网。
     * 再查一次签到状态，确认已签到就按成功继续；确认不了再把原异常抛出去。
     */
    private fun submitSign(): org.json.JSONObject = try {
        client.signResult()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val state = runCatching { TaskParser.signState(client.signStateResult()) }.getOrNull()
        if (state != null && TaskParser.signedToday(state, dayAnchorMs)) {
            org.json.JSONObject().put("state", "ok").apply {
                state.coin?.let { put("sign_in_coin", it) }
                state.memberCoin?.let { put("sign_in_member_coin", it) }
                state.exp?.let { put("sign_in_exp", it) }
            }
        } else {
            throw e
        }
    }

    /** 一次流水查询的结果：日志摘要 + 今天到底有没有签到入账。 */
    private data class Ledger(val summary: String, val hasSignEntry: Boolean, val total: Long?)

    /**
     * H 币流水里今天的签到入账。只查一次，日志与兜底共用：
     * 能区分「服务端没记账」和「本机把余额读错了」——`sign_in_coin` 只是展示值，不代表入账。
     */
    private fun readLedger(): Ledger? = runCatching {
        val root = client.webResult("/store/hcoin/history/", mapOf("offset" to "0", "limit" to "30"))
        val history = root.optJSONArray("history") ?: return@runCatching null
        // 按本次任务的归属日查流水：23:58 触发、00:01 才收尾时，流水里那笔记在
        // 触发那天，用当前时间取「今天」会一条都匹配不上，误报奖励未入账。
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }.format(Date(dayAnchorMs))
        var total = 0L
        var hasInc = false
        val rows = ArrayList<String>()
        for (i in 0 until history.length()) {
            val item = history.optJSONObject(i) ?: continue
            if (item.optString("event_desc") != "完成签到任务") continue
            val timestamp = item.optString("timestamp")
            if (!timestamp.startsWith(today)) continue
            hasInc = true
            rows += "${item.optString("type")} ${item.opt("value")?.toString() ?: "?"} ($timestamp)"
            if (item.optString("type") == "inc") {
                item.opt("value")?.toString()?.trim()?.toLongOrNull()?.let { if (it > 0) total += it }
            }
        }
        Ledger(
            summary = if (rows.isEmpty()) "今天无签到入账" else rows.joinToString("; "),
            hasSignEntry = hasInc,
            total = if (total > 0) total else null,
        )
    }.getOrElse {
        onLog("H币流水 查询失败 ${it.javaClass.simpleName}")
        null
    }

    private suspend fun selectShare(id: String): ShareContent {
        if (id == "1") {
            val feed = client.webResult(
                "/bbs/app/feeds",
                mapOf("offset" to "0", "limit" to "20", "pull" to "1", "last_pull" to "1"),
            )
            // 每天分享同一条帖子是最明显的机器特征，候选里随机挑。
            val post = TaskParser.posts(feed).take(20).randomOrNull()
                ?: throw IllegalStateException("没有找到可分享的帖子")
            return ShareContent.Link(post.first, post.second)
        }

        val games = recommendedGames()
        if (games.isEmpty()) throw IllegalStateException("没有找到可分享的游戏")
        if (id == "19") {
            val game = games.take(10).random()
            return ShareContent.GameDetail(game.appId, game.hSrc)
        }
        if (id != "31") throw IllegalStateException("不支持的任务")

        // 「分享游戏」和「分享游戏评价」用的是同一份推荐列表，一次执行只拉一次。
        // 而且这个接口的响应近九万字，反复拉本身就是在给限流递刀。
        //
        // 循环从 6 个候选收到 3 个，每次之间停一下：
        // 真机诊断里正是在 link/game/comments 上被回「请求过于频繁」，
        // 前面那个游戏没评论时会立刻接着试下一个，几个请求连成一串。
        for (game in games.take(3).shuffled()) {
            val comments = runCatching {
                client.webResult(
                    "/bbs/app/link/game/comments",
                    mapOf("appid" to game.appId, "api_version" to "4", "offset" to "0", "limit" to "20"),
                )
            }.getOrElse {
                // 撞限流就收手：继续试下一个只会更糟，这次不分享总比被拦好
                if (it.message?.contains("频繁") == true) {
                    throw IllegalStateException("游戏评价接口请求过于频繁，稍后再试")
                }
                throw it
            }
            val review = TaskParser.reviews(comments).take(8).randomOrNull()
            if (review == null) {
                pause(800L + Random.nextLong(0, 700))
                continue
            }
            val detail = client.webResult(
                "/game/comment/share_data/",
                mapOf("appid" to game.appId, "userid" to review.first),
            )
            val linkId = TaskParser.reviewLinkId(detail)
            if (linkId != null) return ShareContent.GameComment(linkId)
        }
        throw IllegalStateException("没有找到可分享的游戏评价")
    }

    /** 推荐游戏列表：一次执行内只拉一次，「分享游戏」和「分享游戏评价」共用。 */
    private var gamesCache: List<GameCandidate>? = null

    private fun recommendedGames(): List<GameCandidate> =
        gamesCache ?: TaskParser.games(client.webResult("/game/all_recommend/v2"))
            .also { gamesCache = it }

    private fun experienceDelta(before: TaskSnapshot, after: TaskSnapshot): Long? {
        if (before.level == null || after.level == null) return null
        var delta = after.exp - before.exp
        if (after.level == before.level + 1 && before.maxExp != null && before.exp <= before.maxExp) {
            delta += before.maxExp
        } else if (after.level != before.level) {
            return null
        }
        return if (delta >= 0) delta else null
    }
}
