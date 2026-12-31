package com.heybox.checkin.ui

import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord

/**
 * 今天的收益汇总：每个平台一行。
 *
 * **为什么不加总成一个数**：积分在什么值得买和 OPPO 是两种币，空间在天翼云盘和
 * 夸克不是一回事，经验在 B 站和小黑盒也不是。硬加出来的「今日共得 888」是假的。
 * 所以按平台一行一行列。
 *
 * **同平台的多个账号合并成一行**：它们是同一种币，可以相加。
 *
 * **只算今天拿到的增量**：余额、连签天数、签到计数都不是今天赚到的
 * （见 [RewardRows] 里每项的 gain 标记）。
 */
internal data class TodayGain(
    val platform: Platform,
    /** 该平台今天的增量，一行一项。 */
    val lines: List<String>,
)

/**
 * 把各账号今天的记录汇成「每平台一行收益」。
 *
 * @param records 账号 → 今天那条记录（没跑过的账号不要传进来）。
 */
internal fun todayGains(records: Map<AccountRef, RunRecord>): List<TodayGain> {
    // 按平台分组；同一平台的所有账号的增量按项相加
    val byPlatform = LinkedHashMap<Platform, MutableMap<String, Long>>()
    val unreliable = LinkedHashMap<Platform, MutableSet<String>>()
    records.forEach { (ref, record) ->
        val platform = ref.platform
        val gains = RewardRows.accountGains(platform, record)
        if (gains.values.isEmpty() && gains.unreliable.isEmpty()) return@forEach
        val acc = byPlatform.getOrPut(platform) { LinkedHashMap() }
        gains.values.forEach { (key, value) ->
            acc[key] = (acc[key] ?: 0L) + value
        }
        unreliable.getOrPut(platform) { mutableSetOf() } += gains.unreliable
    }
    return byPlatform.mapNotNull { (platform, values) ->
        // 有一项算不准，这一项就不给数字：宁可少说，也不要说错。
        // 0 增量也不占一行（如 B 站经验尚未结算时的「经验 +0」），否则会冒出一个
        // 「0 个平台」口径对不上的收益平台。
        val unreliableKeys = unreliable[platform].orEmpty()
        val usable = values.filter { (key, value) -> key !in unreliableKeys && value != 0L }
        val lines = RewardRows.gains(platform, usable)
        if (lines.isEmpty()) null else TodayGain(platform, lines)
    }
}

/**
 * 今天真的拿到收益的账号。
 *
 * 搜索里的「只看今天有收益」按账号判断，不能拿 [todayGains] 的平台合并结果反推：
 * 同一个平台可能一个账号有收益、另一个没有。
 */
internal fun todayGainRefs(records: Map<AccountRef, RunRecord>): Set<AccountRef> =
    records.filter { (ref, record) ->
        record.signed && record.error == null &&
            RewardRows.accountGains(ref.platform, record).values.values.any { it > 0 }
    }.keys

/**
 * 今天页的收益卡上放几个平台。
 *
 * 方案 A：只列前 2 个，把首屏位置留给待签到账号；剩下的收进全屏页，
 * 页脚只留「查看全部 ›」，不再重复平台数。
 */
internal const val GainsVisiblePlatforms = 2

/**
 * 收益卡上显示的平台数与剩余个数。
 *
 * 卡上只放前 [visible] 个平台，剩下的收进全屏页；[Pair.second] 大于 0 时才出现「查看全部」。
 */
internal fun splitGains(gains: List<TodayGain>, visible: Int): Pair<List<TodayGain>, Int> =
    if (gains.size <= visible) gains to 0 else gains.take(visible) to gains.size - visible
