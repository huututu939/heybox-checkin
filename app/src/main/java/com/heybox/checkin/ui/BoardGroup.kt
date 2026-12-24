package com.heybox.checkin.ui

import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef

/**
 * 今天页的账号分组。
 *
 * 账号多起来（12 个平台 × 2 个位置 = 24 张卡）以后，一屏平铺全是同权重的白卡，
 * 看着「糊」——用户扫一眼分不出哪些要管、哪些已经完事。
 *
 * 按状态分组之后，这屏回答的是「我现在该做什么」：
 * 出问题的置顶、没签的排在中间、做完的收成一行摘要、停掉的单独一行。
 * 不是按平台分——平台只是「在哪个平台」，不是「今天该做什么」。
 */
internal enum class BoardGroup(val label: String) {
    /** 出问题的：失败、登录过期、还没登录。 */
    PROBLEM("要处理"),

    /** 今天还没签成的（含正在跑的）。 */
    PENDING("待签到"),

    /** 今天已经签好了。 */
    DONE("已完成"),

    /** 用户主动停掉的：今天不会跑，也不算「待签」。 */
    PAUSED("已暂停"),
    ;

    companion object {
        /**
         * 账号在哪个组。
         *
         * 判定用卡片状态（[AccountState]）而不是原始记录：
         * 暂停的账号今天本来就不会跑，塞进「待签到」只会让人以为漏了。
         */
        fun of(kind: AccountState?): BoardGroup = when (kind) {
            AccountState.FAILED, AccountState.EXPIRED, AccountState.NONE -> PROBLEM
            AccountState.DONE -> DONE
            AccountState.PAUSED -> PAUSED
            else -> PENDING
        }

        /** 分组的固定顺序：先说要紧的。 */
        val order: List<BoardGroup> = listOf(PROBLEM, PENDING, DONE, PAUSED)
    }
}

/**
 * 把账号按状态分组，组内保持用户排好的顺序。
 *
 * @param recentDone 刚完成、还留在原地收窄的那几个——
 *   它们暂时算「待签到」，等收窄动画播完再挪进「已完成」。
 */
internal fun groupAccounts(
    entries: List<AccountEntry>,
    states: Map<AccountRef, AccountCardState>,
    recentDone: Set<AccountRef> = emptySet(),
): Map<BoardGroup, List<AccountEntry>> {
    val out = LinkedHashMap<BoardGroup, MutableList<AccountEntry>>()
    BoardGroup.order.forEach { out[it] = mutableListOf() }
    entries.forEach { entry ->
        val kind = states[entry.ref]?.kind
        val group = if (kind == AccountState.DONE && entry.ref in recentDone) {
            // 刚签完：还在原地收窄，别急着把它挪走
            BoardGroup.PENDING
        } else {
            BoardGroup.of(kind)
        }
        out.getValue(group).add(entry)
    }
    return out
}

/**
 * 拖完一组之后，把新顺序拼回完整顺序。
 *
 * 组的顺序是固定的（要处理 → 待签到 → 已完成 → 已暂停），
 * 拖拽只改组内的先后——所以只替换这一组占的那些位置，别的一律不动。
 *
 * @param groupRefs 这一组在完整顺序里原本占的账号（按当前顺序）
 * @param newGroupOrder 这一组拖完之后的新顺序
 */
internal fun mergeGroupOrder(
    current: List<AccountRef>,
    groupRefs: List<AccountRef>,
    newGroupOrder: List<AccountRef>,
): List<AccountRef> {
    if (groupRefs.isEmpty() || groupRefs.size != newGroupOrder.size) return current
    return current.map { ref ->
        val slot = groupRefs.indexOf(ref)
        if (slot < 0) ref else newGroupOrder[slot]
    }
}
