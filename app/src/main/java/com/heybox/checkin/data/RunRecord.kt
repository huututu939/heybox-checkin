package com.heybox.checkin.data

import com.heybox.checkin.core.RunReport
import com.heybox.checkin.core.TaskSnapshot

/**
 * 最近一次执行的快照。
 *
 * 两类数字必须分开：
 * - `expDelta / coinDelta / batteryDelta`：这一次真正执行带来的增量（接口前后相减），首页「到账」用它；
 *   `expDelta == null` 表示升级跨了多级等无法可靠计算的情况，界面显示 `—` 而不是 +0；
 * - `exp / coin / battery / level / maxExp`：接口返回的账户状态（当前等级内经验进度、H 币余额、电池余额），只能当余额看。
 *
 * 第一次版本把后者当成了「今日收益」显示，才会出现 +90 与 +80 并存那种对不上的情况。
 */
data class RunRecord(
    val at: Long,
    val executed: Boolean,
    val expDelta: Long?,
    val coinDelta: Long,
    val batteryDelta: Long?,
    val exp: Long,
    val coin: Long,
    val battery: Long?,
    val level: Long?,
    val maxExp: Long?,
    val signed: Boolean,
    val taskStates: Map<String, String>,
    /** 这次执行失败的原因。失败也会落到历史里，方便回看为什么没签上。 */
    val error: String? = null,
    /** 失败分类（[FailureKind.key]）：记录页据此着色，界面不必再解析文案。 */
    val errorKind: String? = null,
    /** 签到确认成功且接口报了奖励，但平台的账本/余额快照里没有这一笔：服务端没记账。 */
    val signUnpaid: Boolean = false,
    /** 平台 id；旧记录没有这个字段时按小黑盒读。 */
    val platform: String = Platform.HEYBOX.id,
    /** 新平台给记录页/通知用的一行摘要，例如「经验 +15 · 硬币 328」「28 个吧」。 */
    val summary: String? = null,
    /** 新平台的当日收益，key 由平台定义（exp / coin / forums 等）。 */
    val rewards: Map<String, Long> = emptyMap(),
    /**
     * 平台自己的余额（B 站是 B 币）。
     *
     * 小黑盒的余额在 [coin] 里（它每天签到就发 H 币）；别的平台没有余额概念就留空。
     * 记录页据此决定画「余额走势」还是「每日收益」。
     */
    val balance: Long? = null,
) {
    companion object {
        fun from(snapshot: TaskSnapshot, signed: Boolean, report: RunReport? = null): RunRecord =
            RunRecord(
                at = System.currentTimeMillis(),
                executed = report != null,
                expDelta = report?.expDelta,
                coinDelta = report?.coinDelta ?: 0L,
                batteryDelta = report?.batteryDelta,
                exp = snapshot.exp,
                coin = snapshot.coin,
                battery = snapshot.battery,
                level = snapshot.level,
                maxExp = snapshot.maxExp,
                signed = signed,
                taskStates = snapshot.tasks.associate { it.id to it.state },
                signUnpaid = report?.signUnpaid == true,
            )

        /** 一次失败：没有可用的余额快照，余额由调用方用 [withBalanceOf] 补上。 */
        fun failure(at: Long, message: String, kind: FailureKind = FailureKind.OTHER): RunRecord =
            RunRecord(
                at = at,
                executed = true,
                expDelta = null,
                coinDelta = 0L,
                batteryDelta = null,
                exp = 0,
                coin = 0,
                battery = null,
                level = null,
                maxExp = null,
                signed = false,
                taskStates = emptyMap(),
                error = message,
                errorKind = kind.key,
            )

        /**
         * B 站 / 贴吧的执行结果。没有 H 币/电池那套余额，统一用 [summary] + [rewards]，
         * 历史、CSV 和记录页都读这两个字段。
         */
        fun fromPlatform(
            at: Long,
            platform: Platform,
            success: Boolean,
            summary: String,
            tasks: Map<String, String> = emptyMap(),
            rewards: Map<String, Long> = emptyMap(),
            error: String? = null,
            errorKind: FailureKind? = null,
            signUnpaid: Boolean = false,
            /** 平台自己的余额；记录页画余额走势时用。 */
            balance: Long? = null,
        ): RunRecord = RunRecord(
            at = at,
            executed = true,
            expDelta = null,
            coinDelta = 0L,
            batteryDelta = null,
            exp = 0,
            coin = 0,
            battery = null,
            level = null,
            maxExp = null,
            signed = success,
            taskStates = tasks,
            error = error,
            errorKind = errorKind?.key,
            platform = platform.id,
            summary = summary.take(200),
            rewards = rewards,
            signUnpaid = signUnpaid,
            balance = balance,
        )
    }

    /** 失败记录捎上当天已知的余额，否则首页会显示成一堆 0。 */
    fun withBalanceOf(prev: RunRecord): RunRecord = copy(
        exp = prev.exp,
        coin = prev.coin,
        battery = prev.battery,
        level = prev.level,
        maxExp = prev.maxExp,
        taskStates = prev.taskStates,
    )

    /** 同一天再执行一次时，把两次的增量加起来，余额与任务状态用最新的。 */
    fun withAnotherRun(later: RunRecord): RunRecord = later.copy(
        executed = true,
        expDelta = sumNullable(expDelta, later.expDelta),
        coinDelta = coinDelta + later.coinDelta,
        batteryDelta = sumNullable(batteryDelta, later.batteryDelta),
        // 奖励按 key 合并，不整块替换：
        // B站当天第二次跑没投币，rewards 里就没有 coin 了——整块替换会让第一次的投币消失，
        // 记录页的明细里就少一项。后来的那次覆盖同名 key，没提到的保留。
        rewards = this.rewards + later.rewards,
        // 「未入账」怎么合并，看这一次有没有重新判定：
        // 平台账号每跑一次都会重做任务、重读账本（断网补跑、手动重跑都一样），
        // 以新结论为准——不然经验后来到账了，记录还一直挂着「未入账」。
        // 小黑盒第二次执行只是跳过签到再读余额，那次没有重新判定，保留原来的结论。
        // 云盘/值得买/夸克按余额对账：同日重跑常只回「今日已签到」、不带奖励字段，
        // 这次没有重新判定，别把早上记下的「未入账」清掉。
        signUnpaid = when (later.platform) {
            Platform.HEYBOX.id -> signUnpaid || later.signUnpaid
            Platform.CLOUD189.id, Platform.QUARK.id ->
                if (later.rewards.containsKey("bonus")) later.signUnpaid else signUnpaid || later.signUnpaid
            Platform.SMZDM.id ->
                if (later.rewards.containsKey("points_add")) later.signUnpaid else signUnpaid || later.signUnpaid
            else -> later.signUnpaid
        },
        // 同日重跑经常只是「今天已完成，跳过」，接口不会再返回余额；
        // 不能把早上那次记下的余额快照清掉，否则奖励对账就失去了基线。
        balance = later.balance ?: balance,
    )

    /**
     * 只是刷新了余额（本次没有执行，比如今天已被别的入口做完），保留原来的增量。
     *
     * 原来的增量是 0 / 未知时用新的补上：第一次签到可能已成功但奖励结算晚，
     * 记录里留下 0；下一次核对到「今天已签到」时应该把真实奖励补回来，
     * 而不是把 0 一直保留到当天结束。
     */
    fun withBalanceOnly(later: RunRecord): RunRecord = later.copy(
        executed = executed,
        expDelta = expDelta ?: later.expDelta,
        coinDelta = coinDelta.takeIf { it != 0L } ?: later.coinDelta,
        batteryDelta = batteryDelta ?: later.batteryDelta,
        // 同上：这次只是刷新余额，奖励沿用已经记下的那一份，
        // 别让一个空字典把当天已经拿到的奖励抹掉。
        rewards = this.rewards + later.rewards,
        // 同 [withAnotherRun]：只刷新余额时保留当天已经下过的「未入账」结论
        signUnpaid = signUnpaid || later.signUnpaid,
        // 「今天已完成」的刷新通常不带余额；保留当天第一次执行时记下的快照
        balance = later.balance ?: balance,
    )

    private fun sumNullable(a: Long?, b: Long?): Long? =
        if (a == null && b == null) null else (a ?: 0L) + (b ?: 0L)
}
