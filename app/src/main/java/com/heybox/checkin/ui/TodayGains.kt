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
        // 有一项算不准，这一项就不给数字：宁可少说，也不要说错
        val unreliableKeys = unreliable[platform].orEmpty()
        val usable = values.filterKeys { it !in unreliableKeys }
        val lines = RewardRows.gains(platform, usable)
        if (lines.isEmpty()) null else TodayGain(platform, lines)
    }
}

/**
 * 今天页的收益卡上放几个平台。
 *
 * 卡片要留得住位置：放满了就把账号卡挤到屏外去。剩下的收在「还有 N 个」里，
 * 点进去看全屏页。
 */
internal const val GainsVisiblePlatforms = 5

/**
 * 收益卡上显示的平台数与「还有几个」。
 *
 * 卡上只放前 [visible] 个平台，剩下的用「还有 N 个」收着，点进去看全屏页。
 */
internal fun splitGains(gains: List<TodayGain>, visible: Int): Pair<List<TodayGain>, Int> =
    if (gains.size <= visible) gains to 0 else gains.take(visible) to gains.size - visible
