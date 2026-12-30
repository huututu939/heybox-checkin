package com.heybox.checkin.data

import java.util.concurrent.ConcurrentHashMap

/**
 * 历史的内存缓存。
 *
 * 之前界面问一次「今天签得怎么样」，付的却是**解析整年历史**的代价：
 * 卡片状态把「执行阶段」当成了重组的键（阶段一跳就重算），而重算要走
 * [AccountRegistry.todayRecord] → 解析 365 条 JSON。一轮签到下来要解析几百次，
 * 一次 6500 个 JSONObject，全在主线程。
 *
 * 现在分成两份：
 * - **今天那条**单独存盘（`KEY_TODAY_DAY` + `KEY_TODAY_RECORD`），读一次就是一条；
 * - **全量历史**按需解析，解析过一次就留在内存里，落盘时作废。
 *
 * 缓存按账号分（键就是 prefs 里的历史键），写盘后由写入口负责作废。
 */
internal object HistoryCache {

    /** 一个账号的历史缓存。字段都是 volatile：写盘线程作废、读线程取值。 */
    class Entry {
        /** 「今天那条」对应的日期（20261215 这种）。0 = 还没取过。 */
        @Volatile var todayDay: Int = 0

        /** 「今天那条」本身；当天没跑过时是 null。 */
        @Volatile var today: RunRecord? = null

        /** 今天那条已经从盘上取过了（取过就不再重复解析）。 */
        @Volatile var todayLoaded: Boolean = false

        /** 全量历史；没解析过时是 null。 */
        @Volatile var history: List<RunRecord>? = null

        /** 全量历史已经解析过了。 */
        @Volatile var historyLoaded: Boolean = false
    }

    private val entries = ConcurrentHashMap<String, Entry>()

    /** 取（必要时新建）某个账号的缓存。 */
    fun entry(key: String): Entry = entries.getOrPut(key) { Entry() }

    /**
     * 已经解析过的历史；没解析过是 null。
     *
     * 界面用它决定「要不要先显示个空列表」：缓存命中就直接显示，不闪；
     * 没命中就说明还得在后台解析一次。
     */
    fun parsed(key: String): List<RunRecord>? {
        val e = entries[key] ?: return null
        return if (e.historyLoaded) e.history else null
    }

    /**
     * 落盘后作废。
     *
     * 直接把整条缓存丢掉：下一个人重新取一次，比在原地改字段少一堆竞态。
     */
    fun invalidate(key: String) {
        entries.remove(key)
    }

    /** 账号被删除、退出登录时清干净。 */
    fun invalidateAll() {
        entries.clear()
    }
}

/**
 * 「今天那条」要不要覆盖。
 *
 * 只有不早于已存的那天才覆盖：补签昨天（把昨天的记录写回来）不能把今天的挤掉。
 * 已存为空（0）时随便覆盖。
 * 已存日期在未来（设备时钟曾被调快过）时，今天的真实记录要能把它顶掉，
 * 否则 KEY_TODAY_DAY 卡在未来日期，今天记录永远读不到。
 */
internal fun shouldReplaceToday(storedDay: Int, recordDay: Int, todayDay: Int = 0): Boolean {
    if (todayDay > 0 && storedDay > todayDay && recordDay <= todayDay) return true
    return storedDay <= recordDay
}
